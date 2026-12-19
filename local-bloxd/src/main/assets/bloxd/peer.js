(function(global){
  'use strict';
  const text=new TextEncoder(),decode=new TextDecoder();
  const frame=(type,data=new Uint8Array())=>{const out=new Uint8Array(1+data.length);out[0]=type;out.set(data,1);return out;};
  const bytes=b=>b instanceof ArrayBuffer?new Uint8Array(b):new Uint8Array(b.buffer,b.byteOffset,b.byteLength);
  const social=url=>/\/(?:social|social_room_[^/?]+)$/.test(new URL(url,'wss://bloxd.io/').pathname);
  function createRoom(engine,bridge){
    const Local=engine.LocalWebSocket;
    let current=null,visitor=null,remote=null,hosted=null,role='solo',online=false;
    function post(type,data){if(!online)return false;const b=frame(type,data);if(!bridge.transmit(b)){bridge.stop();return false;}return true;}
    function stop(){online=false;visitor?.close(1001,'Host left');visitor=null;remote?.end(1001,'Host disconnected');remote=null;hosted=null;if(role==='host')role='solo';}
    class Peer extends EventTarget {
      constructor(url,protocols){
        super();if(remote)throw Error('An invitation supports a single game room');remote=this;
        this.url=String(url);this.readyState=0;this.binaryType='arraybuffer';this.protocol=Array.isArray(protocols)?protocols[0]||'':protocols||'';this.extensions='';this.bufferedAmount=0;
        if(online)queueMicrotask(()=>this.start());else if(role==='guest')this.deadline=setTimeout(()=>this.end(1006,'No LAN connection'),12000);
      }
      start(){if(this.readyState!==0)return;clearTimeout(this.deadline);if(!post(1,text.encode(Array.from(engine.getPlayerName()).slice(0,64).join(''))))this.end(1006,'Unable to join');}
      emit(type,e){this.dispatchEvent(e);this['on'+type]?.call(this,e);}
      send(data){if(this.readyState!==1)throw Error('LAN socket not open');if(!ArrayBuffer.isView(data)&&!(data instanceof ArrayBuffer))throw Error('Expected binary room frame');post(2,bytes(data));}
      end(code,reason){if(this.readyState===3)return;clearTimeout(this.deadline);this.readyState=3;if(this===remote)remote=null;this.emit('close',new CloseEvent('close',{code,reason,wasClean:code===1000}));}
      close(){if(this.readyState!==3)post(3);this.end(1000,'Left room');}
    }
    function Socket(url,protocols){
      const address=new URL(url,'wss://bloxd.io/');
      const device=address.origin==='wss://rooms.local.invalid' && !address.username && !address.password;
      if(!device && (!/^wss?:$/.test(address.protocol)||!(address.hostname==='bloxd.io'||address.hostname.endsWith('.bloxd.io'))))throw Error('Only on-device game rooms are available');
      if(social(url))return new Local(url,protocols);
      if(role==='guest')return new Peer(url,protocols);
      const socket=new Local(url,protocols);current=socket;
      socket.addEventListener('close',()=>{if(current===socket)current=null;if(hosted===socket){stop();bridge.stop();}});return socket;
    }
    for(const [k,v] of Object.entries({CONNECTING:0,OPEN:1,CLOSING:2,CLOSED:3})){Socket[k]=v;Peer.prototype[k]=v;}
    Object.defineProperty(Socket,Symbol.hasInstance,{value:o=>o instanceof Local||o instanceof Peer});
    const canHost=()=>role!=='guest'&&!!current?._session?.joined&&current.readyState===1;
    function state(s){
      if(s==='closed'){stop();return;}
      if(s==='guest'){stop();role='guest';return;}
      if(s==='solo'){stop();role='solo';return;}
      if(s==='host'){if(!canHost()){bridge.stop();return;}role='host';hosted=current;return;}
      if(s==='connected'){online=true;if(role==='guest')remote?.start();}
    }
    function receive(data){
      if(!online||!data.length)return;
      const t=data[0],body=data.subarray(1);
      if(role==='host'){
        if(!hosted?._session?.joined||current!==hosted){bridge.stop();return;}
        if(t===1&&!visitor&&body.length<=256){
          // The guest only supplies a display name. Room selection belongs to the host.
          const id=hosted._session.roomId;
          const socket=visitor=new Local('wss://game-server-local1.bloxd.io/local01/'+id+'?sessionId=lan_peer');
          socket._deviceVisitor=Array.from(decode.decode(body)).slice(0,64).join('')||'Guest';
          socket.onopen=()=>post(4);
          socket.onmessage=e=>post(2,bytes(e.data));
          socket.onclose=()=>{if(visitor===socket){visitor=null;post(3);}};
        }else if(t===2&&visitor?.readyState===1&&body.length)visitor.send(body.slice().buffer);
        else if(t===3){visitor?.close();visitor=null;}
      }else if(role==='guest'&&remote){
        if(t===4&&remote.readyState===0){remote.readyState=1;remote.emit('open',new Event('open'));}
        if(t===2&&remote.readyState===1)remote.emit('message',new MessageEvent('message',{data:remote.binaryType==='blob'?new Blob([body]):body.slice().buffer}));
        if(t===3)remote.end(1000,'Room ended');
      }
    }
    async function save(){if(current?._session?.joined)await engine.localSession(current).save();}
    return {Socket,canHost,state,receive,save};
  }
  if(typeof module!=='undefined'&&module.exports){module.exports=createRoom;return;}
  global.installDeviceRoom=engine=>{
    const link=global.DeviceLink;
    const r=createRoom(engine,{transmit(b){let raw='';for(let i=0;i<b.length;i+=16384)raw+=String.fromCharCode(...b.subarray(i,i+16384));return !!link?.transmit(btoa(raw));},stop(){link?.stop();}});
    global.DeviceRoom=r;global.deviceReceive=s=>r.receive(Uint8Array.from(atob(s),c=>c.charCodeAt(0)));
    global.WebSocket=r.Socket;
    if(link?.isGuest()){r.state('guest');if(link.isConnected())r.state('connected');}
  };
})(globalThis);
