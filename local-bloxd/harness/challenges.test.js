'use strict';
const assert=require('node:assert/strict');
const {test}=require('node:test');
const vm=require('node:vm');
const fs=require('node:fs');
const root=require('node:path').join(__dirname,'../src/main/assets/bloxd');
const E=global.FableLocalBloxdEngine=require(root+'/local_bloxd_engine');
const L=global.Local26={};
for(const name of ['challenges','world','view','code'])require(root+'/local26/'+name);
const worldMeta=require(root+'/bloxd_world_meta.json'),protocolMap=require(root+'/bloxd_protocol_map.json');
const create=(backingMap)=>E.createLocalBloxdEngine({protocolMap,worldMeta,backingMap});
const start=async(m,store)=>L.open(await create(store),m,'Round','spring');
function step(r,n=1){for(let i=0;i<n;i++)r.step(.025,{vx:0,vz:0});}
function place(r,x,y,z){assert.equal(r.moveTo(x+.5,y+.001,z+.5),true,'open position '+[x,y,z]);step(r,3);}
function tag(r,n=1){for(let i=0;i<n;i++){r.change(false,{mob:r.mobs[0]});step(r,46);}}
test('Duel tags, score limit and finished state freeze',async()=>{
 const r=await start('duels');tag(r,5);assert.equal(r.game.q.score,5);assert.equal(r.game.q.phase,'won');const t=r.game.q.time;step(r,100);assert.equal(r.game.q.time,t);r.close();
});
test('Duel without movement: rival can reach the player and win',async()=>{
 const r=await start('duels');step(r,1600);assert.equal(r.game.q.phase,'lost');assert.equal(r.game.q.other,5);r.close();
});
test('Spleef: remove the supporting snow or fall if inactive',async()=>{
 const r=await start('greenville_spleefMM');r.edit(16,-4,6,0);step(r);assert.equal(r.game.q.phase,'won');r.close();
 const s=await start('greenville_spleefMM');step(s,140);assert.equal(s.game.q.phase,'lost');s.close();
});
test('Bridge: reach goal, restore both scores from disk, finish the round',async()=>{
 const store=new Map(),r=await start('bridge',store);place(r,16,-3,0);assert.equal(r.game.q.score,1);step(r,270);assert.equal(r.game.q.other,1);r.close();await r.world.writeQueue;
 const b=await start('bridge',store);assert.equal(b.game.q.score,1);assert.equal(b.game.q.other,1);place(b,16,-3,0);place(b,16,-3,0);assert.equal(b.game.q.phase,'won');b.close();
 const c=await start('bridge');step(c,1050);assert.equal(c.game.q.phase,'lost');c.close();
});
test('BedWars: both beds change respawn rules and opponent can lose',async()=>{
 const r=await start('bedwars_solo');step(r,470);assert.equal(r.game.q.blue,false);assert.equal(r.get(16,-3,18),0);place(r,16,-3,0);r.player.xRotation=-.46;r.player.yRotation=0;
 assert.equal(r.aim()?.id,448);r.change(false);assert.equal(r.get(16,-3,-2),0);assert.equal(r.game.q.red,false);tag(r,3);assert.equal(r.game.q.phase,'won');r.close();
 const s=await start('bedwars_solo');s.game.fall();assert.equal(s.game.q.phase,'playing');step(s,465);s.game.fall();assert.equal(s.game.q.phase,'lost');s.close();
});
test('SkyWars: remove three opponents, fall in a separate round',async()=>{
 const r=await start('skywars');tag(r,9);assert.equal(r.mobs.length,0);assert.equal(r.game.q.phase,'won');r.close();
 const s=await start('skywars');s.game.fall();assert.equal(s.game.q.phase,'lost');s.close();
});
test('Bingo: physical mining counts distinct targets and completes a line',async()=>{
 const r=await start('bingo');for(let i=0;i<3;i++){
  place(r,10+4*i,-3,8);r.player.xRotation=-.46;r.player.yRotation=0;assert.equal(r.aim()?.id,r.game.q.card[i]);r.change(false);
 }
 assert.equal(r.game.q.phase,'won');r.close();
});
test('Evil Tower: checkpoint and top and timed failure',async()=>{
 const r=await start('eviltower');place(r,7,3,7);assert.equal(r.game.q.score,6);r.game.fall();assert.equal(r.player.y,3.01);place(r,16,33,16);assert.equal(r.game.q.phase,'won');r.close();
 const b=await start('eviltower');b.game.q.time=179.99;step(b);assert.equal(b.game.q.phase,'lost');b.close();
});
test('Natural Disaster warning, restore, six waves on designated safe tiles and loss',async()=>{
 const map=new Map(),first=await start('naturalDisaster',map);step(first,55);assert.equal(first.game.q.warning,true);first.close();await first.world.writeQueue;
 const r=await start('naturalDisaster',map);assert.equal(r.game.q.warning,true);
 for(let i=0;i<6;i++){
  while(!r.game.q.warning && r.game.q.phase==='playing')step(r);
  let moved=false;for(let x=9;x<23;x++)if(r.get(x,-4,10)===31){place(r,x,-3,10);moved=true;break;}
  assert.ok(moved);for(let n=0;n<205 && r.game.q.wave===i && r.game.q.phase==='playing';n++)step(r);
 }
 assert.equal(r.game.q.phase,'won');r.close();
 const b=await start('naturalDisaster');step(b,55);for(let x=8;x<=24;x++)if(b.get(x,-4,10)===99){place(b,x,-3,10);break;}step(b,150);assert.equal(b.game.q.phase,'lost');b.close();
});
test('Simon Says: obey positive instructions, ignore decoys, three strikes',async()=>{
 for(const win of [true,false]){
  const r=await start('simonSays');let i=0;
  while(r.game.q.phase==='playing' && i<7){const [color,obey]=r.game.q.orders[i++];const loc=(win===obey)?[[13,13],[19,13],[13,19],[19,19]][color]:[16,16];place(r,loc[0],-3,loc[1]);step(r,238);}
  assert.equal(r.game.q.phase,win?'won':'lost');r.close();
 }
});
test('Full bags cannot silently lose ingredients during salvage',async()=>{
 const r=await start('classic');const inv=r.player.inventory;for(let i=0;i<inv.length;i++)inv[i]={name:'Stone',amount:999};inv[0]={name:'Maple Wood Planks',amount:8};const prior=JSON.stringify(inv);
 r.act('Oi',{Om:0,Qm:4});assert.equal(JSON.stringify(r.player.inventory),prior);r.player.inventory[3]=null;r.act('Oi',{Om:0,Qm:4});assert.equal(r.player.inventory[0].amount,4);assert.equal(r.player.inventory[3].name,'Maple Log');r.close();
});
test('Worker API: array signatures, inventory, health, cancellable changes and chat',()=>{
 const messages=[],worker={postMessage:v=>messages.push(JSON.parse(JSON.stringify(v)))};worker.self=worker;
 const code=`onPlayerJoin=id=>{api.setPosition(id,[0,3,4]);api.setBlock([1,2,3],'Dirt');api.setHealth(id,70);api.giveItem(id,'Stone',8);api.removeItemName(id,'Stone',3);api.setSelectedInventorySlotI(id,0);api.log(api.getPlayerId('Alex'),api.getHealth(id),api.getInventoryItemAmount(id,'Stone'),api.getHeldItem(id).name,api.getBlock([1,2,3]),api.hasItem(id,'Stone'))};onPlayerChat=()=>false;onPlayerChangeBlock=()=> 'preventChange';onBlockStand=()=>api.log('land');onPlayerJump=()=>api.log('jump');tick=ms=>api.log(ms)`;
 vm.runInNewContext(L.source(code),worker);const state={id:'1',origin:[1,2,3],name:'Alex',inventory:[null,null],selected:0,health:100,blocks:{},lobby:true,stacks:{Stone:999}};
 for(const event of ['boot','onPlayerChat','onPlayerChangeBlock','tick','onPlayerJump','onBlockStand'])worker.onmessage({data:{state,event,args:[50]}});
 assert.equal(messages[0].actions.at(-1)[1],'1 70 5 Stone Dirt true');assert.equal(messages[1].result,false);assert.equal(messages[2].result,'preventChange');assert.equal(messages[3].actions[0][1],'50');assert.equal(messages[4].actions[0][1],'jump');assert.equal(messages[5].actions[0][1],'land');
});
test('Blocked localStorage getter does not crash offline boot',async()=>{
 Object.defineProperty(global,'localStorage',{configurable:true,get(){throw Error('blocked');}});
 try{const e=await create();e.setPlayerName('NewName');assert.equal(e.getPlayerName(),'NewName');}finally{delete global.localStorage;}
});
test('First One Block launch targets grass without synthetic view changes; fresh engine restores mining and camera',async()=>{
 const map=new Map(),r=await start('oneBlock',map);assert.equal(r.aim().id,4);r.change(false);assert.equal(r.aim().id,2);r.player.yRotation=1.25;r.player.xRotation=-1.45;
 await r.save();r.close();await r.world.writeQueue;const next=await start('oneBlock',map);assert.equal(next.world.scenario.broken,1);assert.equal(next.player.xRotation,-1.45);assert.equal(next.player.yRotation,1.25);assert.equal(next.aim().id,2);next.close();
});
test('Physical duel aim and full local opponent respawn cycle without simulated hits',async()=>{
 const r=await start('duels');
 for(let i=0;i<1300 && r.game.q.phase==='playing';i++){
  const target=r.mobs[0],dx=target.x-r.player.x,dz=target.z-r.player.z;
  r.player.yRotation=Math.atan2(dx,-dz);r.player.xRotation=Math.atan2(target.y+.6-r.player.y-1.55,Math.hypot(dx,dz));
  if(r.aim()?.mob)r.change(false);
  step(r);
 }
 assert.equal(r.game.q.phase,'won');assert.equal(r.game.q.score,5);r.close();
});
test('Spleef: a real ray can remove snow and drop a rival without direct world writes',async()=>{
 const r=await start('greenville_spleefMM');step(r,80);
 const b=r.mobs[0],dx=b.x-r.player.x,dz=b.z-r.player.z;
 r.player.yRotation=Math.atan2(dx,-dz);r.player.xRotation=Math.atan2(-3-r.player.y-1.55,Math.hypot(dx,dz));
 const hit=r.aim();assert.equal(hit.id,8);r.change(false);step(r);assert.equal(r.game.q.phase,'won');r.close();
});
test('Code-selected final hotbar slot persists without affecting another world',async()=>{
 const store=new Map(),r=await start('classic_worlds',store);r.select(9);r.setHealth(83);await r.save();r.close();await r.world.writeQueue;
 const b=await start('classic_worlds',store);assert.equal(b.player.selectedSlot,9);assert.equal(b.player.health,83);b.close();
 const c=await start('classic',store);assert.equal(c.player.selectedSlot,0);assert.equal(c.player.health,100);c.close();
});
