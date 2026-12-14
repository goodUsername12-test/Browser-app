// Local workload. Only explicit CI runs report a small fixed-schema sample to this same loopback origin.
const runId = new URLSearchParams(location.search).get('trial');
function finish(data) {
  if (location.origin !== 'http://127.0.0.1:18080' || !/^[a-f0-9]{24}$/.test(runId || '')) return;
  fetch('/sample/' + runId, {method:'POST', credentials:'omit', cache:'no-store',
    headers:{'Content-Type':'application/json'}, body:JSON.stringify(data)}).catch(()=>{});
}
const $ = id => document.getElementById(id);
const status = $('state');
const report = $('out');
let invalid = document.hidden;
document.addEventListener('visibilitychange', () => {invalid ||= document.hidden;});
window.addEventListener('orientationchange', () => {invalid = true;});
const round = n => Math.round(n * 100) / 100;
const now = () => round(performance.now());
const results = {fixture:2, canvas:'640x360', triangles:4096};
function show() { report.textContent = JSON.stringify(results,null,2); }
const vs = `attribute vec3 p;uniform float angle;varying vec3 col;
void main(){float s=sin(angle);float c=cos(angle);vec3 q=vec3(p.x*c-p.z*s,p.y,p.z*c+p.x*s);
float w=2.5+q.z;gl_Position=vec4(q.x*1.22,q.y*2.17,q.z*.5,w);col=vec3(.35+.32*p.y,.55+.38*p.x,.7+.21*q.z);}`;
const fs = `precision mediump float;varying vec3 col;void main(){gl_FragColor=vec4(col,1.);}`;
function renderer(){
  const canvas=$('scene');
  const gl=canvas.getContext('webgl',{antialias:false,alpha:false,depth:true});
  if(!gl) throw Error('WebGL unavailable');
  canvas.addEventListener('webglcontextlost',()=>{invalid=true;});
  const program=gl.createProgram();
  for(const [type,source] of [[gl.VERTEX_SHADER,vs],[gl.FRAGMENT_SHADER,fs]]){
    const sh=gl.createShader(type); gl.shaderSource(sh,source); gl.compileShader(sh);
    if(!gl.getShaderParameter(sh,gl.COMPILE_STATUS))throw Error('Shader compilation failed');
    gl.attachShader(program,sh);
  }
  gl.linkProgram(program);if(!gl.getProgramParameter(program,gl.LINK_STATUS))throw Error('Shader link failed');
  gl.useProgram(program);
  let seed=83;
  const rand=()=>((seed=(Math.imul(seed,1664525)+1013904223)>>>0)/4294967296)*2-1;
  const data=new Float32Array(results.triangles*9);
  for(let i=0;i<data.length;i+=9){
    const x=rand(),y=rand(),z=rand();
    data.set([x,y,z, x+.061,y+.034,z-.02, x-.03,y+.077,z+.02],i);
  }
  gl.bindBuffer(gl.ARRAY_BUFFER,gl.createBuffer());gl.bufferData(gl.ARRAY_BUFFER,data,gl.STATIC_DRAW);
  const pos=gl.getAttribLocation(program,'p'); gl.enableVertexAttribArray(pos);
  gl.vertexAttribPointer(pos,3,gl.FLOAT,false,0,0);
  const angle=gl.getUniformLocation(program,'angle');gl.enable(gl.DEPTH_TEST);
  return {gl,draw:time=>{
    gl.clear(gl.COLOR_BUFFER_BIT|gl.DEPTH_BUFFER_BIT);
    gl.uniform1f(angle,time*.0005);gl.drawArrays(gl.TRIANGLES,0,results.triangles*3);
  }};
}
async function main(){
  const font=document.fonts.load('30px Probe','0123456789').then(f=>{
    if(f.length!==1)throw Error('Test font missing'); results.fontReadyMs=now();
  });
  const pending=[];
  for(let i=0;i<12;i++){
    const im=new Image(768,432);im.alt='Fixture image '+i;im.src=`tile-${i}.png`;
    $('gallery').append(im);pending.push(im.decode());
  }
  const imgs=Promise.all(pending).then(()=>{results.imagesDecodedMs=now();});
  await Promise.all([font,imgs]);
  results.fcpMs=performance.getEntriesByName('first-contentful-paint')[0]?.startTime ?? null;
  show(); const {gl,draw}=renderer();
  // Check a central pixel region outside the timed section. A black or lost WebGL
  // drawing buffer cannot count as a fast run. The screenshot still needs review.
  function checkPixels(){
    const buf=new Uint8Array(48*48*4);
    gl.readPixels(296,156,48,48,gl.RGBA,gl.UNSIGNED_BYTE,buf);
    if (gl.getError() !== gl.NO_ERROR || gl.isContextLost()) return false;
    let lit=0;for(let i=0;i<buf.length;i+=4)if(buf[i]+buf[i+1]+buf[i+2]>60)lit++;
    return lit>16;
  }
  status.textContent='3 s warm-up + 15 s sample. Confirm colored geometry is visible.';
  const intervals=new Float64Array(8192);
  let start=-1,last=-1,idx=0,long=0;
  function step(t){
    if(start<0)start=t;
    if(invalid||idx>=intervals.length){status.textContent='Invalid run: hidden, rotated, context lost or full buffer. Reload.';finish({error:'invalid'});return;}
    draw(t-start);
    if(t-start>=3000){
      if(last>=0){const dt=t-last;intervals[idx++]=dt;if(dt>33.4)long++;}
      last=t;
    }
    if(t-start<18000){requestAnimationFrame(step);return;}
    if(idx<2){status.textContent='Invalid run: no animation samples';finish({error:'too-few'});return;}
    if(!checkPixels()){status.textContent='Invalid: no colored geometry';finish({error:'no-geometry'});return;}
    const samples=intervals.slice(0,idx).sort();
    const pct=p=>round(samples[Math.ceil(p*idx)-1]);
    const ms=samples.reduce((a,b)=>a+b,0);
    Object.assign(results,{n:idx,sampleMs:round(ms),rafPerSec:round(1000*idx/ms),p50Ms:pct(.5),p95Ms:pct(.95),p99Ms:pct(.99),over33ms:long});
    status.textContent='Done. Discard if canvas was blank. rAF is callback cadence, not presented GPU FPS.';show();finish(results);
  }
  requestAnimationFrame(step);
}
main().catch(e=>{status.textContent='Invalid run: '+e.message;show();});
