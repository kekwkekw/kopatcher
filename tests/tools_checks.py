"""Offline release tooling checks. Run with python -B tests/tools_checks.py."""
import argparse
import base64
import contextlib
import hashlib
import io
import json
from pathlib import Path
import shutil
import struct
import sys
import tempfile
import unittest
from unittest.mock import patch
import uuid
import zipfile

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'tools'))
import history
import patcher_feed
import publish
import verify


MVID = uuid.UUID('12345678-abcd-4a56-9012-3456789abcde')
EDITION = 'girlscreation-r18'
DLL = 'Mods/GCCanvas.dll'
VERSION = '1.0.11'
ZIP_NAME = f'GCCanvas-Android-ko-v{VERSION}.zip'
ENGINE = ROOT / 'out/engine/android/assets/engine/KoPatcher.Engine.dll'


def managed_dll(plus=False):
    """One .text section, one Module row and a non-first MVID in #GUID."""
    tables = struct.pack('<IBBBBQQI', 0, 2, 0, 3 if plus else 0, 1, 1, 0, 1)
    tables += struct.pack('<HIIII' if plus else '<HHHHH', 0, 1, 2, 0, 0)
    streams = [(b'#-' if plus else b'#~', tables),
               (b'#GUID', bytes(16) + MVID.bytes_le), (b'#Strings', b'\0fixture.dll\0')]
    version = b'v4.0.30319\0\0'
    root = struct.pack('<4sHHII', b'BSJB', 1, 1, 0, len(version)) + version
    root += struct.pack('<HH', 0, len(streams))
    headers = b''
    contents = b''
    start = len(root) + sum(8 + ((len(name) + 4) & ~3) for name, _ in streams)
    for name, data in streams:
        headers += struct.pack('<II', start + len(contents), len(data))
        headers += name + bytes(4 - len(name) % 4)
        contents += data + bytes(-len(data) % 4)
    metadata = root + headers + contents

    pe = bytearray(0x400)
    pe[:2] = b'MZ'
    struct.pack_into('<I', pe, 0x3c, 0x80)
    opt = 0x98
    size = 240 if plus else 224
    struct.pack_into('<4sHHIIIHH', pe, 0x80, b'PE\0\0', 0x8664 if plus else 0x14c,
                     1, 0, 0, 0, size, 0x2002)
    struct.pack_into('<H', pe, opt, 0x20b if plus else 0x10b)
    struct.pack_into('<II', pe, opt + 32, 0x2000, 0x200)
    struct.pack_into('<II', pe, opt + 56, 0x4000, 0x200)
    directories = opt + (112 if plus else 96)
    struct.pack_into('<I', pe, directories - 4, 16)
    struct.pack_into('<II', pe, directories + 14 * 8, 0x2000, 72)
    struct.pack_into('<8sIIII', pe, opt + size, b'.text', 0x200, 0x2000, 0x200, 0x200)
    struct.pack_into('<I', pe, opt + size + 36, 0x60000020)
    struct.pack_into('<IHHIII', pe, 0x200, 72, 2, 5, 0x2050, len(metadata), 1)
    pe[0x250:0x250 + len(metadata)] = metadata
    return bytes(pe)


class FormatChecks(unittest.TestCase):
    def test_version(self):
        for version in ('1.0.09', '01.0.0', '1.2', '1.1000000.0'):
            self.assertIsNone(publish.VERSION_RE.fullmatch(version), version)
        for version in ('0.7.4', '1.0.11', '2.2.0'):
            self.assertIsNotNone(publish.VERSION_RE.fullmatch(version), version)

    def test_paths(self):
        for name in ('Mods/a.dll', 'UserData/f.ttf', 'Plugins/p.dll', 'UserLibs/u.dll'):
            self.assertTrue(publish.is_safe_mod_path(name), name)
        for name in ('', '../x', '/etc/passwd', r'Mods/a\b', 'other/a.dll', 'Mods//a.dll',
                     'Mods/', 'Mods/./a', 'Mods/../a', 'Mods/a\x1f', 'Mods/a\x7f'):
            self.assertFalse(publish.is_safe_mod_path(name), name)

    def test_mvid(self):
        for plus in (False, True):
            data = managed_dll(plus)
            self.assertEqual(publish.extract_pe_mvid(data), str(MVID))
            for bad in (b'', b'dummy', data[:0x100], data.replace(b'BSJB', b'BSJX'),
                        data.replace(b'#GUID', b'#xxxx')):
                with self.assertRaises(ValueError):
                    publish.extract_pe_mvid(bad)

    @unittest.skipUnless(ENGINE.is_file(), 'local engine DLL absent')
    def test_engine_mvid(self):
        value = publish.extract_pe_mvid(ENGINE.read_bytes())
        self.assertEqual(str(uuid.UUID(value)), value)

    def test_live_repository(self):
        self.assertGreater(verify.check_all_channels(ROOT), 0)


