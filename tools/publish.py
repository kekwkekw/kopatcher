"""Offline release packager. Signing uses a separate current-user DPAPI key on Windows."""
import argparse, base64, hashlib, io, json, os, re, struct, time, uuid, zipfile
from pathlib import Path
from cryptography.hazmat.primitives import serialization, hashes
from cryptography.hazmat.primitives.asymmetric import rsa, padding

ROOT=Path(__file__).resolve().parents[1]
ASSETS=ROOT/'app/src/main/assets'
PUBLIC=ASSETS/'release.der'
DEFAULT_FEED_DAYS=365
VERSION_RE = re.compile(r'(?:0|[1-9][0-9]{0,5})(?:\.(?:0|[1-9][0-9]{0,5})){2}')
ALLOWED_PREFIXES = ('Mods/', 'UserData/', 'Plugins/', 'UserLibs/')


def is_safe_mod_path(path: str) -> bool:
    return (isinstance(path, str) and path.startswith(ALLOWED_PREFIXES)
            and '\\' not in path and not any(ord(c) < 0x20 or ord(c) == 0x7f for c in path)
            and all(part not in ('', '.', '..') for part in path.split('/')))


def extract_pe_mvid(pe_bytes: bytes) -> str:
    """Read the Module row's GUID heap index without loading the assembly."""
    def require(ok):
        if not ok:
            raise ValueError('Invalid .NET PE or missing MVID')

    def block(data, start, size):
        require(0 <= start <= start + size <= len(data))
        return data[start:start + size]

    def number(data, offset, size=4):
        return int.from_bytes(block(data, offset, size), 'little')

    pe = memoryview(pe_bytes)
    require(pe[:2] == b'MZ')
    header = number(pe, 0x3c)
    require(pe[header:header + 4] == b'PE\0\0')
    section_count = number(pe, header + 6, 2)
    opt = block(pe, header + 24, number(pe, header + 20, 2))
    directories = {0x10b: 96, 0x20b: 112}.get(number(opt, 0, 2))
    require(directories is not None and number(opt, directories - 4) > 14)
    sections = block(pe, header + 24 + len(opt), section_count * 40)

    def rva_block(rva, size):
        for offset in range(0, len(sections), 40):
            address, raw_size, raw = struct.unpack_from('<III', sections, offset + 12)
            delta = rva - address
            if 0 <= delta and delta + size <= raw_size:
                return block(pe, raw + delta, size)
        raise ValueError('Invalid .NET PE RVA')

    clr_entry = directories + 8 * 14
    clr = rva_block(number(opt, clr_entry), number(opt, clr_entry + 4))
    metadata = bytes(rva_block(number(clr, 8), number(clr, 12)))
    require(metadata[:4] == b'BSJB')
    pos = (16 + number(metadata, 12) + 3) & ~3
    count = number(metadata, pos + 2, 2)
    pos += 4
    streams = {}
    for _ in range(count):
        start, size = number(metadata, pos), number(metadata, pos + 4)
        end = metadata.find(b'\0', pos + 8, pos + 40)
        require(end >= 0)
        name = metadata[pos + 8:end]
        require(name not in streams)
        streams[name] = block(memoryview(metadata), start, size)
        pos = (end + 4) & ~3

    tables = streams.get(b'#~', streams.get(b'#-', b''))
    guids = streams.get(b'#GUID', b'')
    heaps = number(tables, 6, 1)
    valid = number(tables, 8, 8)
    require(valid & 1 and number(tables, 24) == 1)
    # The Module table is first. Each present table has a 4-byte row count.
    row = 24 + 4 * valid.bit_count()
    if heaps & 0x40:
        row += 4  # ExtraData in an uncompressed tables stream
    string_size = 4 if heaps & 1 else 2
    guid_size = 4 if heaps & 2 else 2
    index = number(tables, row + 2 + string_size, guid_size)
    require(index > 0)
    mvid = block(guids, (index - 1) * 16, 16)
    return str(uuid.UUID(bytes_le=bytes(mvid)))


