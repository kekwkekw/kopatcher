"""Record a verified release and its provenance without updating live channels."""
import argparse,base64,json,hashlib,re,time,zipfile
from pathlib import Path
from cryptography.hazmat.primitives import serialization,hashes
from cryptography.hazmat.primitives.asymmetric import padding
from verify import ASSETS,verify

def digest(p):return hashlib.sha256(p.read_bytes()).hexdigest()
def record(feed,artifact,source,base,folder,stage):
    if not re.fullmatch('[a-f0-9]{40}',base):raise ValueError('Use a full source commit')
    env=json.loads(feed.read_bytes())
    raw=base64.b64decode(env['payload'],validate=True)
    serialization.load_der_public_key((ASSETS/'release.der').read_bytes()).verify(
        base64.b64decode(env['signature'],validate=True),raw,padding.PKCS1v15(),hashes.SHA256())
    d=json.loads(raw)
    if not (d['serial']>0 and d['expires']>time.time() and d['issued']<=time.time()+3600 and d['schema']==1):
        raise ValueError('Invalid metadata')
    if d.get('type')=='patcher':
        if d['package']!='kr.kopatcher.app' or d['channel']!='stable' or feed.name!='stable.json' or artifact.name!='KoPatcher-v'+d['version']+'.apk':
            raise ValueError('Unexpected patcher identity')
        scope='patcher'
    else:
        if d['channel'] not in ('stable','beta'):raise ValueError('Unknown channel')
        verify(feed,artifact)
        scope=d['edition']
        if d.get('moduleId'):
            import uuid
            mvid=uuid.UUID(d['moduleId']).bytes_le
            with zipfile.ZipFile(artifact) as z:
                game=next(x for x in json.loads((ASSETS/'catalog.json').read_bytes())['games'] if x['id']==scope)
                if mvid not in z.read(game['dllPath']):raise ValueError('Module ID absent in assembly')
    if digest(artifact)!=d['sha256'] or artifact.stat().st_size!=d['bytes']:raise ValueError('Artifact mismatch')
    path=folder/stage/scope/d['channel']/(str(d['serial'])+'.json')
    data=(json.dumps(dict(stage=stage,sourceBase=base,sourceFile=source.name,sourceSha256=digest(source),
             artifact=artifact.name,metadata=d,signed=env),ensure_ascii=False,indent=2)+'\n').encode()
    path.parent.mkdir(parents=True,exist_ok=True)
    if path.exists():
        if path.read_bytes()!=data:raise ValueError('Existing record differs')
    else:
        with path.open('xb') as fp:fp.write(data)
    print(path)
if __name__=='__main__':
    p=argparse.ArgumentParser()
    for name in ('feed','artifact','source','folder'):p.add_argument(name,type=Path)
    p.add_argument('--base',required=True)
    p.add_argument('--stage',choices=['candidate','released','withdrawn'],default='candidate')
    record(**vars(p.parse_args()))
