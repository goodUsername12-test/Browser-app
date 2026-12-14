"""Matched, local-only comparison on a NEW disposable Android Actions emulator.
No host or production APK setup changes; refuses to run on a real or pre-used device.
"""
import hashlib, json, math, os, re, secrets, statistics, subprocess, sys, threading, time
from http.server import ThreadingHTTPServer
from pathlib import Path
from queue import Queue, Empty
from fixture.serve import Handler, assets
from verify_apk import verify,digest

BASE='4c6a97388a21fc83a6c1fc1a85afeba377508e7d'
PKG='com.fable.browser.debug'
ACTIVITY=PKG+'/com.fable.browser.MainActivity'
OUT=Path('evidence')
URL='http://127.0.0.1:18080'
ENGINES=('GeckoView','Blink')
VERSIONS=('v83','candidate')
NUMERIC=('fontReadyMs','imagesDecodedMs','n','sampleMs','rafPerSec','p50Ms','p95Ms','p99Ms','over33ms')
METRICS=('coldActivityMs','fontReadyMs','imagesDecodedMs','rafPerSec','p95Ms','p99Ms','over33pct','appPssKiB')

def require(cond,text):
    if not cond:raise ValueError(text)

def validate(data):
    require(type(data)==dict,'expected object')
    require('error' not in data,'fixture rejected sample')
    require(set(data)==set(NUMERIC)|{'fixture','canvas','triangles','fcpMs'},'unexpected fixture fields')
    require((data['fixture'],data['canvas'],data['triangles'])==(2,'640x360',4096),'fixture version mismatch')
    for name in NUMERIC+('fcpMs',):
        v=data[name]
        if name=='fcpMs' and v is None:continue
        require(type(v) in (int,float) and math.isfinite(v) and 0<=v<=120000,'invalid '+name)
    require(type(data['n'])==int and 2<=data['n']<=8192,'insufficient samples')
    require(type(data['over33ms'])==int and data['over33ms']<=data['n'],'invalid long frame count')
    require(14000<=data['sampleMs']<=20000 and data['rafPerSec']>0,'invalid duration or rate')
    require(abs(data['rafPerSec']-1000*data['n']/data['sampleMs'])<0.05,'inconsistent rate')
    require(0<data['p50Ms']<=data['p95Ms']<=data['p99Ms'],'invalid distribution')
    return dict(data,over33pct=round(100*data['over33ms']/data['n'],3))

class Receiver(Handler):
    def log_message(self,*args):pass
    def do_POST(self):
        if (self.headers.get('Origin')!=URL or self.headers.get_content_type()!='application/json'
            or self.path!='/sample/'+self.server.trial or not self.server.trial):
            self.send_error(403);return
        try:
            length=int(self.headers['Content-Length']);require(0<length<2048,'invalid length')
            self.connection.settimeout(3)
            metrics=validate(json.loads(self.rfile.read(length)))
        except (ValueError,TypeError,OSError,OverflowError):metrics={'error':'invalid fixture result'}
        self.server.events.put((self.path,metrics));self.send_response(204);self.end_headers()

def preflight():
    versions={'v83':BASE,'candidate':os.environ['GITHUB_SHA']}
    require(re.fullmatch(r'[0-9a-f]{40}',versions['candidate']) and versions['candidate']!=BASE,'unidentified candidate')
    result={}
    for key,sha in versions.items():
        directory=Path('apks')/('fable-'+key+'-debug-x86_64')
        file=directory/'app-x86_64-debug.apk'
        require((directory/'commit.txt').read_text().strip()==sha,'unexpected revision for '+key)
        actual=digest(file)
        require((directory/'SHA256SUMS').read_text().split()==[actual,file.name],'checksum mismatch for '+key)
        result[key]={'commit':sha,'sha256':actual,'libNames':verify(file,'x86_64'),'apk':str(file)}
    require(result['v83']['libNames']==result['candidate']['libNames'],'native library sets differ')
    require(result['v83']['sha256']!=result['candidate']['sha256'],'identical APKs')
    return result

def engine_check(text,url,expected):
    hits=[s for s in text.splitlines() if url in s and 'PAGE_LOAD engine=' in s]
    require(any('engine='+expected+' ' in s for s in hits),'no engine load confirmation: '+expected)
    require(not any('engine='+other+' ' in s for s in hits for other in ENGINES if other!=expected),'conflicting engine reports')

def adb(*args,timeout=40):
    return subprocess.run(['adb','-s',SERIAL,*args],timeout=timeout,capture_output=True,check=True).stdout

def shell(*args):return adb('shell',*args).decode(errors='replace').strip()

def screen(path):
    data=adb('exec-out','screencap','-p');require(data.startswith(b'\x89PNG'),'missing screen capture')
    (OUT/(path+'.png')).write_bytes(data)

def start_time(output):
    require('Status: ok' in output,'launch failed');m=re.search(r'^TotalTime:\s*(\d+)',output,re.M)
    require(m is not None and int(m[1])>0,'missing launch time')
    return int(m[1])

