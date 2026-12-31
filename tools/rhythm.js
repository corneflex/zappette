// Lamps change on the beat. Timed on the real clock, needs an idle machine.
const { chromium } = require('playwright');
setTimeout(()=>{console.log('TIMEOUT failed 1');process.exit(1)},75000).unref();let bad=0;const X=(n,ok,x='')=>{if(!ok)bad++;console.log(ok?'ok  ':'FAIL',n,ok&&!process.env.V?'':JSON.stringify(x))};
(async()=>{const b=await chromium.launch({args:['--use-gl=angle','--use-angle=swiftshader','--enable-unsafe-swiftshader']});const errs=[];const p=await(await b.newContext({viewport:{width:960,height:540},locale:'fr-FR'})).newPage();p.on('pageerror',e=>errs.push(e.stack.slice(0,300)));
await p.route(u=>!/localhost/.test(u.host),r=>r.fulfill({path:__dirname+'/../app/src/main/assets/fonds/disc.jpg'}));
await p.addInitScript(()=>{window.BPM=120;window.__platform=a=>{(window.__pl=window.__pl||[]).push(a.action);return a.action==='apps'?[]:a.action==='sound'?'yes':null};window.__sound=()=>{const T=60000/BPM,f=performance.now()%T,k=BPM?Math.exp(-f/90):0;return String.fromCharCode(...Array.from({length:96},(_,i)=>i<32?Math.round(80+(i<7?110*k:0)+8*Math.random()):128))}});
await p.goto('http://localhost:8090/#musique');await p.waitForTimeout(1200);
const st=()=>p.evaluate(()=>api('home').then(r=>(r.devices||[]).map(d=>[d.name,d.on,d.coloured?d.hue:'',d.bright,d.coloured,d.warmth])));const before=JSON.stringify(await st());
await p.evaluate(async()=>{window.pollMusic=async()=>{};setMusic({source:'spotify',uri:'u',title:'Clair de lune',detail:'Debussy',playing:true,progress:9e4,duration:3e5,image:'',tiny:'',at:Date.now()});const l=await api('glowLamps');window.__all=l.filter(x=>x.on);const real=api;window.__g=[];api=async(m,a)=>{const t=performance.now();const r=await real(m,a);if(m==='glow')__g.push({t,end:performance.now(),only:a.only||null,ms:r.ms,bright:a.colours.map(c=>c.bright),hue:a.colours.map(c=>c.hue)});return r};state=await real('glowPick',{ids:__all.map(x=>x.id)});state.pulse='';setScene('disc');go('platine')});
const run=async ms=>{await p.evaluate(()=>{__g.length=0});await p.waitForTimeout(ms);return p.evaluate(()=>__g)};
const judge=(name,g,bpm,n)=>{const T=60000/bpm,b=g.filter(x=>x.only);X(name+' : au rythme',b.length>5,g.map(x=>[Math.round(x.t),x.only]));const off=b.map(x=>{const f=x.end/T;return Math.round((f-Math.round(f))*T)});X(name+' : arrive sur le temps',off.filter(x=>Math.abs(x)<110).length>=off.length*.75,off);
 const gaps=b.slice(1).map((x,i)=>Math.round(x.t-b[i].t));X(name+' : deux changements par seconde au plus',b.length<2||(b.length-1)/((b.at(-1).t-b[0].t)/1000)<=2.1&&Math.min(...gaps)>330,gaps);
 for(let i=0;i<n;i++){const m=b.filter(x=>x.only.includes(i)),z=m.slice(1).map((x,k)=>Math.round(x.t-m[k].t));X(name+' : lampe '+i+' a son tour',m.length>1&&Math.min(...z)>700,z)}
 X(name+' : lumière mesurée',b.slice(1).every((x,i)=>Math.abs(x.bright[0]-b[i].bright[0])<=18),b.map(x=>x.bright[0]));X(name+' : couleurs qui tournent',new Set(b.map(x=>x.hue[x.only[0]])).size>=2)};
const N=await p.evaluate(()=>__all.length);console.log('lampes',N);
await p.waitForTimeout(7500);X('le son est demandé sur la platine',await p.evaluate(()=>__pl.includes('sound')));judge('platine 120',await run(6500),120,N);
await p.evaluate(()=>{setScene('spectre')});await p.waitForTimeout(6500);judge('animation 120',await run(6500),120,N);
await p.evaluate(()=>{BPM=96});await p.waitForTimeout(9000);judge('animation 96',await run(6500),96,N);
await p.evaluate(()=>lamp.pace('doux'));await p.waitForTimeout(600);let g=await run(6000);X('en douceur : pas lent, toutes ensemble',g.length<=3&&g.every(x=>!x.only),g.length);
await p.evaluate(()=>{lamp.pace('');BPM=0});await p.waitForTimeout(9000);g=await run(3500);X('sans rythme net : en douceur',g.length>0&&g.every(x=>!x.only),g.map(x=>x.only));
await p.evaluate(()=>glowSheet());await p.waitForTimeout(500);await p.screenshot({path:(process.env.CHECKS_DIR||'/tmp/zappette-checks')+'/rhythm.png'});X('le choix est là',(await p.textContent('#sheet')).includes('En douceur'));await p.evaluate(()=>closeSheet());
await p.evaluate(()=>go('accueil'));await p.waitForTimeout(2200);const after=JSON.stringify(await st());X('à la fin, tout redevient comme avant',after===before,[before,after]);
console.log(errs.join('\n')||'no errors','failed',bad);await b.close();process.exit(bad||errs.length?1:0)})().catch(e=>{console.log(String(e).slice(0,500),'failed 1');process.exit(1)});
