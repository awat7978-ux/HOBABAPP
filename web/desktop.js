const L={fa:{app:'حباب',player:'پلیر',settings:'تنظیمات',about:'درباره',thispc:'این کامپیوتر',devices:'دستگاه متصل',delay:'تأخیر تقریبی',drops:'بسته‌ی ردشده',mode:'چه چیزی منتقل شود',mAudio:'فقط صدا',mMic:'فقط میکروفون',mBoth:'هر دو',quality:'کیفیت',qH:'عالی',qM:'متوسط',qL:'کم',capture:'صدای کدام خروجی به گوشی برود',micout:'میکروفون گوشی به کجا برود',michint:'برای استفاده در Discord یا OBS درایور VB-CABLE را نصب کنید، اینجا CABLE Input و در آن برنامه CABLE Output را انتخاب کنید.',def:'پیش‌فرض ویندوز',none:'انتخاب نشده',levelchart:'سطح صدای خروجی',connected:'دستگاه‌ها',noclient:'هنوز دستگاهی وصل نیست. QR را با دوربین گوشی اسکن کنید.',kick:'قطع',playing:'در حال پخش',idle:'متصل',mic:'میکروفون روشن',connect:'اتصال گوشی',wifi:'مودم (وای‌فای)',usbgo:'آماده‌سازی اتصال USB',copy:'کپی لینک',copied:'کپی شد',hintwifi:'گوشی و کامپیوتر باید به یک مودم وصل باشند. بار اول در هشدار امنیتی مرورگر، Advanced و سپس Proceed را بزنید.',hintusb:'USB debugging گوشی (اندروید) را روشن کنید، کابل را وصل کنید، دکمه را بزنید و بعد QR را اسکن کنید.',usb_ok:'USB آماده است. حالا QR را اسکن کنید.',no_adb:'فایل adb پیدا نشد. مسیر آن را در تنظیمات وارد کنید.',no_device:'گوشی با کابل پیدا نشد.',unauthorized:'روی گوشی اجازه‌ی USB debugging را تأیید کنید.',failed:'اتصال USB ناموفق بود.',language:'زبان',devicename:'نام دستگاه',dark:'حالت تاریک',tray:'با بستن یا مینیمایز، کنار ساعت برود',autostart:'اجرای خودکار با روشن شدن ویندوز',cont:'ضبط پیوسته‌ی صدا',contd:'موتور ضبط همیشه باز می‌ماند تا اتصال سریع‌تر شود. اگر مشکل صدا داشتید خاموشش کنید.',adb:'مسیر adb (اختیاری)',adbd:'همان adb برنامه‌ی scrcpy را انتخاب کنید',reset:'ساخت کد اتصال جدید',resetd:'همه‌ی دستگاه‌ها قطع می‌شوند و QR عوض می‌شود.',resetbtn:'کد جدید',aboutd:'انتقال صدای کامپیوتر به گوشی و میکروفون گوشی به کامپیوتر، فقط در شبکه‌ی خودتان.',live:'در حال انتقال',ready:'آماده‌ی اتصال',offline:'ارتباط با برنامه قطع است',err:'خطای صدا: ',ms:'میلی‌ثانیه'},
en:{app:'Hobab',player:'Player',settings:'Settings',about:'About',thispc:'This computer',devices:'Connected devices',delay:'Estimated delay',drops:'Skipped packets',mode:'What to stream',mAudio:'Audio',mMic:'Mic',mBoth:'Both',quality:'Quality',qH:'High',qM:'Medium',qL:'Low',capture:'Output to send to the phone',micout:'Send phone mic to',michint:'To use it in Discord or OBS, install VB-CABLE, pick CABLE Input here and CABLE Output in that app.',def:'Windows default',none:'Not selected',levelchart:'Output level',connected:'Devices',noclient:'No device yet. Scan the QR code with your phone camera.',kick:'Disconnect',playing:'Playing',idle:'Connected',mic:'Mic on',connect:'Connect your phone',wifi:'Wi-Fi / Router',usbgo:'Prepare USB connection',copy:'Copy link',copied:'Copied',hintwifi:'Phone and PC must be on the same router. On first visit tap Advanced, then Proceed on the browser warning.',hintusb:'Enable USB debugging (Android), plug in the cable, press the button, then scan.',usb_ok:'USB is ready. Scan the QR code now.',no_adb:'adb not found. Set its path in Settings.',no_device:'No cabled phone found.',unauthorized:'Allow USB debugging on the phone.',failed:'USB connection failed.',language:'Language',devicename:'Device name',dark:'Dark mode',tray:'Minimize / close to tray',autostart:'Launch when Windows starts',cont:'Continuous audio capture',contd:'Keeps the capture engine open for faster connects. Turn off if you have an audio issue.',adb:'adb path (optional)',adbd:"Use scrcpy's own adb",reset:'New pairing code',resetd:'Disconnects every device and changes the QR code.',resetbtn:'Reset',aboutd:'PC audio to your phone and phone mic to your PC, inside your own network.',live:'Streaming',ready:'Ready to connect',offline:'App is not responding',err:'Audio error: ',ms:'ms'}};
const $=s=>document.querySelector(s),token=location.hash.slice(1)||sessionStorageGet();
function sessionStorageGet(){try{return sessionStorage.t||''}catch{return''}}
try{sessionStorage.t=token}catch{}
history.replaceState(null,'',location.pathname);
let S,T=L.fa,page='player',link='wifi',qrKey='',devs={capture:[],output:[]},hist=Array(90).fill(0);
const api=async(p,body)=>{const r=await fetch('/api/'+p,{method:body?'POST':'GET',headers:{'X-Token':token},body:body&&JSON.stringify(body)});if(!r.ok)throw Error(r.status);return p.startsWith('qr')?r.text():r.json()};
const save=async p=>{S=await api('settings',p);apply()};
const bubble=new Bubble($('#bubble'));
segment($('#mode'),v=>save({mode:v}));segment($('#quality'),v=>save({quality:v}));segment($('#lang'),v=>save({lang:v}));
segment($('#link'),v=>{link=v;$('#usbmsg').textContent='';apply()});$('#link').set('wifi');
document.querySelectorAll('.switch').forEach(e=>{e.id='sw-'+e.dataset.k;e.setAttribute('aria-label',e.dataset.k);e.onchange=()=>save({[e.dataset.k]:e.checked})});
$('#capture').onchange=e=>save({capture:e.target.value});$('#micout').onchange=e=>save({mic_output:e.target.value});
$('#name').onchange=e=>save({name:e.target.value});$('#adb').onchange=e=>save({adb:e.target.value.trim()});
$('#ips').onchange=()=>showQR();
$('#usbgo').onclick=async()=>{$('#usbmsg').textContent='…';const r=await api('usb',{});$('#usbmsg').textContent=T[r.ok?'usb_ok':r.code]+(r.detail?' '+r.detail:'')};
$('#copy').onclick=async()=>{await navigator.clipboard.writeText($('#url').textContent);$('#copy').textContent=T.copied;setTimeout(()=>$('#copy').textContent=T.copy,1500)};
$('#reset').onclick=async()=>{await api('reset_key',{});qrKey=''};
document.querySelector('nav').onclick=e=>{const b=e.target.closest('button');if(!b||b.dataset.p===page)return;
  document.querySelectorAll('nav button').forEach(x=>x.classList.toggle('on',x===b));
  const old=$('#'+page);page=b.dataset.p;old.classList.add('leave');
  setTimeout(()=>{['player','settings','about'].forEach(id=>{const el=$('#'+id);el.classList.remove('leave');el.hidden=id!==page});$('#title').textContent=T[page]},180)};
