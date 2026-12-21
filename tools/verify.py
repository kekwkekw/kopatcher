"""Verify a signed release and its archive without publisher credentials."""
from pathlib import Path
import base64, hashlib, io, json, sys, time, zipfile
from cryptography.hazmat.primitives import serialization, hashes
from cryptography.hazmat.primitives.asymmetric import padding

ASSETS=Path(__file__).resolve().parents[1]/'app/src/main/assets'
def check(ok):
    if not ok:raise ValueError("Release mismatch")
def read_signed(feed):
    doc=json.loads(feed.read_bytes())
    raw=base64.b64decode(doc['payload'],validate=True)
    key=serialization.load_der_public_key((ASSETS/'release.der').read_bytes())
    key.verify(base64.b64decode(doc['signature'],validate=True),raw,padding.PKCS1v15(),hashes.SHA256())
    info=json.loads(raw)
    check(info['schema']==1 and info['issued']<=time.time()+3600 and info['expires']>time.time() and info['serial']>0)
    return doc,info

def verify_archive(feed,zip_path,info):
    game=next(g for g in json.loads((ASSETS/'catalog.json').read_bytes())['games'] if g['id']==feed.stem)
    check(info['edition']==game['id'] and info['channel']==feed.parent.name)
    check(info['abi']=='arm64-v8a' and info['loaderSha']==game['loaderSha'])
    check(zip_path.name==game['artifact']+'-v'+info['version']+'.zip')
    check(zip_path.stat().st_size==info['bytes'])
    raw=zip_path.read_bytes()
    check(len(raw)==info['bytes'] and hashlib.sha256(raw).hexdigest()==info['sha256'])
    dll=None
    with zipfile.ZipFile(io.BytesIO(raw)) as z:
        check(sorted(z.namelist())==sorted(info['files'])==sorted(game['allowedFiles']))
        for name,sha in info['files'].items():
            data=z.read(name)
            check(hashlib.sha256(data).hexdigest()==sha)
            if name==game['dllPath']:dll=data
    print(info['edition'],info['version'],info['serial'],info['enabled'],info['sha256'])
    return dll

def verify(feed,zip_path):
    _,info=read_signed(feed)
    verify_archive(feed,zip_path,info)
if __name__=='__main__':verify(*map(Path,sys.argv[1:]))
