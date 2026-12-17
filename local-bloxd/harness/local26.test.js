'use strict';
const assert=require('node:assert/strict');
const {test}=require('node:test');
const vm=require('node:vm');
const fs=require('node:fs');
const path=require('node:path');
const root=path.join(__dirname,'../src/main/assets/bloxd');
const E=global.FableLocalBloxdEngine=require(root+'/local_bloxd_engine');
const L=global.Local26={};
for(const name of ['challenges','world','view','code'])require(root+'/local26/'+name);
const worldMeta=require(root+'/bloxd_world_meta.json'),protocolMap=require(root+'/bloxd_protocol_map.json'),art=require(root+'/local26/art.json');
const engine=(backingMap,more)=>E.createLocalBloxdEngine({protocolMap,worldMeta,backingMap,...more});
for (const mode of L.modes)test(mode+' joins, moves, saves and reopens from a fresh engine',async()=>{
  const map=new Map(), name='A / social #1 👨‍💻';const a=await L.open(await engine(map),mode,name,'seed77');
  assert.ok(art.modes[mode]);assert.ok(fs.statSync(root+'/local26/'+mode+'.jpg').size>1000);
  assert.equal(a.world.seed,'seed77');assert.equal(a.player.joined,true);assert.ok(a.get(16,-4,16)>0);
  const terrain=a.world.terrainModeId;
  for(let i=0;i<50;i++)a.step(.02,{vx:0,vz:0});assert.ok(a.player.onGround,mode+' spawn');
  const y=a.player.y;a.step(.02,{jump:true});assert.ok(a.player.y>y);
  a.edit(-7,0,-4,45);a.act('Nf',{Nk:'/time 13000'});
  await a.save();a.close();await a.world.writeQueue;
  const b=await L.open(await engine(map),mode,name,'different');
  assert.equal(b.world.seed,'seed77');assert.equal(b.world.terrainModeId,terrain);assert.equal(b.get(-7,0,-4),45);assert.equal(b.world.worldTime,13000);assert.equal(b.world.modeRaw,mode);b.close();
});
test('same name separate modes, health, local commands and damage',async()=>{
  const e=await engine();const r=await L.open(e,'classic','A'),s=await L.open(e,'classic_survival','A');assert.notEqual(r.world,s.world);r.edit(6,7,8,4);assert.notEqual(s.get(6,7,8),4);
  e.applyDamage(r.world,r.player,50);assert.equal(r.player.health,100);e.applyDamage(s.world,s.player,50);assert.equal(s.player.health,50);
  s.act('Nf',{Nk:'/gamemode peaceful'});e.applyDamage(s.world,s.player,60);assert.equal(s.player.health,50);
  s.act('Nf',{Nk:'/gamemode survival'});e.applyDamage(s.world,s.player,60);assert.equal(s.player.isAlive,false);s.spawn();assert.equal(s.player.health,100);
  s.close();r.close();
});
test('One Block replenishes on mine, drops collected, and state saved',async()=>{
 const r=await L.open(await engine(),'oneBlock','A');r.player.xRotation=-1.55;assert.equal(r.aim().id,4);r.change(false);assert.equal(r.get(16,-4,16),2);assert.equal(r.world.scenario.broken,1);assert.ok(r.player.inventory.some(x=>x?.name==='Grass Block'));r.close();
});
test('creative catalog, block placement and mining, validates positions',async()=>{
 const r=await L.open(await engine(),'classic_creativeFlat','A');r.act('ej',{gH:0,Hs:r.player.inventory.length+worldMeta.creativeCatalog.indexOf('Code Block')});assert.equal(r.player.inventory[0].name,'Code Block');
 r.player.xRotation=-.8;const place=r.aim().previous;assert.equal(r.get(...place),0);r.change(true);assert.equal(r.get(...place),1510);r.change(false);assert.equal(r.get(...place),0);
 assert.throws(()=>r.edit(1,2,NaN,4));assert.throws(()=>r.edit(1,2,3,60000));assert.equal(r.moveTo(Infinity,10,2),false);r.close();assert.throws(()=>r.grant('Dirt',1));
});
test('full inventory never consumes ingredients when output cannot fit',async()=>{
 const r=await L.open(await engine(),'classic','A');const s=r.player;s.inventory=s.inventory.map(()=>({name:'Stone',amount:999}));s.inventory[0]={name:'Maple Log',amount:10};r.act('ug',{VK:'Maple Wood Planks',sK:0,jsF:1});assert.equal(s.inventory[0].amount,10);s.inventory[5]=null;r.act('ug',{VK:'Maple Wood Planks',sK:0,jsF:1});assert.equal(s.inventory[0].amount,9);assert.equal(s.inventory[5].amount,4);r.close();
});
test('room loads coalesce and a rejected storage write is visible',async()=>{
 const e=await engine(null,{persistence:{get:async()=>null,set:async()=>{throw Error('disk full');}}});const [a,b]=await Promise.all([e.getOrCreateWorld('key','classic'),e.getOrCreateWorld('key','classic')]);assert.equal(a,b);const r=await L.open(e,'classic','fail');await assert.rejects(r.save(),/disk full/);assert.ok(r.world.saveError);r.close();
});
test('world code, block code, callbacks and revision conflicts',async()=>{
 const map=new Map();const e=await engine(map),r=await L.open(e,'classic_worlds','code');const worldId=r.world.worldId;
 const code='onPlayerJoin = id=> {api.sendMessage(id,"welcome");api.setBlock(0,1,2,"Dirt")}; onPlayerChat=(id,text)=>api.broadcastMessage(text)';
 const key={worldId,docKey:'lobby:main.js'};const res=await e.codeApi.collabPush({...key,code,baseRevision:0});assert.equal(res.ok,true);assert.ok((await e.codeApi.collabPush({...key,code:'old',baseRevision:0})).conflict);
 const blockKey=E.makeCodeBlockDocKey(1,2,3);assert.ok((await e.codeApi.collabPush({worldId,docKey:blockKey,code:'api.setBlock(...thisPos,"Stone")',baseRevision:0})).ok);
 const results=[];const w={postMessage:m=>results.push(JSON.parse(JSON.stringify(m)))};w.self=w;vm.runInNewContext(L.source(code),w);const state={id:'1',pos:[16,-3,16],blocks:{},lobby:true};w.onmessage({data:{state,event:'boot'}});assert.deepEqual(results[0].actions,[['message','welcome'],['block',0,1,2,'Dirt']]);w.onmessage({data:{state,event:'onPlayerChat',args:['1','hi']}});assert.deepEqual(results[1].actions,[['message','hi']]);
 r.close();await r.world.writeQueue;const e2=await engine(map);assert.equal((await e2.codeApi.collabPull(key)).code,code);assert.equal((await e2.codeApi.getCodeBlock({worldId,x:1,y:2,z:3})).code,'api.setBlock(...thisPos,"Stone")');
});
test('ray crossing a negative boundary, geometry culling and UV bounds',()=>{
 const get=(x,y,z)=>y===0 && z===0 && (x===0 || x===1)?4:0;const buf=L.mesh({get},art.faces,0,0,0);assert.equal(buf.length,10*6*6);assert.ok(buf.every(Number.isFinite));for(let i=3;i<buf.length;i+=6)assert.ok(buf[i]>=0 && buf[i+1]>=0 && buf[i]<=1 && buf[i+1]<=1);
 assert.equal(L.ray(get,[.5,.5,9],[0,0,-1]),null);assert.deepEqual(L.ray((x)=>x===-2?4:0,[.5,1,1],[-1,0,0]).cell,[-2,1,1]);
});
test('hostile and peaceful simulation, map objectives',async()=>{
 const e=await engine(),a=await L.open(e,'classic','x'),b=await L.open(e,'classic_survival','x'),c=await L.open(e,'parkour','x');for(let i=0;i<100;i++){a.step(.04,{});b.step(.04,{});}assert.equal(a.mobs.length,0);assert.equal(b.mobs.length,1);const [x,y,z]=c.world.scenario.course[5];assert.ok(c.moveTo(x+.5,y+1.01,z+.5));for(let i=0;i<10;i++)c.step(.04,{});assert.equal(c.world.scenario.checkpoint,5);c.spawn();assert.equal(c.player.z,z+.5);a.close();b.close();c.close();
});
test('regenerate deterministic geometry, keep broken blocks and imported edits',async()=>{
  const backing=new Map(),e=await engine(backing),r=await L.open(e,'skyblock','Island','island');
  assert.equal(r.get(18,-3,16),9);r.edit(18,-3,16,0);r.edit(12,0,14,28);r.close();await r.world.writeQueue;
  const snap=backing.get('world:'+r.world.worldId);assert.equal(Object.keys(snap.blockOverrides).length,2);
  const restored=await L.open(await engine(backing),'skyblock','Island','other');assert.equal(restored.get(18,-3,16),0);assert.equal(restored.get(18,-2,16),9);assert.equal(restored.get(12,0,14),28);restored.close();
});
test('on-device worker source in a Node worker: give, chat, block, script error and action limit',async()=>{
  const {Worker}=require('node:worker_threads');
  const run=async(code)=>{
    const boot=`const { parentPort }=require('node:worker_threads');global.self=global;global.postMessage=m=>parentPort.postMessage(m);parentPort.on('message',data=>self.onmessage({data}));`;
    const worker=new Worker(boot+L.source(code),{eval:true});
    let timer;
    try{return await new Promise((resolve,reject)=>{
      timer=setTimeout(()=>reject(Error('Worker timed out')),2000);worker.on('error',reject);worker.on('message',resolve);
      worker.postMessage({event:'boot',state:{id:'1',origin:[1,2,3],lobby:true,blocks:{}}});
    });}finally{clearTimeout(timer);await worker.terminate();}
  };
  const data=await run('onPlayerJoin=id=>{api.giveItem(id,"Dirt",3);api.sendMessage(id,"Ready");api.setBlock(...thisPos,"Stone");}');
  assert.deepEqual(data.actions,[['give','Dirt',3],['message','Ready'],['block',1,2,3,'Stone']]);
  assert.match((await run('api.getPosition("not-here")')).error,/Unknown local player/);
  assert.match((await run('for(let i=0;i<129;i++)api.log(i)')).error,/128/);
});
