"""Offline release packager. Signing uses a separate current-user DPAPI key on Windows."""
import argparse, base64, hashlib, io, json, os, re, time, zipfile
from pathlib import Path
from cryptography.hazmat.primitives import serialization, hashes
from cryptography.hazmat.primitives.asymmetric import rsa, padding

ROOT=Path(__file__).resolve().parents[1]
ASSETS=ROOT/'app/src/main/assets'
PUBLIC=ASSETS/'release.der'
DEFAULT_FEED_DAYS=365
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

def build(args):
    games=json.loads((ASSETS/'catalog.json').read_bytes())['games']
    game=next(g for g in games if g['id']==args.edition)
    version=args.version
    if not re.fullmatch(r'\d+\.\d+\.\d+',version):raise ValueError('version')
    files=sorted(f.relative_to(args.input).as_posix() for f in args.input.rglob('*') if f.is_file())
    if files!=sorted(game['allowedFiles']):raise ValueError('Unexpected package contents')
    file_hashes={}
    raw=io.BytesIO()
    with zipfile.ZipFile(raw,'w',zipfile.ZIP_DEFLATED) as z:
        for path in files:
            data=(args.input/path).read_bytes()
            file_hashes[path]=digest(data)
            z.writestr(zipfile.ZipInfo(path,(2026,1,1,0,0,0)),data,compress_type=zipfile.ZIP_DEFLATED)
    body=raw.getvalue()
    name=game['artifact']+'-v'+version+'.zip'
    dst=args.output/name
    args.output.mkdir(parents=True,exist_ok=True)
    if dst.exists() and digest(dst.read_bytes())!=digest(body):raise ValueError('Never replace a published artifact')
    if not dst.exists():dst.write_bytes(body)
    feed=args.feeds/args.channel/(args.edition+'.json')
    seq=1
    if feed.exists():
        envelope=json.loads(feed.read_bytes())
        data=base64.b64decode(envelope['payload'])
        serialization.load_der_public_key(PUBLIC.read_bytes()).verify(base64.b64decode(envelope['signature']),data,padding.PKCS1v15(),hashes.SHA256())
        previous=json.loads(data)
        seq=previous['serial']+1
        if tuple(map(int,version.split('.')))<tuple(map(int,previous['version'].split('.'))):raise ValueError('downgrade')
        if version==previous['version'] and digest(body)!=previous['sha256']:raise ValueError('version collision')
    now=int(time.time())
    release=dict(schema=1,edition=args.edition,channel=args.channel,serial=seq,issued=now,expires=now+args.days*86400,
        version=version,enabled=not args.withdraw,bytes=len(body),sha256=digest(body),files=file_hashes,sourceCodes=args.code,
        unity=args.unity,loaderSha=game['loaderSha'],minPatcher=args.minimum,abi='arm64-v8a',summary=args.summary)
    if args.module_id:
        import uuid
        release['moduleId']=str(uuid.UUID(args.module_id))
    if feed.exists() and version==previous['version'] and previous.get('moduleId')!=release.get('moduleId'):
        raise ValueError('module id changed')
    payload=json.dumps(release,separators=(',',':'),ensure_ascii=False,sort_keys=True).encode()
    sig=signing_key().sign(payload,padding.PKCS1v15(),hashes.SHA256())
    feed.parent.mkdir(parents=True,exist_ok=True)
    feed.write_text(json.dumps(dict(payload=base64.b64encode(payload).decode(),signature=base64.b64encode(sig).decode()),indent=2)+'\n',encoding='utf8')
    print(name,digest(body),'serial',seq,'bytes',len(body))

if __name__=='__main__':
    import sys
    if sys.argv[1:]==['init-key']:
        signing_key(True)
        print('Public trust key:',digest(PUBLIC.read_bytes()))
    else:
        p=argparse.ArgumentParser()
        for field in ['edition','version','summary','unity']:p.add_argument('--'+field,required=True)
        p.add_argument('--channel',choices=['stable','beta'],default='stable')
        p.add_argument('--code',type=int,action='append',required=True)
        p.add_argument('--input',type=Path,required=True)
        p.add_argument('--output',type=Path,required=True)
        p.add_argument('--module-id',help='Runtime assembly MVID in UUID format')
        p.add_argument('--feeds',type=Path,default=ROOT/'channels')
        p.add_argument('--minimum',type=int,default=24)
        p.add_argument('--days',type=int,default=DEFAULT_FEED_DAYS)
        p.add_argument('--withdraw',action='store_true')
        args=p.parse_args()
        if not 1<=args.days<=365:p.error('days must be 1..365')
        build(args)
