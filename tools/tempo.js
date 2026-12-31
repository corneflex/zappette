// Tempo detection on synthetic songs.
const fs=require('fs');let clock=0;global.performance={now:()=>clock};
eval(fs.readFileSync(__dirname+'/../tv/src/main/assets/pulse.js','utf8').replace('const pulse =','global.pulse ='));
let bad=0,seed=1;const rnd=()=>(seed=(seed*16807)%2147483647)/2147483647;
function song(bpm,style,secs=22){pulse.stop();const T=60000/bpm,t0=clock+300;let est=[];const end=clock+secs*1000;let first=0;
 while(clock<end){clock+=28+rnd()*14;const x=clock-t0,b=x/T,k=Math.floor(b),f=(b-k)*T,h=(b*2-Math.floor(b*2))*T/2;
  const kick=style==='ambient'?0:style==='pop'?(k%4===0||k%4===2?Math.exp(-f/90):0)+(k%4===2&&b-k>.5?.6*Math.exp(-(f-T/2)/90):0):Math.exp(-f/90),snare=style==='pop'&&k%2?Math.exp(-f/110):0,hat=style==='ambient'?0:.5*Math.exp(-h/40);
  let s='';for(let i=0;i<32;i++){const pad=.42+.1*Math.sin(clock/1900+i)+.06*rnd();let v=pad;if(i<7)v+=.42*kick;if(i>6&&i<20)v+=.34*snare;if(i>20)v+=.3*hat;s+=String.fromCharCode(1+Math.round(254*Math.max(0,Math.min(1,v))))}
  s+='\x80'.repeat(64);pulse.feed(s,clock);if(pulse.period&&!first)first=(clock-t0)/1000;}
 const p=pulse.period,n=p?pulse.next(clock):0;let e=p?((n-t0)/T-Math.round((n-t0)/T))*T:0;const ratio=p?p/T:0;
 const ok=style==='ambient'?!p:[.5,1,2].some(r=>Math.abs(ratio/r-1)<.02)&&Math.abs(ratio>.75?e:((n-t0)/(T/2)-Math.round((n-t0)/(T/2)))*T/2)<70;if(!ok)bad++;
 console.log(ok?'ok  ':'FAIL',style,bpm,'trouvé',p?(60000/p).toFixed(1):'aucun','écart',Math.round(e),'ms, sûr après',first.toFixed(1),'s')}
for(const b of [72,84,92,100,112,120,128,140,150,174])song(b,'dance');for(const b of [76,90,104,118,126,138])song(b,'pop');song(100,'ambient');song(120,'ambient');
song(100,'dance',12);const a=pulse.period;console.log('failed',bad);
process.exit(bad?1:0);
