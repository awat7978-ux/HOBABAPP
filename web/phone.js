const L={fa:{openapp:'باز کردن در برنامه (پخش با صفحه‌ی خاموش)',start:'شروع پخش صدا',stop:'توقف پخش',micOnly:'حالت فقط میکروفون است',connecting:'در حال اتصال…',on:'متصل',lost:'قطع شد، تلاش دوباره…',badkey:'وصل نشد. QR جدید را اسکن کنید.',mic:'میکروفون گوشی برای کامپیوتر',micerr:'دسترسی میکروفون داده نشد.',micbusy:'میکروفون در دسترس نیست.',health:'وضعیت انتقال',good:'بدون اختلال',unstable:'کمی اختلال',poor:'اختلال زیاد',waiting:'منتظر پخش',silent:'کامپیوتر ساکت است',delay:'تأخیر (ms)',gaps:'قطعی',quality:'کیفیت',qH:'عالی',qM:'متوسط',qL:'کم',buffer:'تعادل تأخیر و پایداری',bFast:'کم‌تأخیر',bMid:'متعادل',bSafe:'پایدار',volume:'بلندی صدا',name:'نام این گوشی',cam:'دوربین کامپیوتر',camface:'کدام دوربین',camBack:'پشت',camFront:'جلو',camStart:'شروع دوربین',camStop:'توقف دوربین',camWait:'در حال اتصال…',camOff:'روی کامپیوتر، «حالت دوربین» را روشن کنید.',camLive:'تصویر در حال ارسال است. این صفحه را باز و صفحه را روشن نگه دارید.',camErr:'دسترسی دوربین داده نشد.'},
en:{openapp:'Open in app (plays with screen off)',start:'Start listening',stop:'Stop',micOnly:'Mic-only mode',connecting:'Connecting…',on:'Connected',lost:'Disconnected, retrying…',badkey:"Can't connect. Scan the new QR code.",mic:'Use phone as PC mic',micerr:'Microphone permission was denied.',micbusy:'Microphone is not available.',health:'Stream health',good:'Stable',unstable:'Slight glitches',poor:'Unstable',waiting:'Waiting',silent:'PC is silent',delay:'Delay (ms)',gaps:'Gaps',quality:'Quality',qH:'High',qM:'Medium',qL:'Low',buffer:'Delay vs. stability',bFast:'Fast',bMid:'Balanced',bSafe:'Stable',volume:'Volume',name:'Phone name',cam:'PC camera',camface:'Which camera',camBack:'Back',camFront:'Front',camStart:'Start camera',camStop:'Stop camera',camWait:'Connecting…',camOff:'Turn on Camera mode on the PC.',camLive:'Sending video. Keep this page open and the screen on.',camErr:'Camera permission was denied.'}};
const $=s=>document.querySelector(s),store={get(k,d){try{return localStorage.getItem(k)??d}catch{return d}},set(k,v){try{localStorage.setItem(k,v)}catch{}}};
const pair=location.hash.slice(1)||store.get('pair','');if(pair)store.set('pair',pair);const key=pair.split('~')[0];
if(/Android/.test(navigator.userAgent)&&pair.includes('~')){const a=document.querySelector('#openapp');a.hidden=false;a.href='hobab://connect?u='+encodeURIComponent(location.origin+'/#'+pair)}
let ws,ctx,node,gain,micStream,micNodes=[],listening=false,mode='audio',lang=store.get('lang',''),pcLang='fa',T=L.fa,conn='connecting',fails=0,wake;
let quality=store.get('q',''),base=store.get('b','0.08'),bytes=0,rtt=0,stat={buffer:0,under:0,skips:0},lastGap=0,lastDrop=0,drops=0,gapTotal=0,hist=Array(60).fill(0),bad=Array(60).fill(0);
const bubble=new Bubble($('#bubble'));
const send=o=>ws&&ws.readyState===1&&ws.send(JSON.stringify(o));
let camMsgKey='';function render(){T=L[lang||pcLang];const h=document.documentElement;h.lang=lang||pcLang;h.dir=h.lang==='fa'?'rtl':'ltr';
  document.querySelectorAll('[data-t]').forEach(e=>e.textContent=T[e.dataset.t]);$('#lang').textContent=h.lang==='fa'?'EN':'فا';
  $('#status').textContent=T[conn];$('#dot').className='dot '+(conn==='on'?'ok':conn==='connecting'?'warn':'bad');
  $('#play').textContent=mode==='mic'?T.micOnly:listening?T.stop:T.start;$('#play').disabled=mode==='mic';$('#micCard').hidden=mode==='audio';$('#camGo').textContent=camOn?T.camStop:T.camStart;$('#camMsg').textContent=T[camMsgKey]||''}
