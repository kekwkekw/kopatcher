"""Run isolated decision tests against compiled 2.1.4 release classes using JDK 17+.

python -B tests/version_matrix.py --classpath "<release classes>;<android.jar>;<kotlin-stdlib.jar>" \
    [--old-classes <previous release classes> --old-code 27|28] [--source-apk <official code 204 APK>]

For just the GCMod transition, supply --gc-migration <1.0.0-alpha1.apk> <1.0.0-alpha2.apk>.
The old patchers supply DLL bytes only. Nothing from them is executed.

Use the host classpath separator. No device, network, mutable application state
or production publication is involved. A test-only Context supplies in-memory
preferences and a temporary files directory. No Android lifecycle is simulated.
"""
import argparse
import io
import json
import os
import subprocess
import tempfile
import zipfile
from pathlib import Path

from cryptography.hazmat.primitives import serialization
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
    p.add_argument("--old-code", type=int, choices=(27, 28), default=27)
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
    assert gc["name"] == "걸즈 크리에이션 R" and gc["targetAppName"] == "걸크리R"
    assert gc["modAsset"] == "" and gc["dllPath"] == "Mods/GCCanvas.dll" and gc["allowedFiles"] == ["Mods/GCCanvas.dll"]
    fixture = [game[k] for k in ("loaderSha", "dllPath", "sourceCert", "sourcePackage", "targetPackage", "targetAppName")]
    fixture.extend(gc[k] for k in ("loaderSha", "dllPath", "dllSha", "modSha", "sourceCert", "sourcePackage", "targetPackage", "targetAppName", "artifact"))
    with tempfile.TemporaryDirectory() as sandbox:
        tmp = Path(sandbox)
        runs = [(29, [])]
        if args.gc_migration:
            migration_fixtures(tmp, args.gc_migration)
            fixture.append("--gc-migration")
        else:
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
        (tmp / "Context.java").write_text(CONTEXT, encoding="utf-8")
        inputs = [tmp / "Context.java", TESTS / "SignedPromotion.java", TESTS / "VersionMatrix.java"]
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
