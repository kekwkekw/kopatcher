"""Offline stable 3 -> 4 fixture. Run after a release build with JDK 17+.

python -B tests/signed_promotion.py --classpath "<release classes>;<android.jar>;<kotlin-stdlib.jar>" [--archives <0.7.0.zip> <0.7.1.zip>]

Use the same cryptography dependency as tools/verify.py. Android's org.json
classes are SDK stubs on a PC, so verify and parse here before calling Kotlin.
"""
import argparse
import base64
import json
import subprocess
import tempfile
from pathlib import Path

from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding


TESTS = Path(__file__).resolve().parent
ASSETS = TESTS.parent / "app/src/main/assets"
EDITION = "lilyange-r18"
HISTORY = TESTS.parent / "history/released" / EDITION / "stable"


def envelope(serial):
    record = json.loads((HISTORY / f"{serial}.json").read_bytes())
    return json.dumps(record["signed"]).encode()


def verify(raw, key, game, serial, version):
    doc = json.loads(raw)
    body = base64.b64decode(doc["payload"], validate=True)
    sig = base64.b64decode(doc["signature"], validate=True)
    key.verify(sig, body, padding.PKCS1v15(), hashes.SHA256())
    item = json.loads(body)
    if not (item["schema"] == 1 and item["edition"] == game["id"]
            and item["channel"] == "stable" and item["abi"] == "arm64-v8a"
            and item["loaderSha"] == game["loaderSha"] and item["enabled"] is True
            and item["serial"] == serial and item["version"] == version
            and set(item["files"]) == set(game["allowedFiles"])):
        raise ValueError(f"Unexpected signed fixture {serial}")
    return item


def fields(item):
    # Pass only fields parsed from the verified bytes, never the history summary.
    values = [item[k] for k in ("serial", "version", "bytes", "sha256", "expires",
                                "unity", "minPatcher", "summary", "channel", "moduleId")]
    values.extend([len(item["sourceCodes"]), *item["sourceCodes"], len(item["files"])])
    for name, digest in item["files"].items():
        values.extend([name, digest])
    return list(map(str, values))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", default="java")
    parser.add_argument("--classpath", required=True)
    parser.add_argument("--archives", nargs=2, metavar=("ZIP_A", "ZIP_B"), default=[])
    args = parser.parse_args()
    games = json.loads((ASSETS / "catalog.json").read_bytes())["games"]
    game = next(game for game in games if game["id"] == EDITION)
    key = serialization.load_der_public_key((ASSETS / "release.der").read_bytes())
    with tempfile.TemporaryDirectory(dir=TESTS) as tmp:
        cache = Path(tmp) / f"{EDITION}-stable.json"
        cache.write_bytes(envelope(3))
        a = verify(cache.read_bytes(), key, game, 3, "0.7.0")
        response = envelope(4)
        bad = json.loads(response)
        body = base64.b64decode(bad["payload"]).replace(b"0.7.1", b"0.7.9")
        bad["payload"] = base64.b64encode(body).decode()
        try:
            verify(json.dumps(bad), key, game, 4, "0.7.1")
        except InvalidSignature:
            print("PASS signed A and rejection of modified B", flush=True)
        else:
            raise AssertionError("Modified B was accepted")
        b = verify(response, key, game, 4, "0.7.1")
        subprocess.run([args.java, "-Dfile.encoding=UTF-8", "--class-path", args.classpath,
                        str(TESTS / "SignedPromotion.java"), game["loaderSha"], game["dllPath"],
                        *fields(a), *fields(b), *args.archives], check=True)
        cache.write_bytes(response)
        verify(cache.read_bytes(), key, game, 4, "0.7.1")
        print("PASS isolated stable cache 0.7.0 -> 0.7.1")


if __name__ == "__main__":
    main()
