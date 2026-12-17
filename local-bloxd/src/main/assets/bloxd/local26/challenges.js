'use strict';
(function(L){
  // Single-player rules. Map and round state stay separate: only edits and progress are saved.
  const rules={
    bedwars_solo:'Mine the red bed, then tag the rival three times. If your blue bed is lost, your next fall ends the round.',
    skywars:'Cross the islands. Aim at a rival and tap Mine to tag it. Clear all three without falling.',
    duels:'Tag the moving rival five times with Mine before it tags you five times. Stay in the ring.',
    bridge:'Run across the bridge to the red goal three times before the rival scores three. A tag sends it back.',
    greenville_spleefMM:'Mine the snow out from under the rival. Stay on the platform while it removes tiles.',
    bingo:'Mine blocks to complete a row, column or diagonal. Find your nine targets under Card.',
    eviltower:'Climb the spiral to the gold platform in three minutes. Lime landings save checkpoints.',
    naturalDisaster:'Survive six waves. Leave the yellow tiles before the floor falls away.',
    simonSays:'Follow only instructions that begin with Simon says. Reach five correct answers. Three mistakes end the round.'
  };
  const colors=[[87,'Blue'],[96,'Red'],[91,'Lime'],[99,'Yellow']];
  const lines=[[0,1,2],[3,4,5],[6,7,8],[0,3,6],[1,4,7],[2,5,8],[0,4,8],[2,4,6]];
  const freezeAt=mode=>mode==='bingo'?180:mode==='eviltower'?180:mode==='simonSays'?90:120;
  function tower(i){
    const ring=[[16,16],[16,13],[16,10],[16,7],[13,7],[10,7],[7,7],[7,10],[7,13],[7,16],[10,16],[13,16]];
    const [x,z]=ring[i%12];return [x,i-4,z];
  }
  function hazard(x,z,wave){
    return ((Math.floor((x-8)/3)*3+Math.floor((z-8)/3)*7+wave*2)%5)<2;
  }
  function build(w,put,rnd){
    const mode=w.modeRaw;
    const floor=(x,z,rx,rz,id,y=-4)=>{
      for(let a=x-rx;a<=x+rx;a++)for(let b=z-rz;b<=z+rz;b++)put(a,y,b,id);
    };
    const bot=(x,z,hp=3)=>({x:x+.5,y:-3,z:z+.5,hp,delay:0,contact:0});
    const data={time:0,score:0,other:0,phase:'playing',cooldown:0,opponents:[],best:null,round:1};
    if(mode==='eviltower'){
      for(let i=0;i<=36;i++){
        const [x,y,z]=tower(i);floor(x,z,1,1,i===36?48:i%6===0?91:(i%2?87:15),y);
      }
      for(let y=-5;y<33;y++)floor(11,11,1,1,128,y);
    }else if(mode==='simonSays'){
      floor(16,16,6,6,31);
      [[13,13],[19,13],[13,19],[19,19]].forEach(([x,z],i)=>floor(x,z,2,2,colors[i][0]));
      data.orders=Array.from({length:7},(_,i)=>[Math.floor(rnd()*4),i===0||rnd()>.33]);
    }else if(mode==='greenville_spleefMM'){
      floor(16,11,7,7,8);data.opponents=[bot(16,6,1)];data.nextHole=1.8;
    }else if(mode==='naturalDisaster'){
      floor(16,12,8,8,31);data.wave=0;data.warning=false;
    }else if(mode==='duels'){
      floor(16,12,6,6,128);floor(16,12,5,5,31);data.opponents=[bot(16,8,5)];
    }else if(mode==='bingo'){
      floor(16,12,8,8,4);floor(16,12,8,8,147,-5);
      const blocks=[2,5,9,15,28,40,41,42,45,48,87,96,91,128,6,7];
      for(let i=blocks.length-1;i>0;i--){const j=Math.floor(rnd()*(i+1));[blocks[i],blocks[j]]=[blocks[j],blocks[i]];}
      data.card=blocks.slice(0,9);data.marked=[];
      for(let i=0;i<16;i++)put(10+4*(i%4),-3,6+4*Math.floor(i/4),blocks[i]);
    }else if(mode==='skywars'){
      const islands=[[16,16],[8,8],[24,8],[16,0],[16,8]];
      for(const [i,[x,z]] of islands.entries()){
        floor(x,z,2,2,i===0?62:i===4?48:65);floor(x,z,1,1,28,-5);
        if(i>0 && i<4)data.opponents.push(bot(x,z));
      }
      for(let i=-6;i<=6;i++){floor(16,8+i,0,0,15);floor(16+i,8,0,0,15);}
    }else{
      const bed=mode==='bedwars_solo';
      floor(16,16,3,3,62);floor(16,0,3,3,65);floor(16,8,1,4,15);
      if(bed){put(16,-3,18,424);put(16,-3,-2,448);data.red=true;data.blue=true;}
      else {floor(16,0,2,1,96);floor(16,16,2,1,87);}
      data.opponents=[bot(16,2)];
    }
    if(!w.scenario.round)w.scenario.round=data;
  }
  function round(r,spawn){
    const p=r.player,m=r.world.modeRaw,q=r.world.scenario.round;
    const game=()=>q.phase==='playing';
    function finish(won,why){
      if(!game())return;
      q.phase=won?'won':'lost';q.summary=why;
      if(won && (q.best==null||q.time<q.best))q.best=q.time;
      r.message((won?'Won: ':'Lost: ')+why);
    }
    function resetBot(b,x=16,z=2){Object.assign(b,{x:x+.5,y:-3,z:z+.5,hp:3,delay:1.1,contact:0});}
    function hit(b){
      if(!game()||!q.opponents.includes(b)||b.delay>0||q.cooldown>0||m==='greenville_spleefMM')return;
      q.cooldown=.32;
      if(m==='duels'){
        q.score++;resetBot(b,q.score%2?12:20,9);if(q.score>=5)finish(true,'Five tags');return;
      }
      if(m==='bridge'){resetBot(b);return;}
      if(--b.hp>0)return;
      if(m==='bedwars_solo'&&q.red){resetBot(b);r.message('Mine the red bed to stop respawns.');return;}
      q.opponents.splice(q.opponents.indexOf(b),1);q.score++;
      if(!q.opponents.length)finish(true,'No rivals left');
    }
    function allow(id,place){
      if(!game())return false;
      if(m==='bedwars_solo')return place || id!==424;
      if(m==='skywars')return true;
      if(m==='bridge')return place || [2,9,15,62,65].includes(id);
      if(m==='bingo')return !place && id!==4 && id!==147;
      return m==='greenville_spleefMM' && !place && id===8;
    }
    function mined(id,cell){
      if(m==='bedwars_solo' && id===448 && cell.join()==='16,-3,-2')q.red=false;
      if(m==='bingo' && q.card.includes(id) && !q.marked.includes(id)){
        q.marked.push(id);q.score=q.marked.length;
        if(lines.some(line=>line.every(i=>q.marked.includes(q.card[i]))))finish(true,'Bingo!');
      }
    }
    function fall(){
      if(!game())return;
      if(m==='eviltower'||m==='bridge'||(m==='bedwars_solo'&&q.blue)){spawn();return;}
      finish(false,'Fell from the arena');
    }
    function wave(falling){
      for(let x=8;x<=24;x++)for(let z=4;z<=20;z++){
        if(hazard(x,z,q.wave))r.edit(x,-4,z,falling?0:99);
        else if(!falling && r.get(x,-4,z)!==31)r.edit(x,-4,z,31);
      }
    }
    function walk(b,dx,dz,speed,dt){
      const d=Math.hypot(dx,dz);if(d<.05)return;
      const step=Math.min(speed*dt,d)/d;
      const x=b.x+dx*step,z=b.z+dz*step;
      if(r.get(x,-4,z) && !r.get(x,-3,z)){b.x=x;b.z=z;}
    }
    function update(dt){
      if(!game())return;
      q.time+=dt;q.cooldown=Math.max(0,q.cooldown-dt);
      if(q.time>=freezeAt(m))return finish(false,'Time expired');
      if(!p.isAlive)return finish(false,'Out of health');
      if(p.y<-7)return fall();
      const x=Math.floor(p.x),z=Math.floor(p.z);
      if(m==='eviltower'){
        const i=Math.round(p.y+3);
        if(p.onGround && i>q.score && i<=36 && i%6===0){
          const [a,,b]=tower(i);
          if(Math.abs(x-a)<=1 && Math.abs(z-b)<=1){q.score=i;if(i===36)finish(true,'Reached the roof');}
        }return;
      }
      if(m==='naturalDisaster'){
        const t=q.time-5*q.wave;
        if(t>=1 && !q.warning){q.warning=true;wave(false);}
        if(t>=3.6 && q.warning===true){q.warning='fall';wave(true);}
        if(t>=5){q.wave++;q.score++;q.warning=false;if(q.wave===6)finish(true,'Survived all six waves');}return;
      }
      if(m==='simonSays'){
        if(q.time>=(q.score+q.other+1)*6){
          const [c,follow]=q.orders[q.score+q.other];
          if((p.onGround && r.get(x,-4,z)===colors[c][0])===follow)q.score++;else q.other++;
          if(q.score>=5)finish(true,'Five correct answers');else if(q.other>=3)finish(false,'Three mistakes');
        }return;
      }
      if(m==='bridge' && p.onGround && r.get(x,-4,z)===96){
        q.score++;if(q.score===3)return finish(true,'Three goals');spawn();resetBot(q.opponents[0]);return;
      }
      for(const b of q.opponents){
        b.contact=Math.max(0,b.contact-dt);
        b.delay=Math.max(0,b.delay-dt);if(b.delay>0)continue;
        const dx=p.x-b.x,dz=p.z-b.z,dist=Math.hypot(dx,dz);
        if(m==='greenville_spleefMM'){
          if(!r.get(b.x,-4,b.z))return finish(true,'Rival dropped');
          if(q.time>=q.nextHole){
            const xx=Math.floor(p.x),zz=Math.floor(p.z);
            if(r.get(xx,-4,zz)===8)r.edit(xx,-4,zz,0);q.nextHole=q.time+1.2;
          }
          if(dist>2.1)walk(b,dx,dz,2.45,dt);continue;
        }
        if(!r.get(b.x,-4,b.z)){
          if(m==='skywars'){b.hp=1;hit(b);return;}
          if(m==='bedwars_solo'&&!q.red)return finish(true,'Rival fell');
          resetBot(b);continue;
        }
        if(m==='bridge'||(m==='bedwars_solo' && q.blue)){
          walk(b,16.5-b.x,(m==='bridge'?16.5:17.5)-b.z,m==='bridge'?3:1.5,dt);
          if(m==='bridge' && b.z>=15){q.other++;resetBot(b);if(q.other>=3)finish(false,'Rival scored three');}
          if(m==='bedwars_solo' && b.z>=17){q.blue=false;r.edit(16,-3,18,0);r.message('Your bed was lost.');}
        }else if(dist>1.05){
          if(m==='skywars' && Math.abs(b.x-16.5)>1.5 && Math.abs(p.z-8.5)>2 && Math.abs(dx)>2){
            const aligned=Math.abs(b.z-8.5)<.2;
            walk(b,aligned?16.5-b.x:0,8.5-b.z,1.8,dt);
          }else walk(b,dx,dz,m==='duels'?3:1.8,dt);
        }
        if(dist<1.25 && Math.abs(b.y-p.y)<1.3 && b.contact<=0){
          if(m==='duels'){q.other++;resetBot(b,16,8);if(q.other>=5)finish(false,'Rival tagged you five times');}
          else if(m==='bridge'){spawn();b.delay=1;}
          else{b.contact=1.25;r.engine.applyDamage(r.world,p,15);if(!p.isAlive){if(m==='bedwars_solo'&&q.blue)spawn();else finish(false,'Out of health');}}
        }
      }
    }
    function status(){
      if(!game())return q.phase.toUpperCase()+': '+q.summary;
      let text='';
      if(m==='bedwars_solo')text=`Beds: Blue ${q.blue?'✓':'×'} · Red ${q.red?'✓':'×'}`;
      if(m==='skywars')text=`Rivals: ${q.opponents.length}`;
      if(m==='duels'||m==='bridge')text=`Blue ${q.score} : ${q.other} Red`;
      if(m==='eviltower')text=`Tower ${q.score}/36`;
      if(m==='naturalDisaster')text=`Wave ${q.wave+1}/6 · ${q.warning?'Avoid gaps and yellow':'Get ready'}`;
      if(m==='bingo')text=`Card ${q.score}/9 · make a line`;
      if(m==='greenville_spleefMM')text='Mine snow · keep moving';
      if(m==='simonSays'){
        const [i,follow]=q.orders[q.score+q.other];
        return `${follow?'Simon says: ':''}Stand on ${colors[i][1]} · ${Math.ceil(6-q.time%6)}s · ${q.score}/5`;
      }
      return text+' · '+Math.ceil(freezeAt(m)-q.time)+'s';
    }
    return {q,hit,allow,mined,fall,update,status,spawnPosition:()=>m==='eviltower'?tower(q.score):[16,-4,16]};
  }
  L.challenge={rules,build,round};
})(globalThis.Local26);
