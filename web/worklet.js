// Jitter buffer. Late packets only grow the cushion; drift is corrected by
// tiny speed changes, and every gap is faded so it never crackles.
class Player extends AudioWorkletProcessor{
  constructor(){super();this.size=48000*3;this.l=new Float32Array(this.size);this.r=new Float32Array(this.size);
    this.base=.08;this.dryAt=null;this.reset(48000);
    this.port.onmessage=e=>{const m=e.data;
      if(m.base!==undefined){this.base=m.base;this.target=m.base;return}
      if(m.flush){this.dryAt=null;this.reset(this.rate);return}
      if(m.rate!==this.rate)this.reset(m.rate);
      // A gap is a network fault only if audio comes back quickly; a long one is just a silent PC.
      if(this.dryAt!==null){if(currentTime-this.dryAt<.4){this.under++;this.stable=0;this.target=Math.min(.4,this.target+.025)}this.dryAt=null}
      const s=m.pcm,ch=m.ch,n=s.length/ch;
      for(let i=0;i<n;i++){const p=this.w%this.size;this.l[p]=s[i*ch]/32768;this.r[p]=s[i*ch+ch-1]/32768;this.w++}
      // far behind (e.g. after a Wi-Fi stall): jump forward instead of staying late
      if((this.w-this.rd)/this.rate>this.target+.25){this.rd=this.w-this.target*this.rate;this.gain=0;this.skips++}}}
  reset(rate){this.rate=rate;this.w=0;this.rd=0;this.primed=false;this.gain=0;this.target=this.base;this.under=this.under||0;this.skips=this.skips||0;this.stable=0;this.t=0;this.peak=0}
  process(_,outs){const L=outs[0][0],R=outs[0][1]||L,n=L.length,step=this.rate/sampleRate;
    let fill=this.w-this.rd;
    if(!this.primed&&fill>=this.target*this.rate){this.primed=true;this.gain=0}
    if(this.primed){
      const err=fill/this.rate-this.target,speed=step*(1+Math.max(-.005,Math.min(.005,err*.05)));
      if(fill<n*speed+2){this.primed=false;this.dryAt=currentTime}
      else for(let i=0;i<n;i++){const a=Math.floor(this.rd),f=this.rd-a,p=a%this.size,q=(a+1)%this.size;
        const left=(this.w-this.rd)/(speed*128);this.gain=Math.max(0,Math.min(1,this.gain+1/256,left));
        L[i]=(this.l[p]+(this.l[q]-this.l[p])*f)*this.gain;R[i]=(this.r[p]+(this.r[q]-this.r[p])*f)*this.gain;
        this.peak+=L[i]*L[i];this.rd+=speed}
      this.stable+=n/sampleRate;
      if(this.stable>15){this.stable=0;this.target=Math.max(this.base,this.target-.01)}
    }
    this.t+=n;if(this.t>=sampleRate/20){this.port.postMessage({level:Math.sqrt(this.peak/this.t),buffer:Math.max(0,this.w-this.rd)/this.rate*1000,under:this.under,skips:this.skips});this.t=0;this.peak=0}
    return true}}
registerProcessor('player',Player);
class Mic extends AudioWorkletProcessor{
  constructor(){super();this.out=new Int16Array(960);this.n=0;this.pos=0;this.prev=0;this.sum=0}
  process(inputs){const x=inputs[0][0];if(!x)return true;const step=sampleRate/48000;
    while(this.pos<x.length){const i=Math.floor(this.pos),f=this.pos-i,a=i?x[i-1]:this.prev,b=x[i];
      const v=Math.max(-1,Math.min(1,a+(b-a)*f));this.out[this.n++]=v*32767;this.sum+=v*v;this.pos+=step;
      if(this.n===960){const buf=this.out.buffer.slice(0);this.port.postMessage({buf,level:Math.sqrt(this.sum/960)},[buf]);this.n=0;this.sum=0}}
    this.pos-=x.length;this.prev=x[x.length-1];return true}}
registerProcessor('mic',Mic);
