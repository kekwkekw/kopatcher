"""Prepare a signed APK notice offline. Does not upload the APK or notice."""
import argparse,base64,json,time,re
from pathlib import Path
from publish import signing_key,digest,hashes,padding,ROOT,DEFAULT_FEED_DAYS

def sign(a):
    version=a.version
    if not re.fullmatch(r'[0-9]{1,6}(\.[0-9]{1,6}){2}',version) or a.apk.name!=f'KoPatcher-v{version}.apk':
        raise ValueError("check filename and version")
    feed=a.feeds/'patcher/stable.json'
    key=signing_key()
    now=int(time.time())
    d=dict(type="patcher",package="kr.kopatcher.app",schema=1,channel="stable",serial=1,issued=now,expires=now+a.days*86400,
           version=version,code=a.code,enabled=not a.withdraw,summary=a.summary,bytes=a.apk.stat().st_size,sha256=digest(a.apk.read_bytes()))
    if feed.exists():
        e=json.loads(feed.read_bytes())
        data=base64.b64decode(e['payload'])
        key.public_key().verify(base64.b64decode(e['signature']),data,padding.PKCS1v15(),hashes.SHA256())
        old=json.loads(data)
        if old['type']!='patcher' or old['package']!=d['package'] or old['code']>d['code']:
            raise ValueError("invalid prior release or downgrade")
        if old['code']==d['code']:
            if old['version']!=version or old['sha256']!=d['sha256']:raise ValueError("same code, different APK")
        elif tuple(map(int,version.split('.')))<=tuple(map(int,old['version'].split('.'))):
            raise ValueError("version did not increase")
        d['serial']=old['serial']+1
    raw=json.dumps(d,separators=(',',':'),sort_keys=True,ensure_ascii=False).encode()
    signature=key.sign(raw,padding.PKCS1v15(),hashes.SHA256())
    feed.parent.mkdir(exist_ok=True,parents=True)
    feed.write_bytes((json.dumps(dict(payload=base64.b64encode(raw).decode(),signature=base64.b64encode(signature).decode()),indent=2)+'\n').encode())
    print(feed,d['serial'],d['sha256'])

if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('apk',type=Path)
    p.add_argument('--version',required=True)
    p.add_argument('--code',type=int,required=True)
    p.add_argument('--summary',required=True)
    p.add_argument('--days',type=int,default=DEFAULT_FEED_DAYS)
    p.add_argument('--feeds',type=Path,default=ROOT/'channels')
    p.add_argument('--withdraw',action='store_true')
    a=p.parse_args()
    if not 1<=a.days<=365 or a.code<1:p.error('invalid lifetime or versionCode')
    sign(a)
