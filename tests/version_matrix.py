"""Run isolated decision tests against compiled 2.1.2 release classes using JDK 17+.

python -B tests/version_matrix.py --classpath "<release classes>;<android.jar>;<kotlin-stdlib.jar>" \
    [--old-classes <2.1.1 release classes>] [--source-apk <official code 204 APK>]

Use the host classpath separator. No device, network, mutable application state
or production publication is involved. A test-only Context supplies in-memory
preferences and a temporary files directory. No Android lifecycle is simulated.
"""
import argparse
import json
import os
import subprocess
import tempfile
from pathlib import Path

from cryptography.hazmat.primitives import serialization
from signed_promotion import ASSETS, EDITION, TESTS, envelope, fields, verify


CONTEXT = """package android.content;
import java.io.File;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

public class Context {
    private final File dir;
    public final Map<String,Object> data = new HashMap<>();
    public Context(File dir) { this.dir = dir; }
    public File getFilesDir() { return dir; }
    public SharedPreferences getSharedPreferences(String name, int mode) {
        if (!"runtime".equals(name)) throw new AssertionError(name);
        return (SharedPreferences)Proxy.newProxyInstance(SharedPreferences.class.getClassLoader(),
            new Class<?>[]{SharedPreferences.class}, (obj,method,args) -> {
                if (!method.getName().equals("getString") && !method.getName().equals("getLong"))
                    throw new AssertionError(method.getName());
                return data.getOrDefault((String)args[0],args[1]);
            });
    }
}
"""


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--classpath", required=True)
    p.add_argument("--old-classes", type=Path)
    p.add_argument("--source-apk", type=Path)
    p.add_argument("--java", default="java")
    p.add_argument("--javac", default="javac")
    args = p.parse_args()
    game = next(g for g in json.loads((ASSETS / "catalog.json").read_bytes())["games"]
                if g["id"] == EDITION)
    key = serialization.load_der_public_key((ASSETS / "release.der").read_bytes())
    fixture = [game[k] for k in ("loaderSha", "dllPath", "sourceCert", "sourcePackage", "targetPackage", "targetAppName")]
    for serial, version in [(3, "0.7.0"), (4, "0.7.1")]:
        fixture.extend(fields(verify(envelope(serial), key, game, serial, version)))
    with tempfile.TemporaryDirectory() as sandbox:
        tmp = Path(sandbox)
        (tmp / "Context.java").write_text(CONTEXT, encoding="utf-8")
        inputs = [tmp / "Context.java", TESTS / "SignedPromotion.java", TESTS / "VersionMatrix.java"]
        subprocess.run([args.javac, "-encoding", "UTF-8", "-classpath", args.classpath,
                        "-d", sandbox, *map(str, inputs)], check=True)
        runs = [(27, [])]
        if args.old_classes:
            marker = args.old_classes / "kr/kopatcher/app/model/GameUiState.class"
            if not marker.is_file():
                raise FileNotFoundError(marker)
            runs.insert(0, (26, [str(args.old_classes)]))
        else:
            print("SKIP code 26 prefix states (no --old-classes supplied)", flush=True)
        for code, old in runs:
            cp = os.pathsep.join([sandbox, *old, args.classpath])
            command = [args.java, "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8",
                       "-classpath", cp, "VersionMatrix", str(code), sandbox, *fixture]
            if args.source_apk:
                command.append(str(args.source_apk))
            result = subprocess.run(command)
            if result.returncode:
                raise SystemExit(result.returncode)


if __name__ == "__main__":
    main()
