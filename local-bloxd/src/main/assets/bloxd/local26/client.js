'use strict';
(async function(L,E){
  const $=id=>document.getElementById(id), canvas=$('view'), pane=$('body'), overlay=$('overlay');
  const cacheKey='local26:visited';
  let engine,art,meta,atlas,stacks,room,view,worldCode,blockCode,toastTimer,frame,opening=false;
  let temporary=false;
  let lastStanding='',lastHud='',lastSlots='',flying=false,maySave=true,prev=0,lastSave=0,lastTick=0,held=0;
  const state={keys:new Set(),dx:0,dz:0}, pointers=new Map();
  function element(type,parent,text,style){const el=document.createElement(type);if(style)el.className=style;if(text!=null)el.textContent=text;if(parent)parent.append(el);return el;}
  function notice(msg,error=false){const n=$('notice');n.textContent=String(msg).slice(0,400);n.setAttribute('role',error?'alert':'status');n.hidden=false;clearTimeout(toastTimer);toastTimer=setTimeout(()=>n.hidden=true,error?6500:2500);}
  function problem(e){notice(e.message||e,true);console.error('[LOCAL26]',String(e));}
  function safe(f){return e=>{try{Promise.resolve(f(e)).catch(problem);}catch(err){problem(err);}};}
  const button=(parent,title,fn,style)=>{const b=element('button',parent,title,style);b.onclick=safe(fn);return b;};
  const click=(id,fn)=>$(id).onclick=safe(fn);
  function reset(){pointers.clear();state.keys.clear();state.dx=state.dz=0;$('pad').firstElementChild.style.transform='';held=0;}
  function show(title){reset();if(document.pointerLockElement)document.exitPointerLock();$('heading').textContent=title;pane.replaceChildren();overlay.hidden=false;pane.scrollTop=0;}
  function close(){overlay.hidden=true;pane.replaceChildren();prev=lastTick=performance.now();reset();}
  function input(hint,val=''){const el=element('input',pane);el.placeholder=hint;el.value=val;el.autocomplete='off';el.setAttribute('aria-label',hint);return el;}
  function remember(){if(temporary)return [];try{const items=JSON.parse(localStorage.getItem(cacheKey)||'[]');return Array.isArray(items)?items.filter(v=>art.modes[v?.mode] && typeof v.name==='string'):[];}catch{return [];}}
  function record(r){
    try{const list=remember().filter(v=>v.mode!==r.mode||v.name!==r.name);list.unshift({mode:r.mode,name:r.name});localStorage.setItem(cacheKey,JSON.stringify(list.slice(0,150)));}
    catch{notice('World list unavailable. Reopen by using the same mode and name.',true);}
  }
  function choose(mode){
    show(art.modes[mode]);
    const hints={classic:'Build and gather with no hostile creatures or damage.',classic_survival:'Gather blocks, craft and stay alive. Watch for roaming creatures.',classic_creative:'Fly, pick unlimited blocks, and build.',classic_creativeFlat:'A level world for building.',classic_worlds:'A creative world with editable JavaScript. Open </> or press F8.',plots:'A flat world divided into 32-block plots.',oneBlock:'Look down. Mine the regenerating block beneath you to expand.',skyblock:'Bridge across the void to gather resources.',classic_skyGrid:'Jump between blocks or build paths through the grid.',parkour:'Run and jump toward the gold platform. Green marks checkpoints.',classic_survivalDayNight:'Prepare before sunset. Creatures come out at night.'};
    element('p',pane,L.challenge.rules[mode]||hints[mode]);const name=input('World name','My world');name.maxLength=80;const seed=input('Seed (optional, new worlds only)');seed.maxLength=80;
    element('small',pane,'An existing name opens its saved world. New worlds start with local rules.');
    button(pane,'Play offline',()=>start(mode,name.value,seed.value),'start');
    for(const v of remember().filter(a=>a.mode===mode))button(pane,'Resume '+v.name,()=>start(mode,v.name));
  }
  async function start(mode,name,seed){
    if(opening||room)return;opening=true;
    try{
      engine.setPlayerName($('nickname').value);$('nickname').value=engine.getPlayerName();
      room=await L.open(engine,mode,name,seed);
      view=L.renderer(canvas,atlas,art.faces,room);
      lastStanding='';worldCode=L.runner(room,notice,stacks);blockCode=L.runner(room,notice,stacks);
      flying=false;lastSlots=lastHud='';maySave=!temporary;
      if(temporary)notice('Temporary world. Progress lasts until you close this page.',true);
      if(maySave) {await room.save();record(room);}
      close();$('picker').hidden=true;$('hud').hidden=false;
      prev=lastTick=lastSave=performance.now();view.render();refresh();frame=requestAnimationFrame(loop);
      console.log('[LOCAL26] opened '+mode+'; canvas '+canvas.width+'x'+canvas.height);
    }catch(e){cleanUp();throw e;}finally{opening=false;}
  }
  function cleanUp(){
    cancelAnimationFrame(frame);reset();worldCode?.stop();blockCode?.stop();view?.release();room?.close();room=null;view=null;
    $('picker').hidden=false;$('hud').hidden=true;
  }
  async function save(){if(!maySave)throw Error('No persistent storage for this session');await room.save();record(room);}
  async function leave(){if(maySave)await save();cleanUp();close();}
  function card(){
    const q=room.game.q;show('Bingo');
    element('small',pane,'Mine three blocks in a row, column or diagonal.');
    const grid=element('div',pane,null,'bingo');
    for(const id of q.card){
      const name=room.resolveItemInfo(id).name;
      const cell=element('div',grid,(q.marked.includes(id)?'✓ ':'')+name,q.marked.includes(id)?'chosen':'');
      icon(cell,name);
    }
  }
  function result(){
    const q=room.game.q;
    show(q.phase==='won'?'You won':'Round over');
    element('p',pane,`${q.summary} · ${q.time.toFixed(1)} s`);
    button(pane,'New round · new save',async()=>{
      const {mode,name,world}=room;
      const next=Array.from(name.replace(/ · [a-z0-9]{8,}$/,'')).slice(0,24).join('')+' · '+Date.now().toString(36);
      await leave();await start(mode,next,world.seed);
    },'start');
    button(pane,maySave?'Save & exit':'Exit',leave);
  }
  function pause(){
    if(room.game && room.game.q.phase!=='playing')return result();
    show(room.name);const p=room.player;
    element('small',pane,art.modes[room.mode]+'  /  '+(room.world.peaceful?'Peaceful':room.world.gameMode)+'  /  seed '+room.world.seed);
    element('p',pane,'Drag on the right to look. Move with the pad or WASD. Use the on-screen Mine and Place buttons, or Q and R. Double-click to lock the mouse, then use left and right clicks. Keys 1 to 0 select the ten slots. Space jumps; shift descends when flying. E opens your bag, T opens chat, F8 opens code.');
    if(room.game)element('p',pane,L.challenge.rules[room.mode]);
    const row=element('div',pane,null,'row');button(row,'Resume',close,'start');
    if(room.world.gameMode==='creative')button(row,flying?'Land':'Fly',()=>{flying=!flying;close();});
    if(!room.game || room.mode==='eviltower')button(row,p.isAlive?'Back to spawn':'Respawn',()=>{room.spawn();close();});
    if(maySave)button(row,'Save now',async()=>{await save();notice('Saved on this device');});
    button(row,maySave?'Save & exit':'Exit without saving',leave);
    if(room.world.saveError) {element('p',pane,'Last save failed: '+room.world.saveError);button(pane,'Discard unsaved progress',()=>{cleanUp();close();});}
  }
  function icon(b,name){
    const i=document.createElement('i');const id=room.resolveItemInfo(name)?.id;const t=art.faces[id]?.[0];
    if(t==null)i.textContent=name?.slice(0,5)||'';
    else{ i.style.backgroundImage=`url("${atlas.src}")`;i.style.backgroundSize='1920px 1920px';i.style.backgroundPosition=`-${(t%32)*60+15}px -${Math.floor(t/32)*60+15}px`; }
    b.prepend(i);
  }
  function select(i){room.act('Eh',i);lastSlots='';refresh();notice(room.player.inventory[i]?.name||'Empty');}
  function refresh(){
    const {player:p,world:w}=room;const txt=`${art.modes[room.mode]}  ·  ${p.health} HP${flying?'  ·  Flying':''}\n${[p.x,p.y,p.z].map(Math.floor).join('  ')}${room.mode==='oneBlock'?'  ·  '+(w.scenario.broken||0)+' mined':''}${w.saveError?'  Save error':''}`;
    if(txt!==lastHud){$('stats').textContent=txt;lastHud=txt;}
    $('code').hidden=!!room.game;$('card').hidden=room.mode!=='bingo';$('goal').hidden=!room.game;
    if(room.game)$('goal').textContent=room.game.status();
    $('down').hidden=!flying;const hit=room.aim();$('runblock').hidden=!!room.game||hit?.id!==1510;$('object').textContent=hit?.mob?'Roamer':hit?room.resolveItemInfo(hit.id)?.name||'':'';
    const key=p.selectedSlot+JSON.stringify(p.inventory.slice(0,10));if(key===lastSlots)return;lastSlots=key;
    const bar=$('hotbar');bar.replaceChildren();
    p.inventory.slice(0,10).forEach((v,i)=>{const b=button(bar,'',()=>select(i),i===p.selectedSlot?'chosen':'');b.setAttribute('aria-label',v?.name||'Empty');if(v){icon(b,v.name);element('b',b,v.amount);}});
  }
  function bag(section='Pack'){
    const p=room.player;show('Backpack');const tabs=element('div',pane,null,'row');
    const choices=room.world.gameMode==='creative'?['Pack','Craft','Blocks']:['Pack','Craft'];
    for(const tab of choices)button(tabs,tab,()=>bag(tab),section===tab?'chosen':'');
    element('small',pane,'Active slot '+(p.selectedSlot+1)+': '+(p.inventory[p.selectedSlot]?.name||'Empty')+'. Tap an item to move it here.');
    if(section==='Pack' && p.inventory[p.selectedSlot]){
      const ops=element('div',pane,null,'row');button(ops,'Drop one',()=>{room.act('Ag',{qH:p.selectedSlot,IH:1,Jk:0});bag();});
      button(ops,'Salvage stack',()=>{room.act('Oi',{Om:p.selectedSlot,Qm:p.inventory[p.selectedSlot].amount});bag();});
    }
    const q=input('Search '+section.toLowerCase());const grid=element('div',pane,null,'items');
    function render(){
      grid.replaceChildren();const term=q.value.toLowerCase();const match=n=>n.toLowerCase().includes(term);
      if(section==='Pack')p.inventory.forEach((v,i)=>{
        if(v && match(v.name)){const b=button(grid,v.name+' ×'+v.amount,()=>{room.act('ej',{gH:p.selectedSlot,Hs:i});close();});icon(b,v.name);}
      });
      if(section==='Blocks')Object.keys(art.faces).map(Number).filter(id=>id>1 && id!==127).forEach(id=>{
        const name=meta.items[id][0];if(!match(name))return;
        const idx=meta.creativeCatalog.indexOf(name);if(idx<0)return;
        const b=button(grid,name,()=>{room.act('ej',{gH:p.selectedSlot,Hs:p.inventory.length+idx});close();});icon(b,name);
      });
      if(section==='Craft'){
        const recipes=[];
        for(const [out,variants] of Object.entries(meta.recipes))if(match(out)) variants.forEach(([qty,inputs],i)=>{
          const enough=inputs.every(([alts,n])=>p.inventory.reduce((sum,item)=>sum+(item&&alts.includes(item.name)?item.amount:0),0)>=n);
          const label=inputs.map(([alts,n])=>`${n} ${alts[0]}`).join(', ');recipes.push({out,i,qty,enough,label});
        });
        for(const v of recipes.sort((a,b)=>Number(b.enough)-Number(a.enough)).slice(0,75)){
          const b=button(grid,`${v.out} ×${v.qty} (${v.label})`,()=>{const before=JSON.stringify(p.inventory);room.act('ug',{VK:v.out,sK:v.i,jsF:1});notice(before===JSON.stringify(p.inventory)?'Cannot craft: check ingredients and free space.':'Crafted '+v.out);bag('Craft');});
          b.disabled=!v.enough && room.world.gameMode!=='creative';
        }
      }
    }
    q.oninput=render;render();
  }
  function talk(){
    show('Local chat');const log=element('pre',pane,room.world.chatLog.slice(-40).map(m=>m.content).join('\n')||'Type /help for world commands.');log.scrollTop=log.scrollHeight;
    const entry=input('Message or /command');entry.maxLength=512;
    function send(){
      const text=entry.value.trim(),current=room;if(!text||entry.disabled)return;
      entry.disabled=true;
      if(text.startsWith('/')){
        if(room.game)room.message('Commands are unavailable in a challenge.');
        else room.act('Nf',{Nk:text});
        if(room.world.gameMode!=='creative')flying=false;
        talk();return;
      }
      worldCode.request('onPlayerChat',[room.player.eId,text],(ok,response)=>{
        if(room!==current)return;
        if(ok && response!==false && response!==null){
          if(typeof response==='string')room.message(response+text);
          else room.act('Nf',{Nk:text});
        }
        if(!overlay.hidden && $('heading').textContent==='Local chat')talk();
      });
    }
    entry.onkeydown=e=>{if(e.key==='Enter')send();};button(pane,'Send',send,'start');entry.focus();
  }
  async function editor(where=null){
    if(room.game){notice('World scripting is available in sandbox worlds, outside challenges.');return;}
    const current=room,hit=room.aim();const block=where!=null;
    const docKey=block?E.makeCodeBlockDocKey(...where):'lobby:main.js';
    const api=engine.codeApi,worldId=room.world.worldId,control=block?blockCode:worldCode;
    const doc=await api.collabPull({worldId,docKey});if(current!==room)return;
    if(!doc.ok)throw Error(doc.error);show(block?'Code block '+where.join(', '):'World code');
    const area=element('textarea',pane);area.spellcheck=false;area.autocapitalize='off';area.maxLength=64000;area.value=doc.code;
    const row=element('div',pane,null,'row');let rev=doc.revision;
    async function write(){
      if(current!==room)throw Error('World changed');
      const result=await api.collabPush({worldId,docKey,baseRevision:rev,code:area.value});
      if(!result.ok)throw Error(result.error);rev=result.revision;if(maySave)await save();
    }
    button(row,'Save',async()=>{await write();notice((maySave?'Saved':'Temporary')+' revision '+rev);});
    button(row,'Save & run',async()=>{const src=area.value;await write();if(current!==room)return;control.run(src,where);close();},'start');
    button(row,'Stop',()=>{control.stop();notice('Script stopped');});
    if(block)button(row,'World code',()=>editor());
    else if(hit?.id===1510)button(row,'Target block',()=>editor(hit.cell));
    button(row,'Example',()=>{area.value+=block?'\napi.setBlock(thisPos[0],thisPos[1]+1,thisPos[2],"Block of Gold");':'\nonPlayerJoin = id => api.sendMessage(id,"Welcome!");\nonPlayerChat = (id,text) => api.broadcastMessage("Echo: "+text);';});
    element('small',pane,'Runs only when you press Run. Use your own code. Callbacks: onPlayerJoin, onPlayerChat, onPlayerChangeBlock, onPlayerJump, onBlockStand, onPlayerClick, tick (50 ms). Local API: getBlock (within 4 blocks), setBlock, setBlockRect, getPosition, setPosition, getHealth, setHealth (0 to 100), getVelocity, getPlayerIds, getPlayerId, getEntityName, getItemSlot, getHeldItem, getInventoryItemAmount, hasItem, getSelectedInventorySlotI, setSelectedInventorySlotI, giveItem, removeItemName, sendMessage, broadcastMessage, log. Max 128 actions per event. Aim at a Code Block to edit its code.');
  }
  function change(place){
    const current=room,p=room.player,hit=room.aim();
    if(!hit || !p.isAlive)return;
    const pt=place?hit.previous:hit.cell;
    if(hit.mob || room.game){room.change(place,hit);return;}
    if(!pt)return;
    const old=room.get(...pt),before=room.resolveItemInfo(old);
    const item=room.resolveItemInfo(p.inventory[p.selectedSlot]?.name);
    if(place && (!item || item.typeFlag!==1)){room.change(place,hit);return;}
    const from=before?.name||'Air', to=place?item.name:'Air';
    worldCode.notify('onPlayerClick',p.eId,place,...hit.cell,room.resolveItemInfo(hit.id)?.name||'Air',null);
    worldCode.request('onPlayerChangeBlock',[p.eId,...pt,from,to,place?null:room.resolveItemInfo(before?.dropItemId)?.name||null],(ok,result)=>{
      if(!ok || !active() || room!==current || !p.isAlive || result==='preventChange' || room.get(...pt)!==old)return;
      if(place && p.inventory[p.selectedSlot]?.name!==item.name)return;
      room.change(place,hit,result);
    });
  }
  const active=()=>room && overlay.hidden && !document.hidden;
  const key=k=>state.keys.has(k);
  function loop(time){
    if(!room)return;
    try{
      if(active()){
        const p=room.player;
        const dt=L.clamp((time-prev)/1000,.001,.04);
        const side=state.dx+Number(key('KeyD'))-Number(key('KeyA')),forward=state.dz+Number(key('KeyW'))-Number(key('KeyS'));
        const speed=(flying?8:key('ControlLeft')?7:5)/Math.max(1,Math.hypot(side,forward));const c=Math.cos(p.yRotation),s=Math.sin(p.yRotation);
        const up=key('Space')||[...pointers.values()].some(v=>v.kind==='jump');const down=key('ShiftLeft')||[...pointers.values()].some(v=>v.kind==='down');
        const grounded=p.onGround;
        room.step(dt,{vx:(side*c+forward*s)*speed,vz:(side*s-forward*c)*speed,vy:6*(Number(up)-Number(down)),flying,jump:up});
        if(held && time>=held){change(false);held=time+280;}
        if(grounded && !p.onGround && p.vy>0 && up && !flying)worldCode.notify('onPlayerJump',p.eId);
        const foot=[Math.floor(p.x),Math.floor(p.y-.01),Math.floor(p.z)];
        if(p.onGround && lastStanding!==foot.join())worldCode.notify('onBlockStand',p.eId,...foot,room.resolveItemInfo(room.get(...foot))?.name||'Air');
        lastStanding=p.onGround?foot.join():'';
        if(time-lastTick>=50){
          const count=Math.min(4,Math.floor((time-lastTick)/50));
          for(let i=0;i<count;i++)worldCode.notify('tick',50);
          lastTick=time-(time-lastTick)%50;refresh();
        }
        if(time-lastSave>5000 && maySave){lastSave=time;room.save().catch(problem);}
        if(!p.isAlive || (room.game && room.game.q.phase!=='playing'))pause();view.render();
      }
    }catch(e){pause();problem(e);}
    prev=time;frame=requestAnimationFrame(loop);
  }
  function look(x,y){const p=room.player;p.yRotation=(p.yRotation+x*.005)%(2*Math.PI);p.xRotation=L.clamp(p.xRotation-y*.005,-1.56,1.56);}
  function point(e){
    const t=pointers.get(e.pointerId);if(!active()||!t)return;
    if(t.kind==='pad'){
      const box=$('pad').getBoundingClientRect();const x=(e.clientX-box.x-box.width/2)/(box.width*.36),z=(box.y+box.height/2-e.clientY)/(box.height*.36),scale=Math.max(1,Math.hypot(x,z));
      state.dx=x/scale;state.dz=z/scale;$('pad').firstElementChild.style.transform=`translate(${state.dx*62}%,${-state.dz*62}%)`;
    }else if(t.kind==='view' && !document.pointerLockElement){look(e.clientX-t.x,e.clientY-t.y);t.x=e.clientX;t.y=e.clientY;}
  }
  function end(e){const p=pointers.get(e.pointerId);pointers.delete(e.pointerId);if(!p)return;if(p.kind==='break')held=0;if(p.kind==='pad'){state.dx=state.dz=0;$('pad').firstElementChild.style.transform='';}}
  for(const id of ['view','pad','jump','down','break','put']){
    const el=$(id);
    el.onpointerdown=safe(e=>{
      if(!active())return;e.preventDefault();el.setPointerCapture(e.pointerId);
      if(id==='view' && e.pointerType==='mouse' && document.pointerLockElement){change(e.button===2);return;}
      pointers.set(e.pointerId,{kind:id,x:e.clientX,y:e.clientY});point(e);
      if(id==='break'){change(false);held=performance.now()+400;}
      if(id==='put'||(id==='view' && e.button===2))change(true);
    });
    el.onpointermove=point;el.onpointercancel=el.onlostpointercapture=el.onpointerup=end;
  }
  canvas.oncontextmenu=e=>e.preventDefault();canvas.ondblclick=()=>{if(active())canvas.requestPointerLock?.();};
  document.onmousemove=e=>{if(active() && document.pointerLockElement===canvas)look(e.movementX,e.movementY);};
  window.onkeydown=safe(e=>{
    if(e.code==='Escape'){if(!overlay.hidden)close();else if(room)pause();return;}
    if(!active() || e.repeat)return;if(e.code==='Space')e.preventDefault();state.keys.add(e.code);
    if(/^Digit[0-9]$/.test(e.code))select((Number(e.code.slice(5))+9)%10);
    if(e.code==='KeyE')bag();if(e.code==='KeyT'){e.preventDefault();talk();}if(e.code==='F8'){e.preventDefault();return editor();}
    if(e.code==='KeyF'&&room.world.gameMode==='creative')flying=!flying;
    if(e.code==='KeyQ')change(false);if(e.code==='KeyR')change(true);
  });
  window.onkeyup=e=>state.keys.delete(e.code);window.onblur=reset;
  function background(){reset();if(room && maySave)room.save().catch(problem);}
  L.background=background;
  L.back=()=>{if(opening)return true;if(!overlay.hidden){close();return true;}if(room){pause();return true;}return false;};
  window.addEventListener('pagehide',background);document.addEventListener('visibilitychange',()=>{if(document.hidden)background();});
  canvas.addEventListener('webglcontextlost',e=>{e.preventDefault();if(room){pause();background();notice('Graphics reset. Restoring…',true);}});
  canvas.addEventListener('webglcontextrestored',safe(()=>{if(room){view?.release();view=L.renderer(canvas,atlas,art.faces,room);notice('Graphics restored');}}));
  click('card',card);
  click('runblock',async()=>{
    const current=room, hit=room.aim();
    if(room.game || hit?.id!==1510)return;
    const [x,y,z]=hit.cell;
    const doc=await engine.codeApi.getCodeBlock({worldId:room.world.worldId,x,y,z});
    if(room!==current || !active() || room.get(x,y,z)!==1510)return;
    if(!doc.ok)throw Error(doc.error);
    if(!doc.code.trim() || doc.code.trim()==='// Code Block')return editor(hit.cell);
    blockCode.run(doc.code,hit.cell);
  });
  click('close',close);click('menu',pause);click('code',()=>editor());click('bag',()=>bag());click('talk',talk);
  $('legacy').hidden=!!L.pack;$('recent').disabled=true;
  try{
    const read=async path=>{if(L.pack)return L.pack[path];const resp=await fetch(path);if(!resp.ok)throw Error(path+': '+resp.status);return resp.json();};
    const [a,m,protocolMap]=await Promise.all([read('art.json'),read('../bloxd_world_meta.json'),read('../bloxd_protocol_map.json')]);art=a;meta=m;stacks=Object.fromEntries(Object.values(meta.items).map(([name,count])=>[name,Math.min(999,Math.max(1,count||999))]));
    atlas=new Image();atlas.src=L.pack?.['tiles.png']||'tiles.png';await atlas.decode();
    let persistence=E.createPersistenceStore();
    try {
      if(!window.indexedDB)throw Error('Browser storage unavailable');
      await persistence.get('local26:storage-probe');
    } catch {
      temporary=true;
      const cache=new Map();
      persistence={async get(k){return cache.get(k);},async set(k,v){cache.set(k,JSON.parse(JSON.stringify(v)));return true;}};
      $('recent').textContent='Temporary session';
      $('loading').textContent='Local storage is unavailable in this browser. This page will not overwrite or save any worlds.';
    }
    engine=await E.createLocalBloxdEngine({worldMeta:meta,protocolMap,persistence,nativeBridge:temporary?false:window.FableLocalNative,onSaveError:msg=>notice('Save failed: '+msg,true)});
    $('nickname').value=engine.getPlayerName();
    for(const mode of L.modes){const b=button($('tiles'),'',()=>choose(mode));const img=element('img',b);img.alt='';img.src=L.pack?.[mode+'.jpg']||mode+'.jpg';element('span',b,art.modes[mode]);}
    $('loading').hidden=!temporary;$('recent').disabled=temporary;
    click('recent',()=>{show('Saved worlds');const list=remember();if(!list.length)element('p',pane,'No worlds in this browser yet.');for(const v of list)button(pane,art.modes[v.mode]+' / '+v.name,()=>start(v.mode,v.name));});
  }catch(e){$('loading').textContent='Could not load the local engine: '+e.message;problem(e);}
})(window.Local26,window.FableLocalBloxdEngine);