function connect(){
  ws=new WebSocket(`wss://${location.host}/ws?key=${encodeURIComponent(key)}&name=${encodeURIComponent($('#name').value||'Phone')}`);ws.binaryType='arraybuffer';
  ws.onopen=()=>{fails=0;conn='on';if(quality)send({t:'quality',q:quality});if(listening)send({t:'listen',on:true});if(micStream)send({t:'mic',on:true});render()};
  ws.onmessage=e=>{if(typeof e.data!=='string'){bytes+=e.data.byteLength;if(!listening||!node)return;
      const v=new DataView(e.data),pcm=new Int16Array(e.data,12);node.port.postMessage({rate:v.getUint32(4,true),ch:v.getUint8(8),pcm},[e.data]);return}
    const m=JSON.parse(e.data);
    if(m.t==='config'){$('#pc').textContent=m.name;mode=m.mode;pcLang=m.lang;if(mode==='mic'&&listening)setListen(false);if(mode==='audio')stopMic();render()}
    if(m.t==='pong'){rtt=performance.now()-m.ts;drops=m.dropped}
    if(m.t==='quality'){quality=m.q;$('#quality').set(quality)}
    if(m.t==='mic'&&!m.on&&micStream){stopMic();$('#micmsg').textContent=T.micbusy}};
  ws.onclose=()=>{conn=++fails>4?'badkey':'lost';node?.port.postMessage({flush:true});render();setTimeout(connect,Math.min(4000,500*fails))}}
async function audio(){
  if(!ctx){ctx=new AudioContext({latencyHint:'interactive'});await ctx.audioWorklet.addModule('worklet.js');
    node=new AudioWorkletNode(ctx,'player',{numberOfInputs:0,outputChannelCount:[2]});gain=ctx.createGain();gain.gain.value=$('#vol').value/100;node.connect(gain).connect(ctx.destination);
    node.port.postMessage({base:+base});node.port.onmessage=e=>{stat=e.data;bubble.set(e.data.level)}}
  await ctx.resume()}
async function keepAwake(){try{if(listening||micStream||camOn)wake=await navigator.wakeLock.request('screen')}catch{}}
async function setListen(on){if(on){if(navigator.audioSession)navigator.audioSession.type=micStream?'play-and-record':'playback';await audio();node.port.postMessage({flush:true})}
  listening=on;send({t:'listen',on});if(!on){node?.port.postMessage({flush:true});bubble.set(0)}keepAwake();render()}
async function startMic(){$('#micmsg').textContent='';try{
    if(navigator.audioSession)navigator.audioSession.type='play-and-record';await audio();
    micStream=await navigator.mediaDevices.getUserMedia({audio:{echoCancellation:true,noiseSuppression:true,autoGainControl:true,channelCount:1}});
    const src=ctx.createMediaStreamSource(micStream),rec=new AudioWorkletNode(ctx,'mic'),mute=ctx.createGain();mute.gain.value=0;
    src.connect(rec).connect(mute).connect(ctx.destination);micNodes=[src,rec,mute];
    rec.port.onmessage=e=>{if(!listening)bubble.set(e.data.level);if(ws.readyState===1&&ws.bufferedAmount<24000)ws.send(e.data.buf)};
    send({t:'mic',on:true});keepAwake()
  }catch{stopMic();$('#micmsg').textContent=T.micerr}}
function stopMic(){if(micStream){micStream.getTracks().forEach(t=>t.stop());micStream=null;send({t:'mic',on:false});if(!listening)bubble.set(0)}micNodes.forEach(n=>n.disconnect());micNodes=[];$('#mic').checked=false}
// ---- phone as a PC webcam: JPEG frames over /cam ----
let cws,camOn=false,camStream,camCfg={on:false,w:1280,h:720,fps:30,q:.7},camTimer,camPing,camBusy=false,camFace=store.get('cf','environment');
const camV=$('#camv'),camC=document.createElement('canvas'),camX=camC.getContext('2d');
function camSay(k){camMsgKey=k;$('#camMsg').textContent=T[k]||''}
function camConnect(){
  cws=new WebSocket(`wss://${location.host}/cam?key=${encodeURIComponent(key)}&name=${encodeURIComponent($('#name').value||'Phone')}`);cws.binaryType='arraybuffer';
  cws.onmessage=e=>{if(typeof e.data!=='string')return;const m=JSON.parse(e.data);
    if(m.t==='cfg'){const was=camCfg;camCfg=m;camSay(m.on?'camLive':'camOff');if(m.fps!==was.fps)camTimerSet()}};
  cws.onclose=()=>{if(camOn){camSay('camWait');setTimeout(()=>camOn&&camConnect(),1000)}}}
