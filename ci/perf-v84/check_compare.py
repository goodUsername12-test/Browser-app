"""Host-only checks, including negative cases and a dry run of both emulators with mock data."""
import compare as c
from pathlib import Path
import tempfile,json,os,zipfile,struct,math,io
from unittest.mock import patch
from contextlib import redirect_stdout

N=0
def check(b):
    global N
    if not b:raise AssertionError('check #'+str(N+1))
    N+=1
def reject(fn,*args):
    try:fn(*args)
    except ValueError:check(True);return
    raise AssertionError('invalid case accepted')

sample={'n':450,'sampleMs':15000,'rafPerSec':30,'over33ms':50,'p50Ms':32,'p95Ms':40,'p99Ms':45,'fontReadyMs':70,'imagesDecodedMs':100,'fcpMs':None,'canvas':'640x360','fixture':2,'triangles':4096}
check(c.validate(sample)['over33pct']==11.111)
for k,v in [('n',0),('n',True),('rafPerSec',math.nan),('sampleMs',500),('extra','no'),('p99Ms',25),('fcpMs',-1),('over33ms',455),('p50Ms',0),('triangles',100),('fixture',1),('canvas','32x32'),('rafPerSec',31),('error','no-geometry')]:reject(c.validate,dict(sample,**{k:v}))
for x in [None,{},[],{'error':'invalid'}]:reject(c.validate,x)
url=c.URL+'/?trial=abcdef';log='FABLE-PERF: PAGE_LOAD engine=Blink ms=780 url='+url
c.engine_check(log,url,'Blink');check(True)
reject(c.engine_check,log,url,'GeckoView');reject(c.engine_check,log,url+'1','Blink');reject(c.engine_check,log+'\n'+log.replace('Blink','GeckoView'),url,'Blink')
check(c.start_time('Status: ok\nTotalTime: 515\nWaitTime: 540')==515)
reject(c.start_time,'Status: error\nTotalTime: 10');reject(c.start_time,'Status: ok\nTotalTime: 0')
work=Path.cwd()
with tempfile.TemporaryDirectory() as t, patch.dict(os.environ,{'GITHUB_SHA':'c'*40,'GITHUB_ACTIONS':'true','GITHUB_STEP_SUMMARY':''}):
    os.chdir(t)
    try:
        for version,sha in [('v83',c.BASE),('candidate','c'*40)]:
            p=Path('apks')/('fable-'+version+'-debug-x86_64');p.mkdir(parents=True); apk=p/'app-x86_64-debug.apk'
            with zipfile.ZipFile(apk,'w') as z:
                z.writestr('AndroidManifest.xml',version);z.writestr('classes.dex',version)
                for name in ('libxul.so','libmozglue.so','libfable_fast.so'):
                    z.writestr('lib/x86_64/'+name,b'\x7fELF\x02\x01'+bytes(10)+struct.pack('<HH',3,62)+bytes(44))
            (p/'SHA256SUMS').write_text(c.digest(apk)+'  '+apk.name+'\n');(p/'commit.txt').write_text(sha)
        artifacts=c.preflight();check(len(artifacts)==2)
        (p/'commit.txt').write_text(c.BASE);reject(c.preflight);(p/'commit.txt').write_text('c'*40)
        (p/'SHA256SUMS').write_text('0'*64+'  '+apk.name);reject(c.preflight)
        def shell(*args):return {'ro.kernel.qemu':'1','ro.product.cpu.abi':'x86_64','ro.build.version.sdk':'34'}.get(args[-1],'')
        def trial(server,name,engine):return dict(c.validate(sample),coldActivityMs=121,appPssKiB=200000)
        for form in ['phone','tablet']:
            with patch.object(c,'OUT',Path(form)),patch.object(c,'shell',side_effect=shell),patch.object(c,'adb',return_value=b'Success') as fake,patch.object(c,'trial',side_effect=trial),patch.object(c.subprocess,'check_output',return_value='List of devices attached\nemulator-5554\tdevice\n'),patch.object(c,'ThreadingHTTPServer'),redirect_stdout(io.StringIO()):
                c.run(form,artifacts)
                rows=[json.loads(s) for s in (Path(form)/'trials.jsonl').read_text().splitlines()]
                check(len(rows)==32);check(rows[0]['version']==('v83' if form=='phone' else 'candidate'))
                for v in c.VERSIONS:
                    for e in c.ENGINES:check(sum(r['engine']==e and r['version']==v and not r['warmup'] for r in rows)==6)
                check('incomplete' not in c.summarize(rows));check('incomplete' in c.summarize(rows[:-1]))
                check(sum(a.args[0]=='uninstall' for a in fake.call_args_list)==4)
        with patch.object(c.subprocess,'check_output',return_value='List of devices attached\nphysical-test\tdevice\n'),patch.object(c,'adb') as fake:
            reject(c.run,'phone',artifacts);check(not fake.called)
        with patch.object(c.subprocess,'check_output',return_value='List of devices attached\nemulator-5554\tdevice\n'),patch.object(c,'shell',side_effect=['1','x86_64','package:already-installed']),patch.object(c,'adb') as fake:
            reject(c.run,'phone',artifacts);check(not fake.called)
    finally:os.chdir(work)
print('PASS:',N,'comparison checks; synthetic metrics and mocked device runs only')