class ReleaseChecks(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        cls.der = cls.key.public_key().public_bytes(
            serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)

    def setUp(self):
        stack = contextlib.ExitStack()
        self.addCleanup(stack.close)
        self.root = Path(stack.enter_context(tempfile.TemporaryDirectory()))
        self.stdout = stack.enter_context(contextlib.redirect_stdout(io.StringIO()))
        assets = self.root / 'app/src/main/assets'
        assets.mkdir(parents=True)
        (assets / 'release.der').write_bytes(self.der)
        shutil.copyfile(publish.ASSETS / 'catalog.json', assets / 'catalog.json')
        for module in (publish, patcher_feed):
            stack.enter_context(patch.object(module, 'ROOT', self.root))
            stack.enter_context(patch.object(module, 'signing_key', side_effect=AssertionError('test key required')))
        stack.enter_context(patch.object(verify, 'ASSETS', assets))
        stack.enter_context(patch.object(patcher_feed, 'apk_tools', return_value=(None, None)))
        self.live = self.root / 'channels'
        self.stage = self.root / 'staging'
        self.input = self.root / 'input'
        self.output = self.root / 'dist'
        self.archive = self.output / ZIP_NAME
        self.mod_feed = self.live / 'stable' / f'{EDITION}.json'
        self.apk_feed = self.live / 'patcher/stable.json'
        self.apk = self.root / 'KoPatcher-v2.2.0.apk'
        with zipfile.ZipFile(self.apk, 'w') as z:
            z.writestr('AndroidManifest.xml', b'manifest')
        (self.input / DLL).parent.mkdir(parents=True)
        (self.input / DLL).write_bytes(managed_dll())

    def build(self, *options, edition=EDITION, feeds=None, archive=None):
        source = ['--from-zip', str(archive)] if archive else ['--input', str(self.input)]
        args = publish.parse_args(['--edition', edition, '--version', VERSION, '--unity', '2021.3.43f1',
                                   '--code', '204', '--summary', 'fixture', '--feeds', str(feeds or self.live),
                                   '--output', str(self.output), *source, *options])
        publish.build(args, key=self.key, public_key_bytes=self.der)
        return verify.read_signed(args.feeds / 'stable' / f'{edition}.json')[1]

    def sign(self, version='2.2.0', feeds=None):
        args = argparse.Namespace(apk=self.apk.with_name(f'KoPatcher-v{version}.apk'), version=version,
                                  feeds=feeds or self.live, code=30, days=365, withdraw=False,
                                  summary='fixture', skip_apk_tools=True)
        patcher_feed.sign(args, key=self.key)

    def test_catalog_floors(self):
        for edition, floor in ((EDITION, 28), ('lilyange-r18', 26)):
            with self.assertRaisesRegex(ValueError, f'minimum {floor - 1} below catalog floor {floor}'):
                self.build('--minimum', str(floor - 1), edition=edition)

    def test_live_floor(self):
        info = self.build()
        game = next(g for g in json.loads((verify.ASSETS / 'catalog.json').read_bytes())['games']
                    if g['id'] == EDITION)
        with self.assertRaises(ValueError):
            verify.check_mod_files({**info, 'minPatcher': 27}, game)

    def test_mod_input_kind(self):
        info = self.build()
        history.record(self.mod_feed, self.archive, self.input / DLL, 'a'*40, self.root / 'history', 'released')
        record = self.root / 'history/released' / EDITION / 'stable/1.json'
        self.assertEqual(json.loads(record.read_bytes())['sourceKind'], 'build-input')
        self.assertEqual(verify.check_all_channels(self.root), 2)
        self.assertEqual(verify.source_kind('renamed.bin',info['files'][DLL],info), 'build-input')

    def test_auto_mvid(self):
        with self.assertRaisesRegex(ValueError, 'moduleId does not match DLL MVID'):
            self.build('--module-id', str(uuid.UUID(int=1)))
        info = self.build()
        self.assertEqual(info['moduleId'], str(MVID))
        self.assertEqual(info['minPatcher'], 28)
        self.assertNotIn('minSourceCode', info)
        self.assertNotIn('blockedSourceCodes', info)
        self.assertEqual(verify.verify_archive(self.mod_feed, self.archive, info, True), managed_dll())
        with zipfile.ZipFile(self.archive) as z:
            self.assertEqual(z.getinfo(DLL).date_time, (2026, 1, 1, 0, 0, 0))
        self.assertEqual(self.build('--module-id', str(MVID).upper())['sha256'], info['sha256'])

    def test_non_pe_requires_test_flag(self):
        (self.input / DLL).write_bytes(b'fixture')
        with self.assertRaises(ValueError):
            self.build()
        self.assertNotIn('moduleId', self.build('--allow-non-pe-dll'))

    def test_bump_codes(self):
        original = self.root / ZIP_NAME
        with zipfile.ZipFile(original, 'w', zipfile.ZIP_STORED) as z:
            z.comment = b'preserve exact bytes'
            z.writestr(DLL, managed_dll())
        raw = original.read_bytes()
        first = self.build(archive=original)
        info = self.build('--minimum', '30', '--code', '205', '--min-source-code', '203', '--block-code', '209',
                          '--block-code', '208', '--block-code', '209', archive=self.archive)
        self.assertEqual(info['serial'], first['serial'] + 1)
        self.assertEqual(info['sourceCodes'], [204, 205])
        self.assertEqual(info['minSourceCode'], 203)
        self.assertEqual(info['blockedSourceCodes'], [208, 209])
        self.assertEqual(self.archive.read_bytes(), raw)
        self.assertEqual(info['sha256'], hashlib.sha256(raw).hexdigest())
        self.assertEqual(info['sha256'], first['sha256'])
        self.assertEqual(info['bytes'], len(raw))
        verify.verify_archive(self.mod_feed, self.archive, info)

    def test_source_limits(self):
        for flag in ('--min-source-code', '--block-code'):
            with self.assertRaises(ValueError):
                self.build('--minimum', '30', flag, '0')
        info = self.build('--minimum', '30')
        for key, value in (('minSourceCode', 0), ('minSourceCode', True), ('blockedSourceCodes', None),
                           ('blockedSourceCodes', [False]), ('blockedSourceCodes', [-1]), ('version', '1.0.09')):
            with self.assertRaises(ValueError):
                verify.verify_archive(self.mod_feed, self.archive, {**info, key: value})

    def test_overlapping_source_codes(self):
        with self.assertRaisesRegex(ValueError, 'blockedSourceCodes overlaps sourceCodes'):
            self.build('--minimum', '30', '--block-code', '204')
        info = self.build('--minimum', '30', '--block-code', '209')
        with self.assertRaises(ValueError):
            verify.verify_archive(self.mod_feed, self.archive, {**info, 'blockedSourceCodes': [204, 209]})

    def check_v30_policy(self, *options):
        with self.assertRaisesRegex(ValueError, 'requires --minimum >= 30'):
            self.build('--minimum', '29', *options)
        info = self.build('--minimum', '30', *options)
        self.assertEqual(info['minPatcher'], 30)
        verify.verify_archive(self.mod_feed, self.archive, info)
        with self.assertRaises(ValueError):
            verify.verify_archive(self.mod_feed, self.archive, {**info, 'minPatcher': 29})
        return info

    def test_source_policy_minimum(self):
        for flag, code in (('--min-source-code', '203'), ('--block-code', '209')):
            with self.subTest(flag=flag):
                self.check_v30_policy(flag, code)

    def test_extra_file(self):
        extra = self.input / 'UserData/extra.txt'
        extra.parent.mkdir()
        extra.write_bytes(b'fixture')
        info = self.check_v30_policy()
        self.assertIn('UserData/extra.txt', info['files'])
        with self.assertRaises(ValueError):
            verify.verify_archive(self.mod_feed, self.archive, info, strict_catalog_files=True)
        for archive in (None, self.archive):
            with self.assertRaises(ValueError):
                self.build('--minimum', '30', '--strict-catalog-files', archive=archive)

    def test_unsafe_zip(self):
        archive = self.root / ZIP_NAME
        for name in ('Mods/', 'Mods/../a', 'other/extra', r'Mods/a\b'):
            with zipfile.ZipFile(archive, 'w') as z:
                z.writestr(DLL, managed_dll())
                z.writestr(name.replace('\\', '!'), b'')
            # Windows normalizes backslashes when writing ZIP entries.
            if '\\' in name:
                archive.write_bytes(archive.read_bytes().replace(b'Mods/a!b', b'Mods/a\\b'))
            with self.assertRaises(ValueError):
                self.build(archive=archive)

    def test_mod_serial_floor(self):
        self.build()
        with self.assertRaisesRegex(ValueError, 'Staging feed is missing or behind live channel serial'):
            self.build(feeds=self.stage)
        shutil.copytree(self.live, self.stage)
        self.build()
        with self.assertRaisesRegex(ValueError, 'Staging feed is missing or behind live channel serial'):
            self.build(feeds=self.stage)

    def test_patcher_version_and_serial(self):
        with self.assertRaisesRegex(ValueError, 'check filename and version'):
            self.sign(version='2.2.01')
        self.sign()
        with self.assertRaisesRegex(ValueError, 'Staging feed is missing or behind live channel serial'):
            self.sign(feeds=self.stage)
        shutil.copytree(self.live, self.stage)
        self.sign()
        with self.assertRaisesRegex(ValueError, 'Staging feed is missing or behind live channel serial'):
            self.sign(feeds=self.stage)

    def test_apk_tools(self):
        verify_apk = patcher_feed.verify_apk_identity
        with self.assertRaisesRegex(RuntimeError, 'aapt2/apksigner required'):
            verify_apk(self.apk, 30, '2.2.0')
        badging = "package: name='kr.kopatcher.app' versionCode='30' versionName='2.2.0'\n"
        certs = 'Signer #1 certificate SHA-256 digest: ' + patcher_feed.EXPECTED_PATCHER_CERT + '\n'
        with patch.object(patcher_feed, 'apk_tools', return_value=('aapt2', ['java', '-jar', 'apksigner.jar'])), \
                patch.object(patcher_feed.subprocess, 'run') as run:
            run.side_effect = [argparse.Namespace(stdout=s) for s in (badging, certs)]
            verify_apk(self.apk, 30, '2.2.0')
            self.assertEqual(run.call_args_list[0].args[0], ['aapt2', 'dump', 'badging', str(self.apk)])
            self.assertEqual(run.call_args_list[1].args[0],
                             ['java', '-jar', 'apksigner.jar', 'verify', '--print-certs', str(self.apk)])
            for change in ('kr.kopatcher.app', '30', '2.2.0'):
                run.side_effect = [argparse.Namespace(stdout=badging.replace(change, change + '1'))]
                with self.assertRaisesRegex(ValueError, 'package or version'):
                    verify_apk(self.apk, 30, '2.2.0')
            run.side_effect = [argparse.Namespace(stdout=s) for s in (badging, certs)]
            with self.assertRaisesRegex(ValueError, 'certificate'):
                verify_apk(self.apk, 30, '2.2.0', expected_cert='0' * 64)
        with zipfile.ZipFile(self.apk, 'w') as z:
            z.writestr('other.xml', b'')
        with self.assertRaisesRegex(ValueError, 'AndroidManifest.xml'):
            self.sign()

    def record(self, source):
        history.record(self.apk_feed, self.apk, source, 'a' * 40, self.root / 'history', 'released')

    def test_source_provenance(self):
        self.sign()
        with self.assertRaisesRegex(ValueError, 'source must not be the same file as artifact'):
            self.record(self.apk)
        other = self.root / 'other.APK'
        other.write_bytes(b'other')
        with self.assertRaisesRegex(ValueError, 'APK binary cannot be recorded as source archive'):
            self.record(other)
        source = self.root / 'source.zip'
        shutil.copyfile(self.apk, source)
        with self.assertRaisesRegex(ValueError, 'sourceSha256 matches artifact sha256'):
            self.record(source)
        with zipfile.ZipFile(source, 'w') as z:
            z.writestr('README.md', b'fixture')
        self.record(source)
        path = self.root / 'history/released/patcher/stable/1.json'
        doc = json.loads(path.read_bytes())
        self.assertEqual(doc['sourceFile'], source.name)
        self.assertEqual(doc['sourceKind'], 'source')
        self.assertEqual(doc['sourceSha256'], hashlib.sha256(source.read_bytes()).hexdigest())
        self.assertEqual(verify.check_all_channels(self.root), 2)
        path.write_bytes(path.read_bytes().replace(b'\n', b'\r\n'))
        self.record(source)
        for field, value in (('sourceFile', self.apk.name), ('sourceSha256', doc['metadata']['sha256']),
                             ('metadata', {**doc['metadata'], 'code': 31})):
            path.write_bytes(json.dumps({**doc, field: value}).encode())
            with self.assertRaises(ValueError):
                verify.check_all_channels(self.root)

    def test_legacy_serial_exceptions(self):
        self.sign()
        _, info = verify.read_signed(self.apk_feed)
        folder = self.root / 'history/released/patcher/stable'
        folder.mkdir(parents=True)
        for serial in (5, 6, 7):
            data = {**info, 'serial': serial}
            raw = json.dumps(data).encode()
            signature = self.key.sign(raw, padding.PKCS1v15(), hashes.SHA256())
            envelope = dict(payload=base64.b64encode(raw).decode(), signature=base64.b64encode(signature).decode())
            doc = dict(stage='released', sourceBase='a' * 40, metadata=data, signed=envelope,
                       artifact=self.apk.name, sourceFile=self.apk.name, sourceSha256=info['sha256'])
            (folder / f'{serial}.json').write_bytes(json.dumps(doc).encode())
            if serial < 7:
                # Test the legacy source exceptions independently of live rollback checks.
                self.apk_feed.write_bytes(json.dumps(envelope).encode())
                self.assertEqual(verify.check_all_channels(self.root), serial - 3)
            else:
                with self.assertRaises(ValueError):
                    verify.check_all_channels(self.root)

    def test_serial_and_payload(self):
        self.sign()
        first = self.apk_feed.read_bytes()
        self.sign()
        latest = self.apk_feed.read_bytes()
        source = self.root / 'source.zip'
        source.write_bytes(b'fixture')
        self.record(source)
        self.apk_feed.write_bytes(first)
        with self.assertRaisesRegex(ValueError, 'behind released history'):
            verify.check_all_channels(self.root)
        info = json.loads(base64.b64decode(json.loads(latest)['payload']))
        raw = json.dumps({**info, 'summary': 'conflict'}).encode()
        sig = self.key.sign(raw, padding.PKCS1v15(), hashes.SHA256())
        self.apk_feed.write_text(json.dumps(dict(payload=base64.b64encode(raw).decode(),
                                                 signature=base64.b64encode(sig).decode())))
        with self.assertRaisesRegex(ValueError, 'conflicts with released serial'):
            verify.check_all_channels(self.root)
        self.apk_feed.write_bytes(latest)
        self.sign()
        self.assertEqual(verify.check_all_channels(self.root), 2)

    def test_expiry(self):
        info = self.build()
        with patch.object(verify.time, 'time', return_value=info['expires'] - 86400):
            self.assertEqual(verify.check_all_channels(self.root), 1)
            self.assertIn('::warning::', self.stdout.getvalue())
        with patch.object(verify.time, 'time', return_value=info['expires']):
            with self.assertRaisesRegex(ValueError, 'Expired release'):
                verify.check_all_channels(self.root)


def check_license_files():
    for name in (
        'LICENSE',
        'NOTICE',
        'THIRD_PARTY_LICENSES/LGPL-3.0.txt',
        'THIRD_PARTY_LICENSES/LemonLoader-NOTICE.txt',
        'THIRD_PARTY_LICENSES/THIRD_PARTY_NOTICES.md',
    ):
        path = ROOT / name
        if not path.is_file() or not path.stat().st_size:
            raise AssertionError(f'Missing or empty license file: {name}')


def main():
    check_license_files()
    unittest.main(verbosity=2)


if __name__ == '__main__':
    main()