def digest(b):return hashlib.sha256(b).hexdigest()
def signing_key(create=False):
    import win32crypt
    path=Path(os.environ['LOCALAPPDATA'])/'KoPatcherPublisher'/'channels-v1.dpapi'
    if create:
        if PUBLIC.exists() or path.exists():raise SystemExit('Key already provisioned')
        key=rsa.generate_private_key(public_exponent=65537,key_size=3072)
        priv=key.private_bytes(serialization.Encoding.DER,serialization.PrivateFormat.PKCS8,serialization.NoEncryption())
        path.parent.mkdir(parents=True,exist_ok=True)
        with path.open('xb') as fp:fp.write(win32crypt.CryptProtectData(priv,'KoPatcher release metadata',None,None,None,1))
        PUBLIC.write_bytes(key.public_key().public_bytes(serialization.Encoding.DER,serialization.PublicFormat.SubjectPublicKeyInfo))
    key=serialization.load_der_private_key(win32crypt.CryptUnprotectData(path.read_bytes(),None,None,None,1)[1],None)
    if key.public_key().public_numbers()!=serialization.load_der_public_key(PUBLIC.read_bytes()).public_numbers():
        raise SystemExit('Publisher does not match app trust root')
    return key


def signed_payload(envelope, public_key):
    payload = base64.b64decode(envelope['payload'], validate=True)
    signature = base64.b64decode(envelope['signature'], validate=True)
    public_key.verify(signature, payload, padding.PKCS1v15(), hashes.SHA256())
    return json.loads(payload)


def previous_release(feeds, live_root, relative, public_key):
    def read(path):
        return signed_payload(json.loads(path.read_bytes()), public_key)

    feed = feeds / relative
    previous = read(feed) if feed.exists() else None
    live = live_root / relative
    if feeds.resolve() != live_root.resolve() and live.exists():
        current = read(live)
        if previous is None or previous['serial'] < current['serial']:
            raise ValueError('Staging feed is missing or behind live channel serial')
    return previous


def validate_mod_files(files, game, strict_catalog_files):
    if (len(files) != len(set(files)) or not all(is_safe_mod_path(f) for f in files)
            or game['dllPath'] not in files
            or (strict_catalog_files and sorted(files) != sorted(game['allowedFiles']))):
        raise ValueError('Unexpected package contents')


def validate_source_limits(minimum, blocked):
    if minimum is not None and (type(minimum) is not int or minimum <= 0):
        raise ValueError('minSourceCode must be a positive integer')
    if not isinstance(blocked, list) or any(type(code) is not int or code <= 0 for code in blocked):
        raise ValueError('blockedSourceCodes must be a list of positive integers')


def package(args, game, name):
    source_zip = getattr(args, 'from_zip', None)
    directory = getattr(args, 'input', None)
    strict = getattr(args, 'strict_catalog_files', False)
    if (source_zip is None) == (directory is None):
        raise ValueError('Specify exactly one of --input and --from-zip')

    file_hashes = {}
    if source_zip is not None:
        if source_zip.name != name:
            raise ValueError('Unexpected ZIP filename')
        body = source_zip.read_bytes()
        with zipfile.ZipFile(io.BytesIO(body)) as archive:
            entries = archive.infolist()
            validate_mod_files([entry.orig_filename for entry in entries], game, strict)
            for entry in entries:
                if entry.is_dir() or entry.filename != entry.orig_filename:
                    raise ValueError('Unexpected package contents')
                data = archive.read(entry)
                file_hashes[entry.filename] = digest(data)
                if entry.filename == game['dllPath']:
                    dll = data
    else:
        files = sorted(f.relative_to(directory).as_posix() for f in directory.rglob('*') if f.is_file())
        validate_mod_files(files, game, strict)
        raw = io.BytesIO()
        with zipfile.ZipFile(raw, 'w') as archive:
            for path in files:
                data = (directory / path).read_bytes()
                file_hashes[path] = digest(data)
                if path == game['dllPath']:
                    dll = data
                entry = zipfile.ZipInfo(path, (2026, 1, 1, 0, 0, 0))
                entry.create_system = 0
                archive.writestr(entry, data, compress_type=zipfile.ZIP_DEFLATED)
        body = raw.getvalue()
    return body, file_hashes, dll


