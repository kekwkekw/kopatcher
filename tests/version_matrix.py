"""Run isolated decision tests against compiled release classes using JDK 17+.

python -B tests/version_matrix.py --classpath "<release classes>;<android.jar>;<kotlin-stdlib.jar>" \
    [--old-classes <previous release classes> --old-code 27|28|29|31] [--source-apk <official code 204 APK>]

For just the GCMod transition, supply --gc-migration <1.0.0-alpha1.apk> <1.0.0-alpha2.apk>.
The old patchers supply DLL bytes only. Nothing from them is executed.

Use the host classpath separator. No device, network, mutable application state
or production publication is involved. A test-only Context supplies in-memory
preferences and a temporary files directory. No Android lifecycle is simulated.
"""
import argparse
import base64
import io
import json
import os
import subprocess
import tempfile
import time
import zipfile
from pathlib import Path

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa
from signed_promotion import ASSETS, EDITION, TESTS, envelope, fields, verify


CONTEXT = """package android.content;
import java.io.File;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

public class Context {
    private static final Set<String> ALLOWED = Set.of("runtime", "runtime.girlscreation-r18");
    private final File dir;
    public final Map<String, Map<String, Object>> stores = new HashMap<>();
    public final Map<String, Object> data;
    public Context(File dir) {
        this.dir = dir;
        this.data = store("runtime");
    }
    public File getFilesDir() { return dir; }
    public Map<String, Object> store(String name) {
        if (!ALLOWED.contains(name)) throw new AssertionError(name);
        return stores.computeIfAbsent(name, k -> new HashMap<>());
    }
    public SharedPreferences getSharedPreferences(String name, int mode) {
        Map<String, Object> map = store(name);
        return (SharedPreferences)Proxy.newProxyInstance(SharedPreferences.class.getClassLoader(),
            new Class<?>[]{SharedPreferences.class}, (obj,method,args) -> {
                String m = method.getName();
                if ("getString".equals(m) || "getLong".equals(m))
                    return map.getOrDefault((String)args[0],args[1]);
                if ("edit".equals(m)) {
                    Map<String, Object> staged = new HashMap<>();
                    return Proxy.newProxyInstance(SharedPreferences.Editor.class.getClassLoader(),
                        new Class<?>[]{SharedPreferences.Editor.class}, (ed,em,ea) -> {
                            String en = em.getName();
                            if ("putString".equals(en) || "putLong".equals(en)) {
                                staged.put((String)ea[0], ea[1]);
                                return ed;
                            }
                            if ("apply".equals(en)) {
                                map.putAll(staged);
                                return null;
                            }
                            if ("commit".equals(en)) {
                                map.putAll(staged);
                                return Boolean.TRUE;
                            }
                            throw new AssertionError(en);
                        });
                }
                throw new AssertionError(m);
            });
    }
}
"""


# android.jar has stub methods. Supply only the JSON operations used by the
# decoder for these signed fixtures (objects, strings, integers, booleans and code lists).
JSON_OBJECT = """package org.json;
import java.io.*;
import java.util.*;

public class JSONObject {
    private final Map<String,Object> fields = new LinkedHashMap<>();
    public JSONObject(String raw) throws IOException {
        StreamTokenizer t = new StreamTokenizer(new StringReader(raw));
        if (t.nextToken() != '{') throw new IOException("expected object");
        read(t);
    }
    private JSONObject(StreamTokenizer t) throws IOException { read(t); }
    private void read(StreamTokenizer t) throws IOException {
        if (t.nextToken() == '}') return;
        do {
            if (t.ttype != '"') throw new IOException("expected key");
            String key = t.sval;
            if (t.nextToken() != ':') throw new IOException("expected colon");
            Object value = switch (t.nextToken()) {
                case '"' -> t.sval;
                case '{' -> new JSONObject(t);
                case '[' -> new JSONArray(t);
                case StreamTokenizer.TT_NUMBER -> (long)t.nval;
                case StreamTokenizer.TT_WORD -> switch (t.sval) {
                    case "true", "false" -> Boolean.valueOf(t.sval);
                    case "null" -> null;
                    default -> throw new IOException(t.toString());
                };
                default -> throw new IOException(t.toString());
            };
            fields.put(key,value);
            if (t.nextToken() == '}') return;
            if (t.ttype != ',') throw new IOException("expected comma");
            t.nextToken();
        } while (true);
    }
    public Iterator<String> keys() { return fields.keySet().iterator(); }
    public boolean has(String k) { return fields.containsKey(k); }
    public boolean isNull(String k) { return fields.get(k) == null; }
    public String getString(String k) { return (String)fields.get(k); }
    public String optString(String k) { return (String)fields.getOrDefault(k,""); }
    public long getLong(String k) { return (Long)fields.get(k); }
    public long optLong(String k,long fallback) { return (Long)fields.getOrDefault(k,fallback); }
    public int getInt(String k) { return Math.toIntExact(getLong(k)); }
    public boolean getBoolean(String k) { return (Boolean)fields.get(k); }
    public JSONObject getJSONObject(String k) { return (JSONObject)fields.get(k); }
    public JSONArray getJSONArray(String k) { return (JSONArray)fields.get(k); }
    public JSONArray optJSONArray(String k) { return (JSONArray)fields.get(k); }
}
"""