function camTimerSet(){clearInterval(camTimer);camTimer=setInterval(camFrame,1000/(camCfg.fps||30))}
async function camFrame(){
  if(camBusy||!camCfg.on||!cws||cws.readyState!==1||cws.bufferedAmount>500000||!camV.videoWidth)return;
  const vw=camV.videoWidth,vh=camV.videoHeight,k=Math.min(1,Math.max(camCfg.w,camCfg.h)/Math.max(vw,vh));
  camC.width=Math.round(vw*k);camC.height=Math.round(vh*k);camX.drawImage(camV,0,0,camC.width,camC.height);camBusy=true;
  camC.toBlob(async b=>{try{if(b&&cws.readyState===1)cws.send(await b.arrayBuffer())}catch{}camBusy=false},'image/jpeg',camCfg.q)}
async function camOpen(){
  camStream?.getTracks().forEach(t=>t.stop());
  camStream=await navigator.mediaDevices.getUserMedia({audio:false,video:{facingMode:camFace,width:{ideal:camCfg.w},height:{ideal:camCfg.h},frameRate:{ideal:camCfg.fps}}});
  camV.srcObject=camStream;camV.hidden=false;await camV.play()}
async function camStart(){
  try{camOn=true;await camOpen();camConnect();camTimerSet();camPing=setInterval(()=>cws?.readyState===1&&cws.send(JSON.stringify({t:'ping',ts:Date.now()})),5000);camSay('camWait');keepAwake()}
  catch{camStop();camSay('camErr')}render()}
function camStop(){camOn=false;clearInterval(camTimer);clearInterval(camPing);camStream?.getTracks().forEach(t=>t.stop());camStream=null;camV.srcObject=null;camV.hidden=true;cws?.close();camMsgKey='';render()}
$('#camGo').onclick=()=>camOn?camStop():camStart();
segment($('#camface'),async v=>{camFace=v;store.set('cf',v);if(camOn)try{await camOpen()}catch{camSay('camErr')}});$('#camface').set(camFace);
$('#play').onclick=()=>setListen(!listening);$('#mic').onchange=e=>e.target.checked?startMic():stopMic();
$('#lang').onclick=()=>{lang=(lang||pcLang)==='fa'?'en':'fa';store.set('lang',lang);render()};
segment($('#quality'),v=>{quality=v;store.set('q',v);send({t:'quality',q:v})});$('#quality').set(quality||'high');
segment($('#buffer'),v=>{base=v;store.set('b',v);node?.port.postMessage({base:+v})});$('#buffer').set(base);
$('#vol').oninput=e=>{if(gain)gain.gain.setTargetAtTime(e.target.value/100,ctx.currentTime,.02)};
$('#name').value=store.get('name',/iPhone/.test(navigator.userAgent)?'iPhone':/Android/.test(navigator.userAgent)?'Android':'Phone');
$('#name').onchange=e=>{store.set('name',e.target.value);ws.close()};
document.addEventListener('visibilitychange',()=>{if(!document.hidden){ctx?.resume();keepAwake()}});
setInterval(()=>{send({t:'ping',ts:performance.now()});
  const kbps=Math.round(bytes*8/1000);bytes=0;const gaps=stat.under+stat.skips,fresh=Math.max(0,gaps-lastGap)+Math.max(0,drops-lastDrop);
  // pauses in PC audio are not network faults
  const silent=listening&&kbps===0;if(!silent)gapTotal+=fresh;lastGap=gaps;lastDrop=drops;
  hist.push(kbps);hist.shift();bad.push(silent?0:fresh);bad.shift();const recent=bad.slice(-10).reduce((a,b)=>a+b,0);
  const h=!listening?['waiting','']:silent?['silent','']:recent===0&&rtt<150?['good','ok']:recent<4?['unstable','warn']:['poor','bad'];
  $('#health').innerHTML='<span class="dot '+h[1]+'"></span>';$('#health').append(T[h[0]]);
  $('#nRate').textContent=kbps;$('#nGap').textContent=gapTotal;
  const delay=listening&&!silent?Math.round(stat.buffer+rtt/2+10+(ctx?.outputLatency||ctx?.baseLatency||0)*1000):0;$('#nDelay').textContent=delay||'—';
  send({t:'stats',rtt:Math.round(rtt),buffer:listening&&!silent?Math.round(stat.buffer):0,underruns:gapTotal});
  chart($('#graph'),hist,1700,bad)},1000);
render();connect();
