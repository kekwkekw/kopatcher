"""Record a verified release and its provenance without updating live channels."""
import argparse,json,hashlib,re
from pathlib import Path
if __package__:
    from .verify import read_signed, verify_archive, source_kind
else:
    from verify import read_signed, verify_archive, source_kind

def digest(p):return hashlib.sha256(p.read_bytes()).hexdigest()
def record(feed,artifact,source,base,folder,stage):
    if source.resolve() == artifact.resolve():
        raise ValueError('source must not be the same file as artifact')
    if source.suffix.lower() == '.apk':
        raise ValueError('APK binary cannot be recorded as source archive')
    if not re.fullmatch('[a-f0-9]{40}',base):raise ValueError('Use a full source commit')
    env,d=read_signed(feed)
    source_sha = digest(source)
    if source_sha == d['sha256']:
        raise ValueError('sourceSha256 matches artifact sha256')
    if d.get('type')=='patcher':
        if d['package']!='kr.kopatcher.app' or d['channel']!='stable' or feed.name!='stable.json' or artifact.name!='KoPatcher-v'+d['version']+'.apk':
            raise ValueError('Unexpected patcher identity')
        scope='patcher'
        if digest(artifact)!=d['sha256'] or artifact.stat().st_size!=d['bytes']:raise ValueError('Artifact mismatch')
    else:
        if d['channel'] not in ('stable','beta'):raise ValueError('Unknown channel')
        dll=verify_archive(feed,artifact,d)
        scope=d['edition']
        if d.get('moduleId'):
            import uuid
            mvid=uuid.UUID(d['moduleId']).bytes_le
            if dll is None or mvid not in dll:raise ValueError('Module ID absent in assembly')
    path=folder/stage/scope/d['channel']/(str(d['serial'])+'.json')
    data=(json.dumps(dict(stage=stage,sourceBase=base,sourceFile=source.name,sourceSha256=source_sha,
             sourceKind=source_kind(source.name, source_sha, d), artifact=artifact.name,metadata=d,signed=env),ensure_ascii=False,indent=2)+'\n').encode()
    path.parent.mkdir(parents=True,exist_ok=True)
    if path.exists():
        # A Windows checkout may normalize the JSON record's line endings.
        if path.read_bytes().replace(b'\r\n',b'\n')!=data:raise ValueError('Existing record differs')
    else:
        with path.open('xb') as fp:fp.write(data)
    print(path)
if __name__=='__main__':
    p=argparse.ArgumentParser()
    for name in ('feed','artifact','source','folder'):p.add_argument(name,type=Path)
    p.add_argument('--base',required=True)
    p.add_argument('--stage',choices=['candidate','released','withdrawn'],default='candidate')
    record(**vars(p.parse_args()))