JSON_ARRAY = """package org.json;
import java.io.*;
import java.util.*;

public class JSONArray {
    private final List<Long> codes = new ArrayList<>();
    JSONArray(StreamTokenizer t) throws IOException {
        if (t.nextToken() == ']') return;
        while (true) {
            if (t.ttype != StreamTokenizer.TT_NUMBER) throw new IOException("expected code");
            codes.add((long)t.nval);
            if (t.nextToken() == ']') return;
            if (t.ttype != ',') throw new IOException("expected comma");
            t.nextToken();
        }
    }
    public int length() { return codes.size(); }
    public long getLong(int i) { return codes.get(i); }
}
"""


def feed_fixtures(tmp, game):
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    (tmp / "fixture.der").write_bytes(key.public_key().public_bytes(
        serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo))
    now = int(time.time())
    dll = {game["dllPath"]: game["dllSha"]}
    other_loader = "0" * 64
    base = dict(schema=1, edition=game["id"], channel="stable", abi="arm64-v8a",
                issued=now - 60, expires=now + 86400, minPatcher=game["minPatcher"],
                loaderSha=game["loaderSha"], files=dll, sourceCodes=[204], unity="2021.3.43f1",
                version="0.7.2", serial=6, bytes=1024, sha256=game["modSha"], enabled=True,
                summary="fixture")

    def write(name, **changes):
        body = json.dumps({**base, **changes}).encode()
        signature = key.sign(body, padding.PKCS1v15(), hashes.SHA256())
        signed = dict(payload=base64.b64encode(body).decode(), signature=base64.b64encode(signature).decode())
        (tmp / f"{name}.json").write_text(json.dumps(signed), encoding="utf-8")

    renamed = {"Mods/next.dll": game["dllSha"], "Mods/extra.dll": game["dllSha"]}
    write("future", minPatcher=2147483647, loaderSha=other_loader, files=renamed)
    write("extra", files={**dll, "UserData/extra.txt": game["dllSha"]},
          minSourceCode=203, blockedSourceCodes=[205])
    write("wrong-loader", loaderSha=other_loader)
    write("missing-dll", files=renamed)
    write("skew", issued=now + 7200)
    write("expired", issued=now - 7200, expires=now - 3600, minSourceCode=None)
    for name, path in (("parent", "../evil.dll"), ("absolute", "/etc/passwd"),
                       ("unknown", "unknown/a.dll"), ("backslash", r"Mods/a\b.dll")):
        write(name, files={**dll, path: game["dllSha"]})


