"""Synthetic negative and positive tests. No real Android packages are created."""
from io import BytesIO
from zipfile import ZipFile
from verify_apk import MACHINE,verify
import struct,warnings
count=0
def header(machine):return b'\x7fELF\x02\x01'+bytes(10)+struct.pack('<HH',3,machine)+bytes(44)
def check(abi,files,expected):
    global count
    buf=BytesIO()
    with ZipFile(buf,'w') as z, warnings.catch_warnings():
        warnings.simplefilter('ignore',UserWarning)
        for path,data in files:z.writestr(path,data)
    try:verify(buf,abi);status=True
    except ValueError:status=False
    if status!=expected:raise AssertionError((abi,expected,[s for s,_ in files]))
    count+=1
for target,machine in MACHINE.items():
    other=next(k for k in MACHINE if k!=target)
    files=[('AndroidManifest.xml',b'manifest'),('classes.dex',b'dex')]+[('lib/'+target+'/'+n,header(machine)) for n in ['libmozglue.so','libxul.so','libfable_fast.so']]
    check(target,files,True);check(other,files,False)
    for j in range(len(files)):check(target,files[:j]+files[j+1:],False)
    check(target,files+[files[-1]],False)
    check(target,files+[('lib/'+other+'/libtest.so',header(MACHINE[other]))],False)
    for payload in (bytes(64),header(machine)[:20],header(MACHINE[other])):
        check(target,files[:-1]+[(files[-1][0],payload)],False)
    check(target,[('AndroidManifest.xml',b'')]+files[1:],False)
    check(target,files+[('lib/'+target+'/nested/a.so',header(machine))],False)
print('PASS:',count,'synthetic APK structure/ABI cases, not real APKs')