function options(el,list,value,empty){el.replaceChildren(new Option(empty,''),...list.map(d=>new Option(d.name,d.name)));el.value=value}
async function showQR(){
  const i=link==='usb'?'usb':$('#ips').value||'0',url=link==='usb'?S.links.usb:S.links.wifi[+i]||S.links.wifi[0];
  $('#url').textContent=url;if(qrKey===url)return;qrKey=url;
  const svg=await api('qr?i='+i);$('#qr').src='data:image/svg+xml,'+encodeURIComponent(svg)}
function apply(){
  const c=S.settings;T=L[c.lang];const h=document.documentElement;h.lang=c.lang;h.dir=c.lang==='fa'?'rtl':'ltr';h.classList.toggle('light',!c.dark);
  document.querySelectorAll('[data-t]').forEach(e=>e.textContent=T[e.dataset.t]);
  $('#title').textContent=T[page];$('#devname').textContent=c.name;$('#ver').textContent=S.version;
  for(const k of ['mode','quality','lang'])$('#'+k).set(c[k]);$('#link').set(link);
  document.querySelectorAll('.switch').forEach(e=>e.checked=c[e.dataset.k]);
  for(const k of ['name','adb'])if(document.activeElement!==$('#'+k))$('#'+k).value=c[k];
  options($('#capture'),devs.capture,c.capture,T.def);options($('#micout'),devs.output,c.mic_output,T.none);
  const sel=$('#ips').value;$('#ips').replaceChildren(...S.links.wifi.map((u,i)=>new Option(new URL(u).hostname,i)));$('#ips').value=sel&&S.links.wifi[sel]?sel:'0';
  $('#ips').hidden=link==='usb'||S.links.wifi.length<2;$('#usbgo').hidden=link!=='usb';$('#hint').textContent=T['hint'+link];showQR();live()}
