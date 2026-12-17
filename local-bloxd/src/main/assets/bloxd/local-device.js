// Prefer the supplied December Settings UI to the missing legacy alternative.
(() => {
  'use strict';
  const pref='bloxd-ab_p_pause_menu_v1';
  try{const v=localStorage.getItem(pref);if(v==null||!Number.isFinite(+v)||+v>=0.5||+v<0)localStorage.setItem(pref,'0.25');}catch(_){}
  const routes={player:'profile',account:'profile',profile:'profile',studio:'studio',billing:'store',store:'store',place:'published','custom-games':'published','shader-packs':'document',docs:'document','privacy-policy':'document','terms-of-service':'document'};
  const lookup=value=>{
    if(value==null)return null;
    let dest;try{dest=new URL(String(value),location.href)}catch(_){return 'unavailable'}
    if(dest.origin!==location.origin)return 'external';
    const part=dest.pathname.split('/')[1];
    if(['','index.html','game','play','worlds'].includes(part))return null;
    return Object.hasOwn(routes,part)?routes[part]:'unavailable';
  };
  let recent='',stamp=-Infinity,epoch=0;
  function open(action){const now=performance.now();if(action===recent&&now-stamp<350)return;stamp=now;recent=action;window.DeviceLink?.localAction?.(action);}
  const menu='.EverythingMenuShown,.EverythingMenuBody,.PauseMenuMain,[data-menu-tab]';
  function clicked(e){
    const t=e.target;if(!t?.closest)return;
    if(t.closest('.HomeHeader [aria-label="Settings"],.HomeHeader [aria-label="Menu"],.HomeHeader [data-icon="gear"],.HomeHeader .TopRightIcons > .TopRightIcon:first-child:not(.TopRightIconSearch)')){
      const mine=++epoch;
      function watch(n){if(epoch!==mine||document.querySelector(menu))return;if(n>18)open('settings');else setTimeout(()=>watch(n+1),175);}
      setTimeout(()=>watch(0),100);return;
    }
    if(e.type==='pointerup')return;
    const local=[['.PlayerNamePreview,.MinimalAccountButton,.AccountSettingsViewProfile','profile'],['.HomeHeader .LoginButton,.HomeHeader .LoginButtonContainer','login'],['.HomeLinkButtonStudio','studio'],['.HomeHeaderSocialButton,.PlayWithFriendsButtonWithQr,.PlayWithFriendsButtonCode','friends'],['.HomeHeaderStoreButton,.HomeHeaderClassicShop,.HomeHeaderRankButton','store']];
    const action=local.find(([q])=>t.closest(q))?.[1]||lookup(t.closest('a[href]')?.getAttribute('href'));
    if(action){e.preventDefault();e.stopImmediatePropagation();open(action);}
  }
  window.addEventListener('click',clicked,true);window.addEventListener('pointerup',clicked,true);
  for(const key of ['replaceState','pushState']){
    const fn=history[key];history[key]=function(data,title,url){const a=lookup(url);if(a){open(a);return;}return fn.apply(this,arguments)};
  }
  function check(){const action=lookup(location.href);if(action){history.replaceState(null,'','/');open(action);}}
  window.addEventListener('popstate',check,true);check();
  window.__localHeader={close(){++epoch;const el=document.querySelector('.EverythingMenuCloseButton,.EverythingMenuCloseButtonClickZone,.HomeSearchBackdrop');if(!el)return false;el.click();return true;}};
})();
(() => {
  'use strict';
  const native=window.FableLocalNative;
  if(!native)throw Error('Android local service unavailable');
  const name=native.getPlayerName();
  if(!name)throw Error('Local profile unavailable');
  localStorage.setItem('fable_local_player_name',name);
  localStorage.setItem('fable_player_name',name);
  const postHeader='X-Fable-Post-Id';
  function gameApi(url){const u=new URL(url,location.href);return (u.hostname==='bloxd.io'||u.hostname.endsWith('.bloxd.io'))&&/^\/(index\/|matchmake\/|bloxd-matchmake|social\/|persisted\/|code\/|worlds?\/)/.test(u.pathname);}
  function stage(body){
    let value=body;
    if(body instanceof ArrayBuffer||ArrayBuffer.isView(body)){
      const b=body instanceof ArrayBuffer?new Uint8Array(body):new Uint8Array(body.buffer,body.byteOffset,body.byteLength);
      if(b.length>4*1024*1024)throw RangeError('POST too large');
      if(b[0]===123||b[0]===91)value=new TextDecoder().decode(b);
      else{let raw='';for(let i=0;i<b.length;i+=16384)raw+=String.fromCharCode(...b.subarray(i,i+16384));value=btoa(raw);}
    }
    const tag=native.stagePostBody(String(value));if(!tag)throw Error('Cannot stage offline request');return tag;
  }
  const original=window.fetch.bind(window);
  window.fetch=async(input,init)=>{
    const target=input instanceof Request?input.url:String(input);
    if(!gameApi(target))return original(input,init);
    const req=new Request(input,init);
    if(req.method!=='POST'||!req.body)return original(req);
    const bytes=await req.clone().arrayBuffer();if(!bytes.byteLength)return original(req);
    const headers=new Headers(req.headers);headers.set(postHeader,stage(bytes));return original(new Request(req,{headers}));
  };
  const xhr=XMLHttpRequest.prototype,open=xhr.open,send=xhr.send,post=new WeakSet();
  xhr.open=function(method,url,...rest){post.delete(this);if(String(method).toUpperCase()==='POST'&&gameApi(url))post.add(this);return open.call(this,method,url,...rest);};
  xhr.send=function(body){if(post.has(this)&&body!=null&&!(body instanceof FormData)&&!(body instanceof Blob))this.setRequestHeader(postHeader,stage(body));return send.call(this,body);};
  // A browser Share action inside a live on-device world must never send a public Bloxd URL.
  const share=async()=>{if(!window.DeviceRoom?.canHost())throw Error('Join a local world before inviting');if(!window.DeviceLink?.canUseLAN())throw Error('Install the LAN variant for invitations');window.DeviceLink.invite();};
  try{Object.defineProperty(navigator,'share',{value:share,configurable:true});Object.defineProperty(navigator,'canShare',{value:()=>!!window.DeviceLink?.canUseLAN(),configurable:true});}catch(_){}
  const save=()=>window.DeviceRoom?.save().catch(e=>console.error('Local save failed:',e.message));
  setInterval(()=>{if(!document.hidden&&window.DeviceRoom?.canHost())save();},15000);document.addEventListener('visibilitychange',()=>{if(document.hidden)save();});window.addEventListener('pagehide',save);
  const issue=()=>{const root=document.querySelector('#root');return !window.__fableRuntimeStats?.booted||!root||!root.childElementCount||!!root.querySelector('.PreloadLoader');};
  setTimeout(()=>{if(issue())window.DeviceLink?.loadIssue();},45000);
})();