def build(args, key=None, public_key_bytes=None):
    games = json.loads((ASSETS / 'catalog.json').read_bytes())['games']
    game = next(g for g in games if g['id'] == args.edition)
    version = args.version
    if not VERSION_RE.fullmatch(version):
        raise ValueError('version')
    floor = int(game.get('minPatcher', 24))
    minimum = floor if args.minimum is None else args.minimum
    if minimum < floor:
        raise ValueError(f'minimum {minimum} below catalog floor {floor}')
    min_source = getattr(args, 'min_source_code', None)
    blocked = getattr(args, 'block_code', [])
    validate_source_limits(min_source, blocked)
    source_codes = args.code
    if set(blocked) & set(source_codes):
        raise ValueError('blockedSourceCodes overlaps sourceCodes')

    name = game['artifact'] + '-v' + version + '.zip'
    body, file_hashes, dll = package(args, game, name)
    needs_v30 = sorted(file_hashes) != sorted(game['allowedFiles']) or min_source is not None or bool(blocked)
    if needs_v30 and minimum < 30:
        raise ValueError('Using extra mod files, minSourceCode, or blockedSourceCodes requires --minimum >= 30')
    supplied = str(uuid.UUID(args.module_id)) if args.module_id is not None else None
    if getattr(args, 'allow_non_pe_dll', False) and not dll.startswith(b'MZ'):
        module_id = supplied
    else:
        module_id = extract_pe_mvid(dll)
        if supplied is not None and supplied != module_id:
            raise ValueError('moduleId does not match DLL MVID')

    sha = digest(body)
    dst = args.output / name
    if dst.exists() and digest(dst.read_bytes()) != sha:
        raise ValueError('Never replace a published artifact')
    if public_key_bytes is not None:
        public_key = serialization.load_der_public_key(public_key_bytes)
    else:
        public_key = key.public_key() if key is not None else serialization.load_der_public_key(PUBLIC.read_bytes())
    relative = Path(args.channel) / (args.edition + '.json')
    previous = previous_release(args.feeds, ROOT / 'channels', relative, public_key)
    seq = 1
    if previous is not None:
        seq = previous['serial'] + 1
        if tuple(map(int, version.split('.'))) < tuple(map(int, previous['version'].split('.'))):
            raise ValueError('downgrade')
        if version == previous['version']:
            if sha != previous['sha256']:
                raise ValueError('version collision')
            if previous.get('moduleId') != module_id:
                raise ValueError('module id changed')

    now = int(time.time())
    release = dict(schema=1, edition=args.edition, channel=args.channel, serial=seq,
                   issued=now, expires=now + args.days * 86400, version=version,
                   enabled=not args.withdraw, bytes=len(body), sha256=sha, files=file_hashes,
                   sourceCodes=source_codes, unity=args.unity, loaderSha=game['loaderSha'],
                   minPatcher=minimum, abi='arm64-v8a', summary=args.summary)
    if module_id is not None:
        release['moduleId'] = module_id
    if min_source is not None:
        release['minSourceCode'] = min_source
    if blocked:
        release['blockedSourceCodes'] = sorted(set(blocked))

    payload = json.dumps(release, separators=(',', ':'), ensure_ascii=False, sort_keys=True).encode()
    if key is None:
        key = signing_key()
    sig = key.sign(payload, padding.PKCS1v15(), hashes.SHA256())
    args.output.mkdir(parents=True, exist_ok=True)
    if not dst.exists():
        with dst.open('xb') as out:
            out.write(body)
    feed = args.feeds / relative
    feed.parent.mkdir(parents=True, exist_ok=True)
    envelope = dict(payload=base64.b64encode(payload).decode(), signature=base64.b64encode(sig).decode())
    feed.write_bytes((json.dumps(envelope, indent=2) + '\n').encode())
    print(name, sha, 'serial', seq, 'bytes', len(body))


def parse_args(argv=None):
    p = argparse.ArgumentParser()
    for field in ['edition', 'version', 'summary', 'unity']:
        p.add_argument('--' + field, required=True)
    p.add_argument('--channel', choices=['stable', 'beta'], default='stable')
    p.add_argument('--code', type=int, action='append', required=True)
    source = p.add_mutually_exclusive_group(required=True)
    source.add_argument('--input', type=Path)
    source.add_argument('--from-zip', type=Path)
    p.add_argument('--output', type=Path, required=True)
    p.add_argument('--module-id', help='Check the expected assembly MVID')
    p.add_argument('--strict-catalog-files', action='store_true')
    p.add_argument('--allow-non-pe-dll', action='store_true', help='Synthetic test fixtures only')
    p.add_argument('--feeds', type=Path, default=ROOT / 'channels')
    p.add_argument('--minimum', type=int)
    p.add_argument('--min-source-code', type=int)
    p.add_argument('--block-code', type=int, action='append', default=[])
    p.add_argument('--days', type=int, default=DEFAULT_FEED_DAYS)
    p.add_argument('--withdraw', action='store_true')
    args = p.parse_args(argv)
    if not 1 <= args.days <= 365:
        p.error('days must be 1..365')
    return args


if __name__ == '__main__':
    import sys
    if sys.argv[1:] == ['init-key']:
        signing_key(True)
        print('Public trust key:', digest(PUBLIC.read_bytes()))
    else:
        build(parse_args())
