"""Read-only packaging checks. No APK extraction or execution."""
import hashlib,struct,sys,zipfile
from pathlib import Path

MACHINE={'arm64-v8a':183,'x86_64':62}
def verify(file,abi):
    if abi not in MACHINE:raise ValueError('Unsupported target ABI')
    with zipfile.ZipFile(file) as z:
        paths=z.namelist()
        if len(paths)!=len(set(paths)):raise ValueError('Duplicate ZIP entry')
        for name in ('AndroidManifest.xml','classes.dex'):
            if name not in paths or not z.getinfo(name).file_size:raise ValueError('Missing or empty '+name)
        libs=[n for n in paths if n.startswith('lib/') and n.endswith('.so')]
        if not libs or any(not n.startswith('lib/'+abi+'/') or n.count('/')!=2 for n in libs):
            raise ValueError('Expected just the '+abi+' ABI')
        names={s.rsplit('/',1)[1] for s in libs}
        for name in ('libxul.so','libmozglue.so','libfable_fast.so'):
            if name not in names:raise ValueError('Required library absent: '+name)
        for name in libs:
            with z.open(name) as f: h=f.read(64)
            if len(h)!=64 or h[:6]!=b'\x7fELF\x02\x01' or struct.unpack_from('<HH',h,16)!=(3,MACHINE[abi]):
                raise ValueError('Invalid 64-bit shared library or incorrect architecture: '+name)
        return sorted(names)

def digest(path):
    h=hashlib.sha256()
    with open(path,'rb') as f:
        for b in iter(lambda:f.read(1048576),b''):h.update(b)
    return h.hexdigest()
if __name__=='__main__':
    if len(sys.argv)!=3:sys.exit('verify_apk.py APK x86_64|arm64-v8a')
    path=Path(sys.argv[1]);abi=sys.argv[2]
    try: names=verify(path,abi)
    except (ValueError,zipfile.BadZipFile,OSError) as err:sys.exit('APK preflight failed: '+str(err))
    print('ABI:',abi,'bytes:',path.stat().st_size,'native files:',len(names))
    print('Native names:',*names)
    print(digest(path)+'  '+path.name)
