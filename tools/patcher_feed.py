"""Prepare a signed APK notice offline. Does not upload the APK or notice."""
import argparse
import base64
import json
import os
import re
import shutil
import subprocess
import time
import zipfile
from pathlib import Path

from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.asymmetric import padding

if __package__:
    from .publish import DEFAULT_FEED_DAYS, ROOT, VERSION_RE, digest, previous_release, signing_key
else:
    from publish import DEFAULT_FEED_DAYS, ROOT, VERSION_RE, digest, previous_release, signing_key


EXPECTED_PATCHER_CERT = 'cd90ac8ff1ed0173defe6b8033e2edc6ba2acc17729cd19a126c73846d414e69'


def toolchain_path():
    override = os.environ.get('KOPATCHER_TOOLCHAIN_CONFIG')
    if override:
        return Path(override)
    # The repo and its worktrees are at different depths below the workspace.
    for parent in ROOT.parents:
        path = parent / '_shared/config/toolchain.local.json'
        if path.is_file():
            return path
    return None


def apk_tools():
    path = toolchain_path()
    config = json.loads(path.read_bytes()) if path and path.is_file() else {}
    dirs = []
    if config.get('apksigner_jar'):
        dirs.append(Path(config['apksigner_jar']).parent.parent)
    if config.get('zipalign'):
        dirs.append(Path(config['zipalign']).parent)
    for var in ('ANDROID_HOME', 'ANDROID_SDK_ROOT'):
        if os.environ.get(var):
            tools = Path(os.environ[var]) / 'build-tools'
            dirs.extend(sorted(tools.glob('*'), reverse=True))

    def resolve(keys, names, command):
        paths = [Path(config[k]) for k in keys if config.get(k)]
        paths.extend(folder / name for folder in dirs for name in names)
        for path in paths:
            if path.is_file():
                return str(path)
        return shutil.which(command)

    aapt = resolve(('aapt2',), ('aapt2', 'aapt2.exe'), 'aapt2')
    signer = resolve(('apksigner', 'apksigner_jar'),
                     ('apksigner', 'apksigner.bat', 'lib/apksigner.jar'), 'apksigner')
    if signer and signer.lower().endswith('.jar'):
        java = config.get('java') or shutil.which('java')
        signer = [java, '-jar', signer] if java else None
    elif signer:
        signer = [signer]
    return aapt, signer


def verify_apk_identity(apk: Path, expected_code: int, expected_version: str,
                        expected_pkg: str = 'kr.kopatcher.app', expected_cert: str = EXPECTED_PATCHER_CERT,
                        allow_missing_tools: bool = False):
    try:
        with zipfile.ZipFile(apk) as archive:
            if 'AndroidManifest.xml' not in archive.namelist() or archive.testzip() is not None:
                raise ValueError('Invalid APK or missing AndroidManifest.xml')
    except zipfile.BadZipFile as exc:
        raise ValueError('Invalid APK or missing AndroidManifest.xml') from exc

    aapt, signer = apk_tools()
    if not allow_missing_tools and not (aapt and signer):
        raise RuntimeError('aapt2/apksigner required to verify APK identity; pass --skip-apk-tools only for synthetic tests')

    def output(command):
        return subprocess.run(command, check=True, stdout=subprocess.PIPE,
                              encoding='utf-8', errors='replace').stdout

    if aapt:
        badging = output([aapt, 'dump', 'badging', str(apk)])
        line = next((line for line in badging.splitlines() if line.startswith('package:')), '')
        fields = dict(re.findall(r"(?:^|\s)(\w+)='([^']*)'", line))
        if (fields.get('name') != expected_pkg or fields.get('versionCode') != str(expected_code)
                or fields.get('versionName') != expected_version):
            raise ValueError('APK package or version mismatch')
    if signer:
        certs = output([*signer, 'verify', '--print-certs', str(apk)])
        digests = re.findall(r'^(?:Signer #\d+|V\d+(?:\.\d+)? Signer:)\s+certificate SHA-256 digest:\s*([0-9a-fA-F:]+)\s*$', certs, re.M)
        if {d.replace(':', '').lower() for d in digests} != {expected_cert.lower()}:
            raise ValueError('APK signing certificate mismatch')


def sign(a, key=None):
    version = a.version
    if not VERSION_RE.fullmatch(version) or a.apk.name != f'KoPatcher-v{version}.apk':
        raise ValueError('check filename and version')
    relative = Path('patcher/stable.json')
    feed = a.feeds / relative
    if key is None:
        key = signing_key()
    old = previous_release(a.feeds, ROOT / 'channels', relative, key.public_key())
    verify_apk_identity(a.apk, a.code, version, allow_missing_tools=getattr(a, 'skip_apk_tools', False))
    now = int(time.time())
    d = dict(type='patcher', package='kr.kopatcher.app', schema=1, channel='stable', serial=1,
             issued=now, expires=now + a.days * 86400, version=version, code=a.code,
             enabled=not a.withdraw, summary=a.summary, bytes=a.apk.stat().st_size, sha256=digest(a.apk.read_bytes()))
    if old is not None:
        if old['type'] != 'patcher' or old['package'] != d['package'] or old['code'] > d['code']:
            raise ValueError('invalid prior release or downgrade')
        if old['code'] == d['code']:
            if old['version'] != version or old['sha256'] != d['sha256']:
                raise ValueError('same code, different APK')
        elif tuple(map(int, version.split('.'))) <= tuple(map(int, old['version'].split('.'))):
            raise ValueError('version did not increase')
        d['serial'] = old['serial'] + 1
    raw = json.dumps(d, separators=(',', ':'), sort_keys=True, ensure_ascii=False).encode()
    signature = key.sign(raw, padding.PKCS1v15(), hashes.SHA256())
    feed.parent.mkdir(exist_ok=True, parents=True)
    envelope = dict(payload=base64.b64encode(raw).decode(), signature=base64.b64encode(signature).decode())
    feed.write_bytes((json.dumps(envelope, indent=2) + '\n').encode())
    print(feed, d['serial'], d['sha256'])


if __name__ == '__main__':
    p = argparse.ArgumentParser()
    p.add_argument('apk', type=Path)
    p.add_argument('--version', required=True)
    p.add_argument('--code', type=int, required=True)
    p.add_argument('--summary', required=True)
    p.add_argument('--days', type=int, default=DEFAULT_FEED_DAYS)
    p.add_argument('--feeds', type=Path, default=ROOT / 'channels')
    p.add_argument('--withdraw', action='store_true')
    p.add_argument('--skip-apk-tools', action='store_true', help='Allow missing tools for synthetic tests only')
    a = p.parse_args()
    if not 1 <= a.days <= 365 or a.code < 1:
        p.error('invalid lifetime or versionCode')
    sign(a)
