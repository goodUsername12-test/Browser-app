'use strict';
(function (L) {
  const E = globalThis.FableLocalBloxdEngine;
  const clamp = (n, a, b) => Math.max(a, Math.min(b, n));
  const modes = ['classic','classic_survival','classic_creative','classic_creativeFlat','classic_worlds','plots','oneBlock','skyblock','classic_skyGrid','parkour','classic_survivalDayNight',...Object.keys(L.challenge.rules)];
  function random(seed) {
    let a = seed >>> 0;
    return () => { a = (Math.imul(a,1664525) + 1013904223) >>> 0; return a / 4294967296; };
  }
  function createMap(w) {
    const state = w.scenario;
    if (state.initialized) return;
    const changes = w.overrides;
    w.overrides = new Map();
    const rnd = random(w.seedU32);
    const put = (x,y,z,id) => w.overrides.set([x,y,z].join(','), id);
    function tree(x,y,z) {
      for (let dx=-2; dx<=2; dx++) for(let dz=-2; dz<=2; dz++) for(let h=3; h<=5; h++) {
        if (dx*dx+dz*dz+(h-3)**2 <= 6) put(x+dx,y+h,z+dz,102);
      }
      for (let h=0;h<4;h++) put(x,y+h,z,9);
    }
    const m = w.modeRaw;
    if (Object.hasOwn(L.challenge.rules,m)) L.challenge.build(w,put,rnd);
    else if (m === 'skyblock') {
      for(let x=-4;x<=4;x++) for(let z=-4;z<=4;z++) for(let y=0;y<4;y++) {
        if (x*x+z*z <= 18-5*y) put(16+x,-4-y,16+z,y===0?4:y===3?28:2);
      }
      tree(18,-3,16);
      for (let i=1;i<=5;i++) for(let dx=-1;dx<=1;dx++) for(let dz=-1;dz<=1;dz++) put(16+dx,-4,16-11*i+dz,[28,41,9,45,48][i-1]);
    } else if(m==='classic_skyGrid') {
      const palette=[2,4,5,9,15,28,40,41,42,45,102,128];
      for(let x=-8;x<=40;x+=4) for(let y=-20;y<=8;y+=4) for(let z=-8;z<=40;z+=4) put(x,y,z,palette[Math.floor(rnd()*palette.length)]);
      put(16,-4,16,4);
    } else if(m==='parkour') {
      state.course = []; state.checkpoint = [0,5,10,15,20].includes(state.checkpoint) ? state.checkpoint : 0;
      let x=16;
      for (let i=0;i<21;i++) {
        if(i) x+=rnd()<.5?-1:1;
        const y=-4+Math.floor(i/4), z=16-4*i;
        state.course.push([x,y,z]);
        for(let a=-1;a<=1;a++) for(let b=0;b<2;b++) put(x+a,y,z+b,i===20?48:i%5===0?91:87);
      }
    } else if (m==='plots') {
      for (let x=-32;x<=64;x++) for(let z=-32;z<=64;z++) if (x%32===0 || z%32===0) put(x,-4,z,31);
    } else if (w.terrainModeId===0) {
      for(let x=-40;x<72;x+=8) for(let z=-40;z<72;z+=8) {
        const a=x+Math.floor(rnd()*6), b=z+Math.floor(rnd()*6), y=E.surfaceHeightAt(a,b,w.seedU32,0);
        if (y>=-6 && Math.hypot(a-16,b-16)>6 && rnd()<.52) tree(a,y+1,b);
      }
    }
    w.generated = new Map(w.overrides);
    for (const [k,v] of changes) w.overrides.set(k,v);
    state.initialized=true;
  }
  // Amanatides-Woo traversal. Y is up. Yaw 0 faces -Z. Angles are radians.
  function direction(yaw,pitch) { return [Math.sin(yaw)*Math.cos(pitch),Math.sin(pitch),-Math.cos(yaw)*Math.cos(pitch)]; }
  function ray(get, origin, d, range=6) {
    const cell=origin.map(Math.floor), step=d.map(Math.sign), dt=d.map(v=>v===0?Infinity:Math.abs(1/v));
    const t=d.map((v,i)=>v===0?Infinity:(cell[i]+(v>0?1:0)-origin[i])/v);
    let previous=null, distance=0;
    for (let count=0; count<64 && distance<=range; count++) {
      const id=get(...cell);
      if (id) return { id, cell, previous, distance };
      const axis=t[0]<=t[1] && t[0]<=t[2]?0:(t[1]<=t[2]?1:2);
      distance=t[axis]; previous=cell.slice(); cell[axis]+=step[axis]; t[axis]+=dt[axis];
    }
    return null;
  }
  async function open(engine,mode,rawName,seed) {
    if (!modes.includes(mode)) throw new Error('Unavailable mode');
    const name=String(rawName).trim().normalize('NFC');
    if (!name || Array.from(name).length>40) throw new Error('Choose a world name of 1 to 40 characters');
    const key='local26:'+mode+':'+name;
    const world=await engine.getOrCreateWorld(key,mode,String(seed||'').trim().slice(0,80)||key);
    if (world.sessions.size || world.modeRaw!==mode) throw new Error('World is busy or mode differs');
    const fresh=!world.savedPlayer;
    if (Object.hasOwn(L.challenge.rules, mode)) world.terrainModeId=2;
    createMap(world);
    const socket=new engine.LocalWebSocket(`wss://game-server-local1.bloxd.io/game_room_${mode}__${encodeURIComponent(key)}?sessionId=local26`);
    await new Promise((resolve,reject)=>{
      const timer=setTimeout(()=>fail(new Error('Room join timed out')),8000);
      function fail(e) { clearTimeout(timer);socket.close();reject(e); }
      socket.onerror=e=>fail(e.error||new Error('Local room could not open'));
      socket.onmessage=e=>{
        try {
          if(engine.decodeServerFrame(e.data).kind!=='JOIN_ROOM') return;
          socket.onmessage=null;
          socket.send(Uint8Array.of(engine.PROTOCOL.JOIN_ROOM));
          clearTimeout(timer); resolve();
        } catch (err) {fail(err);}
      };
    });
    const r=engine.localSession(socket), p=r.player;
    const get=(x,y,z)=>engine.getWorldBlock(world,x,y,z);
    const course=world.scenario.course;
    const state=world.scenario;
    const rnd=random(world.seedU32);
    const game=state.round ? L.challenge.round({world,player:p,engine,get,...r},spawn) : null;
    const mobs=game ? game.q.opponents : [];
    let elapsed=0, spawnTime=3, hurtCooldown=0, fallTop=p.y;
    function spawn() {
      const [x,y,z]=game ? game.spawnPosition() : course?course[state.checkpoint]:[16,-4,16];
      if(!p.isAlive) r.act('Ki');
      for(let i=0;i<60;i++) if(r.moveTo(x+.5,y+1.01+i,z+.5)) {fallTop=p.y;return;}
      throw new Error('No open spawn found');
    }
    function step(dt, controls) {
      dt=clamp(dt,.001,.04);elapsed+=dt;
      if (mode==='classic_survivalDayNight') world.worldTime=(world.worldTime+dt*100)%24000;
      if(game && game.q.phase!=='playing')return;
      if(!p.isAlive){if(game)game.update(dt);return;}
      const before=p.y;
      if (p.health < 100 && hurtCooldown < -4) {
        p.health=Math.min(100,p.health+5);hurtCooldown=-1;
      }
      engine.stepSessionPhysics(world,p,dt,controls);
      if(game){game.update(dt);return;}
      if(p.y < -40 || Math.abs(p.x)>32000 || Math.abs(p.z)>32000 || p.y>240) spawn();
      if(p.onGround || controls?.flying){
        if(p.onGround && !course && fallTop-p.y>4)engine.applyDamage(world,p,Math.min(100,Math.floor((fallTop-p.y-3)*5)));
        fallTop=p.y;
      }else fallTop=Math.max(fallTop,before,p.y);
      if(course && p.onGround){
        const i=course.findIndex(([x,y,z])=>Math.abs(p.x-x-.5)<1.6 && Math.abs(p.z-z-1)<1.1 && Math.abs(p.y-y-1)<.2);
        if(i>=0 && i%5===0 && i>state.checkpoint){
          state.checkpoint=i;r.message(i===20?'Course complete! '+elapsed.toFixed(1)+'s':'Checkpoint '+i+' / 20');
        }
      }
      hurtCooldown-=dt;
      const hostile=!world.peaceful && world.gameMode==='survival' && (mode==='classic_survival' || (mode==='classic_survivalDayNight' && world.worldTime>=13000 && world.worldTime<23000));
      if(!hostile){mobs.length=0;return;}
      spawnTime-=dt;
      if(spawnTime<=0 && mobs.length<5){
        const a=rnd()*Math.PI*2,x=p.x+Math.sin(a)*12,z=p.z-Math.cos(a)*12;
        mobs.push({x,y:E.surfaceHeightAt(Math.floor(x),Math.floor(z),world.seedU32,0)+1,z,hp:3});spawnTime=9;
      }
      for(let i=mobs.length-1;i>=0;i--){
        const m=mobs[i],dx=p.x-m.x,dz=p.z-m.z,dist=Math.hypot(dx,dz);
        if(dist>28 || m.y < -36){mobs.splice(i,1);continue;}
        if(dist>1.15){
          const x=m.x+dx/dist*1.45*dt, z=m.z+dz/dist*1.45*dt;
          if(!get(x,m.y,z)) {m.x=x;m.z=z;}
          else if(!get(x,m.y+1,z)){m.y++;m.x=x;m.z=z;}
        }
        if(!get(m.x,m.y-1,m.z))m.y=Math.max(Math.floor(m.y-.001),m.y-dt*7);
        if(dist<1.25 && Math.abs(m.y-p.y)<1.25 && hurtCooldown<=0){engine.applyDamage(world,p,10);hurtCooldown=1.25;}
      }
    }
    function aim(){
      const origin=[p.x,p.y+1.55,p.z], d=direction(p.yRotation,p.xRotation);
      let hit=ray(get,origin,d);
      for(const m of mobs){
        const v=[m.x-origin[0],m.y+.6-origin[1],m.z-origin[2]],along=v.reduce((sum,x,i)=>sum+x*d[i],0);
        if(along>0 && along<Math.min(4,hit?.distance??6) && Math.hypot(...v.map((x,i)=>x-along*d[i]))<.77) hit={mob:m,distance:along};
      }
      return hit;
    }
    function change(placing,hit=aim(),drop=null){
      if(!hit || !p.isAlive)return;
      if(game && hit.mob){if(!placing)game.hit(hit.mob);return;}
      if(game && !game.allow(hit.id,placing))return;
      if(hit.mob){if(!placing && --hit.mob.hp<=0){mobs.splice(mobs.indexOf(hit.mob),1);r.grant('Bread',1);}return;}
      if(course){r.message('This course is read-only.');return;}
      const bV=placing?hit.previous:hit.cell;
      if(!bV)return;
      const info=r.resolveItemInfo(p.inventory[p.selectedSlot]?.name);
      if(placing && (!info || info.typeFlag!==1 || info.id===1)){r.message('Select a block first.');return;}
      if(!placing && get(...bV)!==hit.id)return;
      r.act('Jf',{bV,jG:placing?info.id:0},drop);
      if(game && !placing && get(...bV)!==hit.id)game.mined(hit.id,bV);
      engine.collectNearbyDrops(world,p,3);
    }
    if(fresh) {
      p.xRotation=mode==='oneBlock' ? -1.54 : mode==='eviltower' ? .08 : (mode==='parkour'||game) ? -.24 : -.10;
      try {spawn();}catch(err){socket.close();throw err;}
    }
    return Object.assign(r,{get,step,spawn,aim,change,mobs,mode,name,engine,game});
  }
  Object.assign(L,{open,ray,clamp,direction,modes});
})(globalThis.Local26);
