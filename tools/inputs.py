"""Restore pinned Android build inputs. The complete historical archive stays local."""
from pathlib import Path
import hashlib,sys,zipfile,json
root=Path(__file__).resolve().parents[1]
lock=root/'tools/inputs.lock.json'
def sha(b):return hashlib.sha256(b).hexdigest()
def restore(archive):
    with zipfile.ZipFile(archive) as z:
        files=json.loads(lock.read_bytes())
        prefix='gen2/kopatcher/' if 'gen2/kopatcher/app/build.gradle.kts' in z.namelist() else ''
        for name,expected in files.items():
            dest=root/name
            raw=z.read(prefix+name)
            if sha(raw)!=expected:raise ValueError(name)
            if dest.exists():
                if sha(dest.read_bytes())!=expected:raise ValueError('Local file differs: '+name)
                continue
            dest.parent.mkdir(parents=True,exist_ok=True)
            with dest.open('xb') as fp:fp.write(raw)
    print(len(files),'inputs verified')
if __name__=='__main__':restore(Path(sys.argv[1]))
