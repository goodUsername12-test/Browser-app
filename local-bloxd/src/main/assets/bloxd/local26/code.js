'use strict';
(function(L){
  // Only explicitly run user-written code. The worker has no page DOM or Android bridge.
  function workerMain(){
    const send=postMessage.bind(self);
    let state, actions, handlers, stacks;
    const add=(kind,...args)=>{if(actions.length>=128)throw Error('128 changes per event maximum');actions.push([kind,...args]);};
    const selfOnly=id=>{if(String(id)!==state.id)throw Error('Unknown local player');};
    const text=m=>String(m).slice(0,512);
    function slot(id,i){
      selfOnly(id);
      const item=state.inventory[i];
      return item?JSON.parse(JSON.stringify(item)):null;
    }
    function amount(id,name){
      selfOnly(id);return state.inventory.reduce((sum,x)=>sum+(x?.name===name?x.amount:0),0);
    }
    function quantity(n){if(!Number.isInteger(n)||n<1||n>999)throw Error('Expected a quantity from 1 to 999');}
    const api=Object.freeze({
      getPlayerIds:()=>[state.id],getPosition:id=>{selfOnly(id);return state.pos.slice();},
      getPlayerId:name=>name===state.name?state.id:null,
      getVelocity:id=>{selfOnly(id);return state.velocity.slice();},
      getHealth:id=>{selfOnly(id);return state.health;},getEntityName:id=>{selfOnly(id);return state.name;},
      setHealth:(id,value)=>{
        selfOnly(id);if(!Number.isFinite(value)||value<0||value>100)return false;
        state.health=value;add('health',value);return true;
      },
      getItemSlot:slot,getHeldItem:id=>slot(id,state.selected),getInventoryItemAmount:amount,
      hasItem:(id,name)=>amount(id,name)>0,
      getSelectedInventorySlotI:id=>{selfOnly(id);return state.selected;},
      setSelectedInventorySlotI:(id,i)=>{
        selfOnly(id);if(!Number.isInteger(i)||i<0||i>9)throw Error('Expected hotbar slot 0 to 9');
        state.selected=i;add('slot',i);
      },
      removeItemName:(id,name,n=1)=>{
        selfOnly(id);quantity(n);if(amount(id,name)<n)return false;
        add('take',text(name),n);
        for(let i=0;i<state.inventory.length && n;i++){
          const v=state.inventory[i];if(v?.name!==name)continue;
          const take=Math.min(n,v.amount);v.amount-=take;n-=take;
          if(!v.amount)state.inventory[i]=null;
        }
        return true;
      },
      getBlock:(x,y,z)=>state.blocks[(Array.isArray(x)?x:[x,y,z]).join()]??'Unloaded',
      setBlock:(x,y,z,name)=>{
        if(Array.isArray(x)){name=y;[x,y,z]=x;}
        add('block',x,y,z,text(name));state.blocks[[x,y,z].join()]=text(name);
      },
      setBlockRect:(a,b,name)=>{
        if(!Array.isArray(a)||!Array.isArray(b)||a.length!==3||b.length!==3||![...a,...b].every(Number.isSafeInteger))throw Error('Expected two block positions');
        const lo=a.map((x,i)=>Math.min(x,b[i])),hi=a.map((x,i)=>Math.max(x,b[i]));
        if(hi.reduce((n,h,i)=>n*(h-lo[i]+1),1)>128)throw Error('Region too large');
        for(let x=lo[0];x<=hi[0];x++)for(let y=lo[1];y<=hi[1];y++)for(let z=lo[2];z<=hi[2];z++)api.setBlock(x,y,z,name);
      },
      setPosition:(id,x,y,z)=>{selfOnly(id);if(Array.isArray(x))[x,y,z]=x;state.pos=[x,y,z];add('position',x,y,z);},
      giveItem:(id,name,n=1)=>{
        selfOnly(id);quantity(n);
        if(!state.inventory || !state.stacks){add('give',text(name),n);return n;}
        const max=Object.prototype.hasOwnProperty.call(state.stacks,name)?state.stacks[name]:0;
        if(!max)throw Error('Unknown item: '+text(name));
        let left=n;
        for(const item of state.inventory){
          if(item?.name!==name||item.amount>=max)continue;
          const count=Math.min(left,max-item.amount);item.amount+=count;left-=count;if(!left)break;
        }
        for(let i=0;i<state.inventory.length && left;i++)if(!state.inventory[i]){
          const count=Math.min(max,left);state.inventory[i]={name,amount:count,attributes:{customAttributes:{}}};left-=count;
        }
        if(n-left)add('give',text(name),n-left);return n-left;
      },
      sendMessage:(id,m)=>{selfOnly(id);add('message',text(m));},
      broadcastMessage:m=>add('message',text(m)),log:(...args)=>add('message',text(args.join(' ')))
    });
    self.onmessage=({data})=>{
      state=data.state;actions=[];if(state.stacks)stacks=state.stacks;state.stacks=stacks;
      try{
        if(!handlers) handlers=program(api,state.id,state.origin);
        let value;
        if(data.event==='boot'){
          if(state.lobby && typeof handlers.onPlayerJoin==='function')handlers.onPlayerJoin(state.id);
        }else if(typeof handlers[data.event]==='function')value=handlers[data.event](...data.args);
        const result=typeof value==='string'?text(value):value===false||value===null?value:
          Array.isArray(value)&&value.length===3&&value.every(Number.isFinite)?value:undefined;
        send({actions,result,events:Object.keys(handlers).filter(k=>typeof handlers[k]==='function')});
      }catch(err){send({error:text(err.message||err)});}
    };
  }
  function source(code){
    if(typeof code!=='string'||code.length>64000)throw Error('Maximum script size: 64,000 characters');
    return `function program(api,myId,thisPos){\nvar onPlayerJoin,onPlayerChat,onPlayerChangeBlock,onPlayerJump,onBlockStand,onPlayerClick,tick;\n${code}\n;return {onPlayerJoin,onPlayerChat,onPlayerChangeBlock,onPlayerJump,onBlockStand,onPlayerClick,tick};\n}\n(${workerMain.toString()})();`;
  }
  function runner(r, report, stacks){
    let worker=null,timer=0,busy=false,events=[],pending=[],point=null,reply=null;
    function stop(){
      clearTimeout(timer);worker?.terminate();worker=null;busy=false;events=[];
      const waiting=pending;pending=[];const current=reply;reply=null;
      if(current)current(false);
      for(const task of waiting)if(task.done)task.done(false);
    }
    function fail(message){stop();report('Script stopped: '+message);}
    function state(event,args){
      const p=r.player,pos=[p.x,p.y,p.z],origin=point||pos.map(Math.floor),blocks={};
      for(let x=origin[0]-4;x<=origin[0]+4;x++)for(let y=origin[1]-4;y<=origin[1]+4;y++)for(let z=origin[2]-4;z<=origin[2]+4;z++){
        const id=r.get(x,y,z);blocks[[x,y,z].join()]=id?r.resolveItemInfo(id)?.name||'Unloaded':'Air';
      }
      if(event==='onPlayerChangeBlock')blocks[args.slice(1,4).join()]=args[4];
      return {id:p.eId,pos,name:p.playerName,health:p.health,origin,lobby:!point,blocks,
        selected:p.selectedSlot,inventory:p.inventory,velocity:[p.vx,p.vy,p.vz],stacks:event==='boot'?stacks:undefined};
    }
    function notify(event,...args){dispatch(event,args,null);}
    function dispatch(event,args,done){
      if(!worker || (event!=='boot' && !events.includes(event) && !(busy && !events.length))){if(done)done(true);return;}
      if(busy){
        if(pending.length<8 && (event!=='tick'||pending.filter(e=>e.event==='tick').length<3))pending.push({event,args,done});
        else if(done)done(false);
        return;
      }
      busy=true;reply=done;
      timer=setTimeout(()=>fail('Time limit exceeded'),event==='boot'?2000:500);
      worker.postMessage({event,args,state:state(event,args)});
    }
    function accept(data){
      if(data.error)throw Error(String(data.error));
      if(!Array.isArray(data.actions)||data.actions.length>128||!Array.isArray(data.events))throw Error('Bad worker reply');
      const edits=data.actions.map(action=>{
        if(!Array.isArray(action))throw Error('Invalid action');
        const [key,x,y,z,name]=action;
        if(key==='message' && typeof x==='string') return ()=>r.message(x);
        if(key==='give' && typeof x==='string' && r.resolveItemInfo(x) && Number.isInteger(y) && y>0 && y<=999)return ()=>r.grant(x,y);
        if(key==='health' && Number.isFinite(x) && x>=0 && x<=100)return ()=>r.setHealth(x);
        if(key==='slot' && Number.isInteger(x) && x>=0 && x<=9)return ()=>r.select(x);
        if(key==='take' && typeof x==='string' && r.resolveItemInfo(x) && Number.isInteger(y) && y>0 && y<=999)return ()=>{if(!r.take(x,y))throw Error('Inventory changed');};
        if(key==='position' && [x,y,z].every(Number.isFinite))return ()=>{if(!r.moveTo(x,y,z))throw Error('Invalid position');};
        if(key==='block' && [x,y,z].every(Number.isInteger) && Math.max(Math.abs(x),Math.abs(z))<=32768 && y>=-64 && y<=256){
          const item=r.resolveItemInfo(name);
          if(name==='Air')return ()=>r.edit(x,y,z,0);
          if(item && item.typeFlag===1 && item.id>1)return ()=>r.edit(x,y,z,item.id);
        }
        throw Error('Unknown item, invalid coordinates or unsupported action: '+key);
      });
      for(const apply of edits)apply();
      events=data.events.slice(0,10);
    }
    function run(code,where){
      stop();point=where;
      const url=URL.createObjectURL(new Blob([source(code)],{type:'application/javascript'}));
      try{worker=new Worker(url);}finally{URL.revokeObjectURL(url);}
      const current=worker;
      worker.onerror=e=>{if(worker===current)fail(e.message||'Compiler error');};
      let first=true;
      worker.onmessage=({data})=>{
        if(current!==worker || !busy)return;
        clearTimeout(timer);busy=false;
        try{
          accept(data);
          if(first){report('Code ran. '+(point?'Block executed.':'Active callbacks: '+(events.join(', ')||'none')));first=false;}
          const done=reply;reply=null;
          if(done)done(true,data.result);
          if(point || !events.length)stop();
          else if(pending.length){const task=pending.shift();dispatch(task.event,task.args,task.done);}
        }catch(e){fail(e.message);}
      };
      notify('boot');
    }
    return {run,notify,stop,request:dispatch};
  }
  Object.assign(L,{runner,source});
})(globalThis.Local26);
