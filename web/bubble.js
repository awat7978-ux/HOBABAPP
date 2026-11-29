// Floating water bubble: outline wobbles and water rises with the audio level.
function Bubble(canvas){
  const g=canvas.getContext('2d');let target=0,lv=0,t=0,last=performance.now();
  const calm=matchMedia('(prefers-reduced-motion: reduce)').matches;
  this.set=v=>target=Math.min(1,Math.sqrt(Math.max(0,v))*1.7);
  function frame(now){
    const dt=Math.min(.05,(now-last)/1000);last=now;
    lv+=(target-lv)*(target>lv?.25:.06);t+=dt*(calm?.2:1+lv*2.2);
    const d=devicePixelRatio||1,w=canvas.clientWidth,h=canvas.clientHeight;
    if(!w){requestAnimationFrame(frame);return}
    if(canvas.width!==Math.round(w*d)){canvas.width=w*d;canvas.height=h*d}
    g.setTransform(d,0,0,d,0,0);g.clearRect(0,0,w,h);
    const light=document.documentElement.classList.contains('light'),ink=light?'40,44,54':'235,240,250';
    const R=Math.min(w,h)*.34,cx=w/2,cy=h/2-6+Math.sin(t*.9)*6;
    const path=(s,ph)=>{g.beginPath();for(let i=0;i<=120;i++){const a=i/120*Math.PI*2;
      const r=R*s*(1+(.012+lv*.05)*Math.sin(3*a+t*2+ph)+(.008+lv*.035)*Math.sin(5*a-t*2.7+ph)+lv*.02*Math.sin(2*a+t*1.4));
      const x=cx+Math.cos(a)*r,y=cy+Math.sin(a)*r;i?g.lineTo(x,y):g.moveTo(x,y)}g.closePath()};
    // shadow under the floating drop
    const sw=R*(.75-Math.sin(t*.9)*.04);g.save();g.translate(w/2,Math.min(h-8,h/2+R*1.3));g.scale(1,.12);
    let s=g.createRadialGradient(0,0,0,0,0,sw);s.addColorStop(0,'rgba(0,0,0,.45)');s.addColorStop(1,'rgba(0,0,0,0)');
    g.fillStyle=s;g.beginPath();g.arc(0,0,sw,0,7);g.fill();g.restore();
    // ripples
    for(let k=1;k<=2;k++){path(1+k*.1+lv*k*.06,k*2);g.strokeStyle=`rgba(${ink},${(.04+lv*.14)/k})`;g.lineWidth=1;g.stroke()}
    path(1,0);let b=g.createRadialGradient(cx-R*.3,cy-R*.4,R*.1,cx,cy,R*1.1);
    b.addColorStop(0,`rgba(${ink},.10)`);b.addColorStop(.75,`rgba(${ink},.04)`);b.addColorStop(1,`rgba(${ink},.20)`);
    g.fillStyle=b;g.fill();g.save();g.clip();
    const level=cy+R*(.45-lv*.85);
    for(let k=0;k<3;k++){g.beginPath();g.moveTo(cx-R*1.3,cy+R*1.4);
      for(let x=-R*1.3;x<=R*1.3;x+=3){g.lineTo(cx+x,level+k*9+Math.sin(x/R*(2.6+k*.7)+t*(2.2-k*.5)+k*2)*(4+lv*R*.13))}
      g.lineTo(cx+R*1.3,cy+R*1.4);g.closePath();g.fillStyle=`rgba(${ink},${.11+k*.06})`;g.fill()}
    for(let k=0;k<7;k++){const p=(t*.12*(1+k%3*.3)+k*.17)%1;g.beginPath();
      g.arc(cx+Math.sin(k*5+t*.6)*R*.5,cy+R-p*(R*.55+lv*R),1.5+k%3,0,7);g.fillStyle=`rgba(${ink},${.35*(1-p)})`;g.fill()}
    g.restore();
    path(1,0);g.strokeStyle=`rgba(${ink},.55)`;g.lineWidth=1.4;g.stroke();
    // glossy highlights
    g.lineCap='round';g.strokeStyle=`rgba(255,255,255,${light?.9:.7})`;g.lineWidth=R*.045;
    g.beginPath();g.arc(cx,cy,R*.8,Math.PI*1.1,Math.PI*1.36);g.stroke();
    g.beginPath();g.arc(cx,cy,R*.8,Math.PI*1.43,Math.PI*1.45);g.stroke();
    requestAnimationFrame(frame)}
  requestAnimationFrame(frame);
}
// iOS-like segmented control
function segment(el,onPick){
  const pill=document.createElement('i');el.prepend(pill);
  const place=()=>{const b=el.querySelector('button.on');if(!b)return;pill.style.width=b.offsetWidth+'px';pill.style.transform=`translateX(${b.offsetLeft-4}px)`};
  el.addEventListener('click',e=>{const b=e.target.closest('button');if(!b)return;el.set(b.dataset.v);onPick(b.dataset.v)});
  el.set=v=>{el.querySelectorAll('button').forEach(b=>{b.classList.toggle('on',b.dataset.v===v);b.setAttribute('aria-pressed',b.dataset.v===v)});place()};
  new ResizeObserver(place).observe(el);return el;
}
// scrolling area chart
function chart(canvas,data,max,bad){
  const d=devicePixelRatio||1,w=canvas.clientWidth,h=canvas.clientHeight;if(!w)return;
  canvas.width=w*d;canvas.height=h*d;const g=canvas.getContext('2d');g.scale(d,d);
  const css=getComputedStyle(document.documentElement),c=css.getPropertyValue('--text').trim();
  g.strokeStyle=css.getPropertyValue('--line');g.setLineDash([3,5]);
  for(let i=1;i<4;i++){g.beginPath();g.moveTo(0,h*i/4);g.lineTo(w,h*i/4);g.stroke()}g.setLineDash([]);
  const x=i=>i/(data.length-1)*w,y=v=>h-3-Math.min(1,v/max)*(h-10);
  g.beginPath();data.forEach((v,i)=>{if(!i)g.moveTo(0,y(v));else{const m=(x(i-1)+x(i))/2;g.bezierCurveTo(m,y(data[i-1]),m,y(v),x(i),y(v))}});
  g.strokeStyle=c;g.lineWidth=1.5;g.stroke();g.lineTo(w,h);g.lineTo(0,h);
  const f=g.createLinearGradient(0,0,0,h);f.addColorStop(0,'rgba(150,150,160,.30)');f.addColorStop(1,'rgba(150,150,160,0)');g.fillStyle=f;g.fill();
  if(bad){g.fillStyle=css.getPropertyValue('--bad');bad.forEach((v,i)=>{if(v)g.fillRect(x(i)-2,0,3,10)})}
}
