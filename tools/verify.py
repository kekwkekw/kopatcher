"""Verify a signed release archive or audit published metadata offline."""
import argparse
import hashlib
import io
import json
import re
import time
import zipfile
from pathlib import Path

from cryptography.hazmat.primitives import serialization

if __package__:
    from .publish import ROOT, VERSION_RE, is_safe_mod_path, signed_payload, validate_source_limits
else:
    from publish import ROOT, VERSION_RE, is_safe_mod_path, signed_payload, validate_source_limits


ASSETS = ROOT / 'app/src/main/assets'
SHA256_RE = re.compile('[a-f0-9]{64}')


def check(ok):
    if not ok:
        raise ValueError('Release mismatch')


def positive(value):
    return type(value) is int and value > 0


def check_header(info, now, live=True):
    check(type(info['schema']) is int and info['schema'] == 1 and positive(info['serial']))
    check(type(info['issued']) is int and type(info['expires']) is int)
    check(info['issued'] <= now + 3600 and info['expires'] > info['issued'])
    if live and info['expires'] <= now:
        raise ValueError('Expired release')


def read_signed(feed):
    doc = json.loads(feed.read_bytes())
    key = serialization.load_der_public_key((ASSETS / 'release.der').read_bytes())
    info = signed_payload(doc, key)
    check_header(info, time.time())
    return doc, info


def check_mod_files(info, game, strict_catalog_files=False):
    check(info['minPatcher'] >= game.get('minPatcher', 24))
    files = info['files']
    check(isinstance(files, dict) and all(is_safe_mod_path(name) for name in files))
    check(game['dllPath'] in files)
    catalog_files = sorted(files) == sorted(game['allowedFiles'])
    if strict_catalog_files:
        check(catalog_files)
    min_source = info.get('minSourceCode')
    blocked = info.get('blockedSourceCodes', [])
    source_codes = info.get('sourceCodes', [])
    validate_source_limits(min_source, blocked)
    check(not (set(blocked) & set(source_codes)))
    needs_v30 = not catalog_files or min_source is not None or bool(blocked)
    if needs_v30:
        check(info.get('minPatcher', 0) >= 30)


def verify_archive(feed, zip_path, info, strict_catalog_files=False):
    game = next(g for g in json.loads((ASSETS / 'catalog.json').read_bytes())['games'] if g['id'] == feed.stem)
    check(VERSION_RE.fullmatch(info['version']))
    check(info['edition'] == game['id'] and info['channel'] == feed.parent.name)
    check(info['abi'] == 'arm64-v8a' and info['loaderSha'] == game['loaderSha'])
    check_mod_files(info, game, strict_catalog_files)
    check(zip_path.name == game['artifact'] + '-v' + info['version'] + '.zip')
    check(zip_path.stat().st_size == info['bytes'])
    raw = zip_path.read_bytes()
    check(len(raw) == info['bytes'] and hashlib.sha256(raw).hexdigest() == info['sha256'])
    dll = None
    with zipfile.ZipFile(io.BytesIO(raw)) as z:
        check(sorted(z.namelist()) == sorted(info['files']))
        for entry in z.infolist():
            check(entry.orig_filename == entry.filename)
            data = z.read(entry)
            check(hashlib.sha256(data).hexdigest() == info['files'][entry.filename])
            if entry.filename == game['dllPath']:
                dll = data
    print(info['edition'], info['version'], info['serial'], info['enabled'], info['sha256'])
    return dll


def verify(feed, zip_path):
    _, info = read_signed(feed)
    verify_archive(feed, zip_path, info)


def check_live_schema(info, relative, games):
    check(VERSION_RE.fullmatch(info['version']) and positive(info['bytes']) and SHA256_RE.fullmatch(info['sha256']))
    check(isinstance(info['enabled'], bool) and isinstance(info['summary'], str))
    if info.get('type') == 'patcher':
        check(relative == Path('patcher/stable.json') and info['channel'] == 'stable')
        check(info['package'] == 'kr.kopatcher.app' and positive(info['code']))
    else:
        check(info['channel'] in ('stable', 'beta') and info['edition'] in games)
        check(relative == Path(info['channel']) / (info['edition'] + '.json'))
        game = games[info['edition']]
        check(info['abi'] == 'arm64-v8a' and info['loaderSha'] == game['loaderSha'])
        check(positive(info['minPatcher']) and isinstance(info['unity'], str))
        check(isinstance(info['sourceCodes'], list) and all(map(positive, info['sourceCodes'])))
        check_mod_files(info, game)
        check(all(SHA256_RE.fullmatch(sha) for sha in info['files'].values()))


def source_kind(name, sha, info):
    if sha in info.get('files', {}).values() or Path(name).suffix.lower() == '.dll':
        return 'build-input'
    return 'source'


def check_record(record, info, relative):
    check(record['stage'] == 'released' and record['metadata'] == info)
    scope = 'patcher' if info.get('type') == 'patcher' else info['edition']
    check(relative == Path(scope) / info['channel'] / f"{info['serial']}.json")
    check(SHA256_RE.fullmatch(record['sourceSha256']))
    if 'sourceKind' in record:
        check(record['sourceKind'] == source_kind(record['sourceFile'], record['sourceSha256'], info))
    if relative.as_posix() not in ('patcher/stable/5.json', 'patcher/stable/6.json'):
        check(record['sourceFile'] != record['artifact'] and record['sourceSha256'] != info['sha256'])


def check_all_channels(root: Path = None, warn_days: int = 45) -> int:
    root = ROOT if root is None else Path(root)
    assets = root / 'app/src/main/assets'
    key = serialization.load_der_public_key((assets / 'release.der').read_bytes())
    games = {g['id']: g for g in json.loads((assets / 'catalog.json').read_bytes())['games']}
    now = time.time()
    count = 0
    current = {}
    for directory, live in ((root / 'channels', True), (root / 'history/released', False)):
        for path in sorted(directory.rglob('*.json')):
            relative = path.relative_to(directory)
            try:
                doc = json.loads(path.read_bytes())
                info = signed_payload(doc if live else doc['signed'], key)
                check_header(info, now, live)
                channel = ('patcher' if info.get('type') == 'patcher' else info['edition'], info['channel'])
                if live:
                    check_live_schema(info, relative, games)
                    current[channel] = info
                    remaining = info['expires'] - now
                    if remaining < warn_days * 86400:
                        print(f'::warning::{path.relative_to(root)} expires in {remaining / 86400:.1f} days')
                else:
                    check_record(doc, info, relative)
                    # A live release may precede its journal entry. Never go backwards.
                    offer = current.get(channel)
                    if offer is not None:
                        if offer['serial'] < info['serial']:
                            raise ValueError('Live serial behind released history')
                        if offer['serial'] == info['serial'] and offer != info:
                            raise ValueError('Live payload conflicts with released serial')
            except (KeyError, TypeError, ValueError) as exc:
                raise ValueError(f'{path}: {exc}') from exc
            count += 1
    return count


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--check-live', action='store_true')
    parser.add_argument('--warn-days', type=int, default=45)
    parser.add_argument('feed', type=Path, nargs='?')
    parser.add_argument('zip', type=Path, nargs='?')
    args = parser.parse_args()
    if args.check_live:
        if args.feed or args.zip:
            parser.error('--check-live does not take a feed or ZIP')
        print('Verified', check_all_channels(warn_days=args.warn_days), 'files')
    elif args.feed and args.zip:
        verify(args.feed, args.zip)
    else:
        parser.error('provide --check-live or <feed> <zip>')