def trial(server,name,engine):
    shell('am','force-stop',PKG)
    launch=shell('am','start','-W','-n',ACTIVITY,'-a','android.intent.action.MAIN','-c','android.intent.category.LAUNCHER')
    ms=start_time(launch);time.sleep(3)
    before=shell('pidof','-s',PKG);require(before.isdigit(),'startup process missing')
    server.trial=secrets.token_hex(12);url=URL+'/?trial='+server.trial
    load=shell('am','start','-W','-n',ACTIVITY,'-a','android.intent.action.VIEW','-d',url,
               '--ez','fable_reuse_tab','true','--ez','fable_hybrid',str(engine=='Blink').lower())
    require('Status: ok' in load,'navigation intent failed')
    end=time.monotonic()+50
    while True:
        try:path,data=server.events.get(timeout=max(0,end-time.monotonic()))
        except Empty:raise ValueError('no complete sample within 50 seconds')
        if path=='/sample/'+server.trial:break
    server.trial=''
    require('error' not in data,'WebGL, visibility, asset or timing check failed')
    require(shell('pidof','-s',PKG)==before,'process died or restarted')
    logs=adb('logcat','-d','-v','brief','FABLE-PERF:I','*:S').decode(errors='replace')
    engine_check(logs,url,engine)
    focus=shell('dumpsys','window','windows');require(any(PKG in line and ('mCurrentFocus' in line or 'mFocusedApp' in line) for line in focus.splitlines()),'browser not foreground')
    m=re.search(r'TOTAL PSS:\s*([0-9]+)',shell('dumpsys','meminfo',before))
    screen(name)
    return dict(data,coldActivityMs=ms,appPssKiB=int(m[1]) if m else None)

def summarize(rows):
    lines=['# Fable Android matched preview','', 'Unreviewed debug APK samples, not a release verdict. CSS/web timing is measured from navigation. rAF counts callbacks, not GPU presents. Cold activity launch means Android am start -W TotalTime after a force-stop. PSS is only the app process. Check images and failures before interpreting the table.','', '| Engine | Metric | v83 median | Candidate median | Change |','|---|---|---:|---:|---:|']
    for engine in ENGINES:
        for key in METRICS:
            values=[]
            for build in VERSIONS:
                valid=[r[key] for r in rows if r['engine']==engine and r['version']==build and not r['warmup'] and r.get(key) is not None and 'error' not in r]
                values.append(round(statistics.median(valid),3) if len(valid)==6 else None)
            a,b=values
            delta=f'{100*(b-a)/a:+.1f}%' if a and b is not None else 'n/a'
            lines.append(f'| {engine} | {key} | {a if a is not None else "incomplete"} | {b if b is not None else "incomplete"} | {delta} |')
    lines+=['',f'Failed runs: {sum("error" in r for r in rows)}. Six timed trials per mode/build required. Lower is better except rafPerSec. Changes are descriptive; not statistically validated.']
    return '\n'.join(lines)+'\n'

def run(form,artifacts):
    global SERIAL
    require(os.environ.get('GITHUB_ACTIONS')=='true','disposable Actions emulator only')
    units=subprocess.check_output(['adb','devices'],text=True).strip().splitlines()[1:]
    require(len(units)==1 and re.fullmatch(r'emulator-\d+\s+device',units[0]),'one disposable emulator required')
    SERIAL=units[0].split()[0]
    require(shell('getprop','ro.kernel.qemu')=='1' and shell('getprop','ro.product.cpu.abi')=='x86_64','expected x86_64 emulator')
    require(not shell('pm','path',PKG),'test package must not be installed at start')
    OUT.mkdir(exist_ok=True)
    details={'form':form,'display':shell('wm','size'),'density':shell('wm','density'),'api':shell('getprop','ro.build.version.sdk'),'abi':shell('getprop','ro.product.cpu.abi'),'artifacts':artifacts,'assetsSha256':hashlib.sha256(b''.join(v[1] for v in assets.values())).hexdigest()}
    (OUT/'environment.json').write_text(json.dumps(details,indent=2))
    rows=[]
    server=ThreadingHTTPServer(('127.0.0.1',18080),Receiver);server.events=Queue();server.trial=''
    threading.Thread(target=server.serve_forever,daemon=True).start()
    try:
        adb('reverse','tcp:18080','tcp:18080')
        plan=['v83','candidate','candidate','v83'] if form=='phone' else ['candidate','v83','v83','candidate']
        for block,version in enumerate(plan):
            apk=artifacts[version]['apk'];require(b'Success' in adb('install',apk,timeout=120),'install failed')
            try:
                for engine in (ENGINES if block<2 else ENGINES[::-1]):
                    for index in range(4):
                        name=f'{block}-{version}-{engine}-{index}'
                        row={'version':version,'engine':engine,'warmup':index==0,'block':block,'index':index}
                        try:row.update(trial(server,name,engine))
                        except (ValueError,subprocess.SubprocessError,OSError) as e:
                            row['error']=str(e)[:160];server.trial=''
                            try:screen(name+'-failure')
                            except (ValueError,subprocess.SubprocessError,OSError):pass
                        rows.append(row); print(name,row.get('error','measured'),flush=True)
                        with (OUT/'trials.jsonl').open('a') as f:f.write(json.dumps(row)+'\n')
                        if 'error' in row:break
            finally:
                require(b'Success' in adb('uninstall',PKG),'could not remove test install')
    finally:
        server.shutdown();server.server_close()
        text=summarize(rows);(OUT/'summary.md').write_text(text)
        if os.environ.get('GITHUB_STEP_SUMMARY'):
            with open(os.environ['GITHUB_STEP_SUMMARY'],'a') as f:f.write(text)
        adb('reverse','--remove','tcp:18080')
    require(len(rows)==32 and all('error' not in r for r in rows),'incomplete test; inspect evidence')

if __name__=='__main__':
    command=sys.argv[1];require(command in ('preflight','phone','tablet'),'invalid test target')
    builds=preflight()
    if command!='preflight':run(command,builds)
    else:print('Verified matched APK checksums, commits and x86_64 ELF contents.')
