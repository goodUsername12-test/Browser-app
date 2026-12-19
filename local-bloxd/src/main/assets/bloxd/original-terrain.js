(function (root) {
  'use strict';
  const js='/static/js/awn0ps.worldgenWorker.0b750ab0.chunk.js';
  const wasm='/static/media/bloxd_wasm_workers_bg.60aa0ed3565d7a5435cf.wasm';
  const index=(x,y,z)=>((x&31)<<10)+((y&31)<<5)+(z&31);
  // Preserve the saved Map<"x,y,z", block>. Index only edited voxels, not
  // complete 64 KiB chunks. The index belongs to a world, not to its seed.
  class ChunkEdits extends Map {
    constructor() {
      super();
      this.byChunk = new Map();
    }
    set(key, id) {
      const [x,y,z] = key.split(',').map(Number);
      if (![x,y,z].every(Number.isSafeInteger) || key !== `${x},${y},${z}` ||
          Math.max(Math.abs(x),Math.abs(y),Math.abs(z)) > 2097151) return this;
      const bucket = `${x>>5},${y>>5},${z>>5}`;
      let edits = this.byChunk.get(bucket);
      if (!edits) this.byChunk.set(bucket, edits = new Map());
      edits.set(index(x,y,z), id);
      return super.set(key, id);
    }
    delete(key) {
      if (!super.delete(key)) return false;
      const [x,y,z] = key.split(',').map(Number);
      const bucket = `${x>>5},${y>>5},${z>>5}`;
      const edits = this.byChunk.get(bucket);
      edits.delete(index(x,y,z));
      if (!edits.size) this.byChunk.delete(bucket);
      return true;
    }
    clear() {
      this.byChunk.clear();
      super.clear();
    }
  }
  function unpack(message) {
    const {bytes,len,status}=message;
    if(status!==0||!Number.isInteger(len)||len<34||len>bytes.byteLength)throw Error('Original worker rejected generation');
    const data=new Uint8Array(bytes,0,len),hash=new TextDecoder().decode(data.subarray(0,32));
    if(!/^[a-f0-9]{32}$/i.test(hash))throw Error('Chunk hash format');
    let at=32,cursor=0;
    function next(){let v=0;for(let shift=0;shift<=14;shift+=7){if(at>=len)throw Error('Truncated RLE');const b=data[at++];v|=(b&127)<<shift;if(!(b&128))return v;}throw Error('Overflow in RLE');}
    const blocks=new Uint16Array(32768);
    while(at<len){const n=next(),id=next();if(!n||cursor+n>32768||id>65535)throw Error('Invalid chunk');blocks.fill(id,cursor,cursor+n);cursor+=n;}
    if(cursor!==32768)throw Error('Incomplete chunk');
    return {rle:data.slice(32),blocks,hash};
  }
  function service(spawn,load) {
    let worker,loading,seed,ticket=0;const jobs=new Map(),cache=new Map(),pending=new Map();
    function failure(e){const error=e instanceof Error?e:new Error(String(e?.message||e));if(worker)worker.terminate();worker=loading=seed=null;for(const p of jobs.values()){clearTimeout(p.timer);p.reject(error);}jobs.clear();}
    function wait(key){return new Promise((resolve,reject)=>{jobs.set(key,{resolve,reject,timer:setTimeout(()=>failure(Error('World generation timeout')),30000)});});}
    async function init(){
      const mod=await load(wasm);worker=spawn(js);worker.onerror=failure;
      worker.onmessage=({data:m})=>{
        if(m.type==='lost')return failure(m.reason);
        if(m.type!=='started'&&m.type!=='result')return;
        const id=m.type==='started'?0:m.ticket,j=jobs.get(id);if(!j)return;
        jobs.delete(id);clearTimeout(j.timer);try{j.resolve(id?unpack(m):null);}catch(e){j.reject(e);}
      };
      const ok=wait(0);try{worker.postMessage({type:'start',ft:32,module:mod});}catch(e){failure(e);}return ok;
    }
    function key(w,x,y,z){return JSON.stringify([w.seed,x,y,z]);}
    async function read(w,x,y,z){
      if(![x,y,z].every(n=>Number.isInteger(n)&&Math.abs(n)<=65535))throw Error('Chunk outside room bounds');
      const k=key(w,x,y,z);
      if(cache.has(k)){const v=cache.get(k);cache.delete(k);cache.set(k,v);return v;}
      if(pending.has(k))return pending.get(k);
      if(pending.size>=256)throw Error('Generation queue full');
      const task=(async()=>{
        await (loading||=init().catch(e=>{loading=null;throw e;}));
        if(w.seed!==seed){worker.postMessage({type:'seed',settings:{fD:true,BD:w.seed,zD:[],SD:null,su:false}});seed=w.seed;}
        const id=++ticket,bytes=new ArrayBuffer(8192),result=wait(id);
        try{worker.postMessage({type:'generate',ticket:id,x:x*32,y:y*32,z:z*32,bytes},[bytes]);}catch(e){failure(e);}
        const val=await result;cache.set(k,val);if(cache.size>192)cache.delete(cache.keys().next().value);return val;
      })();pending.set(k,task);try{return await task;}finally{pending.delete(k);}
    }
    function block(w,x,y,z){return w.overrides.get(`${x},${y},${z}`)??cache.get(key(w,x>>5,y>>5,z>>5))?.blocks[index(x,y,z)];}
    async function chunk(w,x,y,z,encode){
      const raw = await read(w,x,y,z);
      if (!w.overrides.size) return raw.rle;
      if (w.overrides instanceof ChunkEdits) {
        const edits = w.overrides.byChunk.get(`${x},${y},${z}`);
        if (!edits) return raw.rle;
        const blocks = raw.blocks.slice();
        for (const [offset,id] of edits) blocks[offset] = id;
        return encode(blocks);
      }
      // A plain Map is still accepted by existing service consumers.
      let blocks = null;
      for (const [position,id] of w.overrides) {
        const [a,b,c] = position.split(',').map(Number);
        if (a>>5===x && b>>5===y && c>>5===z) {
          blocks ||= raw.blocks.slice();
          blocks[index(a,b,c)] = id;
        }
      }
      return blocks ? encode(blocks) : raw.rle;
    }
    async function spawnPoint(w){let empty=0;for(let cy=2;cy>=-4;cy--){await read(w,0,cy,0);for(let y=cy*32+31;y>=cy*32;y--){const id=block(w,16,y,16);if(id===0){empty++;continue;}if(empty>=3)return [16.5,y+1.1,16.5];empty=0;}}throw Error('No safe spawn in the generated column');}
    return {read,chunk,block,spawnPoint,createOverrides:()=>new ChunkEdits(),close:()=>{failure(Error('Closed'));cache.clear();}};
  }
  if(typeof module!=='undefined'&&module.exports){module.exports={service,unpack,index};return;}
  root.originalTerrain=service(url=>new Worker(url,{type:'module',name:'Room world generation'}),async url=>{const r=await fetch(url);if(!r.ok)throw Error('Missing worker WebAssembly');return WebAssembly.compile(await r.arrayBuffer());});
})(globalThis);
