'use strict';
(function(L){
  const VS=`attribute vec3 pos;
attribute vec2 uv;
attribute float brightness;
uniform vec3 eye;
uniform vec2 angles;
uniform float aspect;
varying vec2 tile;
varying float light;
varying float fog;
void main(){
  vec3 v=pos-eye;
  float forward=dot(v.xz,vec2(sin(angles.x),-cos(angles.x)));
  float right=dot(v.xz,vec2(cos(angles.x),sin(angles.x)));
  float depth=forward*cos(angles.y)+v.y*sin(angles.y);
  float up=v.y*cos(angles.y)-forward*sin(angles.y);
  gl_Position=vec4(1.35*right/aspect,1.35*up,1.002*depth-0.101,depth);
  tile=uv;light=brightness;fog=smoothstep(13.,27.,length(v));
}`;
  const FS=`precision mediump float;
uniform sampler2D atlas;
uniform vec3 sky;
uniform float sun;
varying vec2 tile;
varying float light;
varying float fog;
void main(){
  vec4 color=texture2D(atlas,tile);
  if(color.a<0.32) discard;
  gl_FragColor=vec4(mix(color.rgb*light*sun,sky,fog),1.);
}`;
  const side=12;
  const dirs=[[1,0,0],[-1,0,0],[0,1,0],[0,-1,0],[0,0,1],[0,0,-1]];
  const corners=[[0,0],[1,0],[1,1],[0,0],[1,1],[0,1]];
  function face(out,x,y,z,dir,tile,size,lit) {
    const axis=dir>>1, edge=(dir%2===0?size:0);
    const u0=(tile%32*16+4.1)/512,v0=(Math.floor(tile/32)*16+4.1)/512;
    for(const [a,b] of corners){
      const u=a*size,v=b*size;
      if(axis===0)out.push(x+edge,y+v,z+u);
      if(axis===1)out.push(x+u,y+edge,z+v);
      if(axis===2)out.push(x+u,y+v,z+edge);
      out.push(u0+a*7.8/512,v0+(1-b)*7.8/512,lit);
    }
  }
  function box(out,x,y,z,sz,tiles,lit=1){
    for(let d=0;d<6;d++) face(out,x,y,z,d,tiles[d===2?1:d===3?2:0],sz,lit*[.86,.86,1,.55,.72,.72][d]);
  }
  function mesh(r,faces,a,b,c){
    const out=[],s=side+2,layer=s*s, blocks=new Uint16Array(s*s*s);
    const ox=a*side,oy=b*side,oz=c*side;
    let idx=0;
    for(let x=-1;x<=side;x++)for(let y=-1;y<=side;y++)for(let z=-1;z<=side;z++) blocks[idx++]=r.get(ox+x,oy+y,oz+z);
    const offsets=[layer,-layer,s,-s,1,-1];
    for(let x=0;x<side;x++)for(let y=0;y<side;y++)for(let z=0;z<side;z++){
      const i=(x+1)*layer+(y+1)*s+z+1, id=blocks[i];if(!id)continue;
      const tiles=faces[id] || faces[28];
      for(let d=0;d<6;d++){
        const n=blocks[i+offsets[d]];
        if(n && !(n===106 && id!==106)) continue;
        face(out,ox+x,oy+y,oz+z,d,tiles[d===2?1:d===3?2:0],1,[.84,.84,1,.58,.73,.73][d]);
      }
    }
    return new Float32Array(out);
  }
  function renderer(canvas, atlas, faces, r) {
    const gl=canvas.getContext('webgl',{alpha:false,antialias:false,powerPreference:'high-performance'});
    if(!gl)throw Error('WebGL is unavailable in this WebView');
    const prog=gl.createProgram();
    for (const [stage,src] of [[gl.VERTEX_SHADER,VS],[gl.FRAGMENT_SHADER,FS]]) {
      const shader=gl.createShader(stage);gl.shaderSource(shader,src);gl.compileShader(shader);
      if (!gl.getShaderParameter(shader,gl.COMPILE_STATUS)) {const msg=gl.getShaderInfoLog(shader);gl.deleteShader(shader);gl.deleteProgram(prog);throw Error(msg);}
      gl.attachShader(prog,shader);gl.deleteShader(shader);
    }
    gl.linkProgram(prog);if(!gl.getProgramParameter(prog,gl.LINK_STATUS)){const msg=gl.getProgramInfoLog(prog);gl.deleteProgram(prog);throw Error(msg);}
    gl.useProgram(prog);gl.enable(gl.DEPTH_TEST);
    const uniform=Object.fromEntries(['eye','angles','aspect','sky','sun','atlas'].map(k=>[k,gl.getUniformLocation(prog,k)]));
    const attrib=['pos','uv','brightness'].map(k=>gl.getAttribLocation(prog,k));
    for(const loc of attrib)gl.enableVertexAttribArray(loc);
    const tex=gl.createTexture();gl.bindTexture(gl.TEXTURE_2D,tex);
    gl.texImage2D(gl.TEXTURE_2D,0,gl.RGBA,gl.RGBA,gl.UNSIGNED_BYTE,atlas);
    for(const prop of [gl.TEXTURE_MAG_FILTER,gl.TEXTURE_MIN_FILTER])gl.texParameteri(gl.TEXTURE_2D,prop,gl.NEAREST);
    gl.uniform1i(uniform.atlas,0);
    const cache=new Map(),dynamic=gl.createBuffer();
    function discard(key){const e=cache.get(key);if(e?.buffer)gl.deleteBuffer(e.buffer);cache.delete(key);}
    function region(x,y,z){return [x,y,z].map(n=>Math.floor(n/side));}
    const track=(x,y,z)=>{
      discard(region(x,y,z).join());
      for(const [dx,dy,dz] of dirs)discard(region(x+dx,y+dy,z+dz).join());
    };
    r.world.onEdit=track;
    let zone='',todo=[];
    function ensure(p){
      const center=region(p.x,p.y+1.55,p.z);
      if(center.join()!==zone){
        zone=center.join();const wanted=new Set();todo=[];
        for(let a=-2;a<=2;a++)for(let b=-2;b<=2;b++)for(let c=-2;c<=2;c++){
          const key=[center[0]+a,center[1]+b,center[2]+c];wanted.add(key.join());todo.push({key,cost:a*a+b*b+c*c});
        }
        todo.sort((a,b)=>a.cost-b.cost);for(const k of cache.keys())if(!wanted.has(k))discard(k);
      }
      const start=performance.now();
      for(const {key} of todo){
        const k=key.join();if(cache.has(k))continue;
        const data=mesh(r,faces,...key);let buffer=null;
        if(data.length){buffer=gl.createBuffer();gl.bindBuffer(gl.ARRAY_BUFFER,buffer);gl.bufferData(gl.ARRAY_BUFFER,data,gl.STATIC_DRAW);}
        cache.set(k,{buffer,count:data.length/6});
        if(performance.now()-start>5)break;
      }
    }
    function drawBuffer(buffer,count){
      if(!count)return;gl.bindBuffer(gl.ARRAY_BUFFER,buffer);
      gl.vertexAttribPointer(attrib[0],3,gl.FLOAT,false,24,0);gl.vertexAttribPointer(attrib[1],2,gl.FLOAT,false,24,12);gl.vertexAttribPointer(attrib[2],1,gl.FLOAT,false,24,20);
      gl.drawArrays(gl.TRIANGLES,0,count);
    }
    function render(){
      const p=r.player;
      const scale=Math.min(devicePixelRatio||1,1.6,1350/Math.max(innerWidth,innerHeight));
      const w=Math.max(1,Math.round(innerWidth*scale)),h=Math.max(1,Math.round(innerHeight*scale));
      if(canvas.width!==w||canvas.height!==h){canvas.width=w;canvas.height=h;}
      gl.viewport(0,0,w,h);ensure(p);
      const sun=L.clamp(.63+.51*Math.sin(r.world.worldTime*Math.PI/12000),.34,1);
      const sky=[.41*sun,.72*sun,.99*sun];
      gl.clearColor(...sky,1);gl.clear(gl.COLOR_BUFFER_BIT|gl.DEPTH_BUFFER_BIT);
      gl.uniform3f(uniform.eye,p.x,p.y+1.55,p.z);gl.uniform2f(uniform.angles,p.yRotation,p.xRotation);
      gl.uniform1f(uniform.aspect,w/h);gl.uniform1f(uniform.sun,sun);gl.uniform3fv(uniform.sky,sky);
      for(const {buffer,count} of cache.values())drawBuffer(buffer,count);
      const out=[];
      for(const m of r.mobs){box(out,m.x-.38,m.y,m.z-.38,.76,faces[95]);box(out,m.x-.28,m.y+.76,m.z-.28,.56,faces[96]);}
      for(const d of r.world.dropsData.values())box(out,d.x-.18,d.y+.1,d.z-.18,.36,faces[d.id]||faces[48],1.3);
      if(out.length){gl.bindBuffer(gl.ARRAY_BUFFER,dynamic);gl.bufferData(gl.ARRAY_BUFFER,new Float32Array(out),gl.DYNAMIC_DRAW);drawBuffer(dynamic,out.length/6);}
    }
    function release(){
      if(r.world.onEdit===track)delete r.world.onEdit;
      for(const key of cache.keys())discard(key);
      gl.deleteBuffer(dynamic);gl.deleteTexture(tex);gl.deleteProgram(prog);
    }
    return {render,release};
  }
  Object.assign(L,{renderer,mesh,VS,FS});
})(globalThis.Local26);