let clientSig='';
function live(){
  const cs=S.clients,playing=cs.some(c=>c.listening||c.mic);
  $('#sDev').textContent=cs.length;$('#sDrop').textContent=cs.reduce((a,c)=>a+c.dropped,0);
  const d=cs.filter(c=>c.listening&&c.buffer).map(c=>c.buffer+(c.rtt||0)/2+10);
  $('#sDelay').textContent=d.length?Math.round(Math.max(...d))+' '+T.ms:'—';
  $('#dot').className='dot '+(playing?'ok':'');$('#statustext').textContent=playing?T.live:T.ready;
  const er=S.error||S.mic_error;$('#alert').hidden=!er;$('#alert').textContent=er?T.err+er:'';
  const sig=T.app+JSON.stringify(cs.map(c=>[c.id,c.listening,c.mic]));if(sig===clientSig)return;clientSig=sig;
  const box=$('#clients');box.replaceChildren();
  if(!cs.length){const p=document.createElement('p');p.className='mute small';p.textContent=T.noclient;box.append(p)}
  cs.forEach(c=>{const r=document.createElement('div');r.className='client';const a=document.createElement('div'),n=document.createElement('div'),s=document.createElement('div'),b=document.createElement('button');
    n.textContent=c.name;s.className='small mute';s.textContent=[c.ip,c.listening?T.playing:T.idle,c.mic?T.mic:''].filter(Boolean).join(' · ');
    a.append(n,s);b.className='btn';b.textContent=T.kick;b.onclick=()=>api('kick',{id:c.id});r.append(a,b);box.append(r)})}
let busy=false,lastIps='';
setInterval(async()=>{if(busy||!S)return;busy=true;try{S=await api('state');
  const lv=Math.max(S.level,S.mic_level);bubble.set(lv);hist.push(lv);hist.shift();if(page==='player')chart($('#chart'),hist,.5);
  const ips=S.links.wifi.join();if(ips!==lastIps){lastIps=ips;apply()}else{live();showQR()}
}catch{$('#dot').className='dot bad';$('#statustext').textContent=T.offline}busy=false},120);
(async()=>{S=await api('state');lastIps=S.links.wifi.join();devs=await api('devices');apply()})();
setInterval(async()=>{try{const d=await api('devices');if(JSON.stringify(d)!==JSON.stringify(devs)){devs=d;apply()}}catch{}},15000);