def migration_fixtures(tmp, apks):
    def fixture(name, mod, helper, mixed=False):
        root = "assets/LemonLoader/deployment/Mods/"
        with zipfile.ZipFile(tmp / name, "w") as archive:
            archive.writestr(root + "GCMod/GCMod.dll", mod)
            archive.writestr(root + "GCMod/Utility.dll", helper)
            if mixed:
                archive.writestr(root + "GCCanvas.dll", b"unexpected second mod")

    def changed(data):
        return bytes([data[0] ^ 1]) + data[1:]

    for i, apk in enumerate(apks, 1):
        with zipfile.ZipFile(apk) as outer:
            bundle = outer.read("assets/bundled/GCMod-Android-ko-v7.0.3.zip")
        with zipfile.ZipFile(io.BytesIO(bundle)) as inner:
            mod = inner.read("Mods/GCMod/GCMod.dll")
            helper = inner.read("Mods/GCMod/Utility.dll")
        fixture(f"alpha{i}.apk", mod, helper)
    fixture("unknown.apk", changed(mod), helper)
    fixture("bad-helper.apk", mod, changed(helper))
    fixture("mixed.apk", mod, helper, mixed=True)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--classpath", required=True)
    p.add_argument("--old-classes", type=Path)
    p.add_argument("--old-code", type=int, choices=(27, 28, 29, 31), default=27)
    p.add_argument("--source-apk", type=Path)
    p.add_argument("--gc-migration", nargs=2, type=Path, metavar=("ALPHA1_APK", "ALPHA2_APK"))
    p.add_argument("--java", default="java")
    p.add_argument("--javac", default="javac")
    args = p.parse_args()
    catalog = json.loads((ASSETS / "catalog.json").read_bytes())
    assert catalog["schemaVersion"] == 3, catalog["schemaVersion"]
    games = catalog["games"]
    assert [g["id"] for g in games] == ["girlscreation-r18", "lilyange-r18"], [g["id"] for g in games]
    game = next(g for g in games if g["id"] == EDITION)
    gc = next(g for g in games if g["id"] == "girlscreation-r18")
    assert gc["minPatcher"] == 28 and game["minPatcher"] == 26
    assert gc["name"] == "걸즈 크리에이션 R" and gc["targetAppName"] == "걸크리R"
    assert gc["modAsset"] == "" and gc["dllPath"] == "Mods/GCCanvas.dll" and gc["allowedFiles"] == ["Mods/GCCanvas.dll"]
    fixture = [game[k] for k in ("loaderSha", "dllPath", "sourceCert", "sourcePackage", "targetPackage", "targetAppName")]
    fixture.extend(gc[k] for k in ("loaderSha", "dllPath", "dllSha", "modSha", "sourceCert", "sourcePackage", "targetPackage", "targetAppName", "artifact"))
    with tempfile.TemporaryDirectory() as sandbox:
        tmp = Path(sandbox)
        runs = [("current", [])]
        if args.gc_migration:
            migration_fixtures(tmp, args.gc_migration)
            fixture.append("--gc-migration")
        else:
            feed_fixtures(tmp, game)
            key = serialization.load_der_public_key((ASSETS / "release.der").read_bytes())
            for serial, version in [(3, "0.7.0"), (5, "0.7.1")]:
                fixture.extend(fields(verify(envelope(serial), key, game, serial, version)))
            if args.old_classes:
                marker = args.old_classes / "kr/kopatcher/app/model/GameUiState.class"
                if not marker.is_file():
                    raise FileNotFoundError(marker)
                runs.insert(0, (args.old_code, [str(args.old_classes)]))
            else:
                print("SKIP previous client (no --old-classes supplied)", flush=True)
        inputs = [TESTS / "SignedPromotion.java", TESTS / "VersionMatrix.java"]
        for name, source in (("Context", CONTEXT), ("JSONObject", JSON_OBJECT), ("JSONArray", JSON_ARRAY)):
            path = tmp / f"{name}.java"
            path.write_text(source, encoding="utf-8")
            inputs.append(path)
        subprocess.run([args.javac, "-encoding", "UTF-8", "-classpath", args.classpath,
                        "-d", sandbox, *map(str, inputs)], check=True)
        for code, old in runs:
            cp = os.pathsep.join([sandbox, *old, args.classpath])
            command = [args.java, "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8",
                       "-classpath", cp, "VersionMatrix", str(code), sandbox, *fixture]
            if args.source_apk and not args.gc_migration:
                command.append(str(args.source_apk))
            result = subprocess.run(command)
            if result.returncode:
                raise SystemExit(result.returncode)


if __name__ == "__main__":
    main()
