// Screenshots of the real screens with the made-up content of demo.js. Usage: node cap.js [scene@second …] (writes to docs/screenshots)
// Needs "bash tools/screens.sh --servers" running in another terminal, and the artwork from art.js.
const { chromium } = require('playwright');const fs=require('fs');
const FPS=30,AT=require('path').resolve(__dirname,'../..')+'/',OUT=(process.env.CHECKS_DIR||'/tmp/zappette-checks')+'/art',COVERS=['plage','foret','pluie','scene','dunes','aurore','ville'],DEMO=fs.readFileSync(__dirname+'/demo.js','utf8');
const base=JSON.parse(fs.readFileSync(OUT+'/../phone_state.json'));base.pilot=true;base.tv={...base.tv,link:'CONNECTED',on:true,app:'fr.zappette.tv',appName:'Zappette',name:'Séjour',host:'192.168.1.20',volume:14,volumeMax:50};base.cinema.hasKey=true;base.mac={host:'',name:'Mac',paired:true,on:true};base.lastChannel=0;
const key=k=>`__key('${k}')`,R=key('ArrowRight'),Le=key('ArrowLeft'),Dn=key('ArrowDown'),Up=key('ArrowUp'),OK=`__key('Enter');__keyup('Enter')`;
const tap=(sel,then='')=>({tap:sel,then});
const PL={at:754,duration:3120,playing:true,speed:1,captions:false,trailer:false};
const S={
// ---- TV
t_home:{page:'accueil',dur:7,ev:[[1.0,Dn],[1.5,R],[2,R],[2.5,R],[3,Le],[4,Dn],[4.5,R]]},
t_tonight:{page:'accueil',dur:9.5,ev:[[1.5,`go('programmes')`],[3,`go('soir')`],[3.5,R],[4,R],[4.5,Dn],[5,Le]]},
t_grille:{page:'grille',dur:4,ev:[[.5,R],[1,Dn],[1.5,Dn],[2,R],[2.5,Dn],[3,Le]]},
t_youtube:{page:'videos',dur:4,ev:[[.7,R],[1.2,R]]},
t_player:{player:1,dur:8,ev:[[5.0,`__key('pause')`],[6.0,`__key('play')`]]},
t_mus:{page:'musique',dur:3,ev:[[.7,R],[1.2,R]]},
t_music:{page:'platine',pre:`fetch('/call/musicPlay',{body:'{}'});setMusic({source:'spotify',uri:'x',title:'Clair de lune',detail:'Debussy',image:DEMO.K(2),tiny:DEMO.K(2),playing:true,progress:40000,duration:302000,device:'Séjour'});go('platine')`,dur:6,ev:[]},
t_photo:{page:'photos',dur:7,ev:[[.8,R],[1.5,`showPhoto(DEMO.album.photos[1].url)`],[3.5,`showPhoto(DEMO.album.photos[2].url)`],[5.2,`showPhoto(DEMO.album.photos[3].url)`]]},
t_weather:{page:'meteo',dur:5,ev:[[2,R],[2.6,R],[3.2,R]]},
t_agenda:{page:'agenda',dur:5,ev:[[1,R],[1.5,Dn],[2.5,OK]]},
t_films:{page:'pourtoi',dur:8,ev:[[1,R],[1.5,R],[2,R],[2.5,R],[3.5,Le],[4,OK]]},
t_lights:{page:'maison',dur:8,ev:[[1.0,`cur=null;focus(document.querySelector('[data-key=f]'));`],[1.6,OK],[2.3,`focus([...document.querySelectorAll('.pill')].find(e=>/^Océan/.test(e.textContent)))`],[2.6,`DEMO.home.devices.forEach((d,i)=>Object.assign(d,{on:true,coloured:d.colours,hue:185+i*9,saturation:85,bright:70}));events_home(DEMO.home)`],[3.9,`focus([...document.querySelectorAll('.pill')].find(e=>/^Coucher/.test(e.textContent)))`],[4.2,`DEMO.home.devices.forEach((d,i)=>Object.assign(d,{on:true,coloured:d.colours,hue:[18,340,35,8,28][i%5],saturation:90,bright:75}));events_home(DEMO.home)`],[5.8,`DEMO.home.devices.forEach(d=>Object.assign(d,d.id==='b'?{on:true,bright:20}:{on:false}));DEMO.home.cinema={room:'Salon'};events_home(DEMO.home)`]]},
t_claude:{page:'claude',dur:8,ev:[[2,`go('claude',{text:'Un film court et beau pour ce soir ?'})`],[5.2,Dn],[5.7,Dn],[6.2,Dn]]},
// ---- Phone
p_remote:{ph:{page:'accueil'},tab:'remote',dur:7,ev:[]},
p_menus:{ph:{page:'accueil'},dur:5.5,ev:[]},
p_prog:{ph:{page:'accueil'},dur:9.5,ev:[[1.5,tap('.qkMenus [data-page=maintenant]')],[3,tap('text=Ce soir')],[3.5,tap('pad:right')],[4,tap('pad:right')],[4.5,tap('pad:down')],[5,tap('pad:left')],[6.5,tap('text=Grille')]]},
p_youtube:{ph:{page:'videos'},room:'videos',dur:11,ev:[[1,`document.querySelectorAll('.rmLine')[0]&&document.querySelectorAll('.rmLine')[0].scrollTo({left:0})`],[2.5,tap('.rmVid >> nth=0',`__tv.player={...DEMO.vids[0],...${JSON.stringify(PL)}};quickState&&quickState()`)],[7.5,tap('[aria-label=Pause]',`__tv.player.playing=false`)],[8.5,tap('[aria-label=Lecture]',`__tv.player.playing=true`)]]},
p_music:{ph:{page:'musique'},room:'musique',dur:8,ev:[[2,tap('.rmTiles button >> nth=4',`__tv.music={source:'spotify',title:'Clair de lune',detail:'Debussy',playing:true,shuffle:false,image:DEMO.K(2),progress:40000,duration:302000}`)]]},
p_photos:{ph:{page:'photos'},room:'photos',dur:7,ev:[[1.5,tap('.rmShots button >> nth=1')],[3.5,tap('[aria-label="Photo suivante"]')],[5.2,tap('[aria-label="Photo suivante"]')]]},
p_agenda:{ph:{page:'agenda'},room:'agenda',dur:5,ev:[[2.5,tap('.rmEvent >> nth=2')]]},
p_meteo:{ph:{page:'meteo'},room:'meteo',dur:5,ev:[]},
p_films:{ph:{page:'pourtoi'},tab:'films',dur:8,ev:[[2.5,`document.querySelector('main').scrollBy({top:330})`]]},
p_lights:{ph:{page:'maison'},room:'maison',dur:8,ev:[[.2,`document.querySelector('#homeBody .room').scrollIntoView()`]]},
p_claude:{ph:{page:'claude'},tab:'ai',dur:8,ev:[...'Un film court et beau pour ce soir ?'.split('').map((c,i,a)=>[.3+i*.036,`(()=>{const e=$('askInput');e.value=${JSON.stringify(a.slice(0,i+1).join(''))};e.dispatchEvent(new Event('input'))})()`]),[1.9,`ask('Un film court et beau pour ce soir ?');(()=>{const e=$('askInput');e.value='';e.dispatchEvent(new Event('input'))})()`]]},
};
const SHOTS=['t_home@2.8','t_tonight@4.8','t_films@2.8','t_music@4','t_lights@3','t_claude@7','t_weather@1','t_youtube@2','p_remote@.5','p_menus@1','p_music@5','p_lights@3','p_films@1','p_claude@7','p_youtube@1'];
(async()=>{const all=process.argv.length>2?process.argv.slice(2):SHOTS;fs.mkdirSync(AT+'docs/screenshots',{recursive:true});
const b=await chromium.launch();
for(const one of all){const [n,at]=one.split('@');const c=S[n],tv=n[0]==='t',dpr=tv?2:2;const errs=[],taps=[];
const p=await(await b.newContext({locale:'fr-FR',timezoneId:'Europe/Paris',viewport:tv?{width:960,height:540}:{width:390,height:844},deviceScaleFactor:dpr})).newPage();p.setDefaultTimeout(5000);p.on('pageerror',e=>errs.push(e.stack.slice(0,300)));p.on('console',m=>m.type()==='error'&&!/Failed to load/.test(m.text())&&errs.push(m.text().slice(0,300)));
await p.route('**/*',r=>{const u=new URL(r.request().url());if(u.host==='demo.local'||u.pathname.startsWith('/demo/')){const k=u.pathname.split('/').pop();return r.fulfill({path:OUT+'/'+(/^k\d/.test(k)?COVERS[k[1]]+'.jpg':k)})}
if(u.host==='fr.zappette.tv'){const f=AT+'tv/src/main/assets'+u.pathname;return fs.existsSync(f)?r.fulfill({path:f}):r.fulfill({status:404})}
if(u.host==='localhost:8090'||u.protocol==='file:')return r.continue();return r.fulfill({status:404,body:''})});
await p.addInitScript(DEMO);
if(tv&&!c.player){await p.addInitScript(()=>{window.__platform=()=>null});await p.goto('http://localhost:8090/?direct#'+c.page)}
else if(c.player){await p.addInitScript(()=>{window.YT={Player:function(id,o){let t=754,on=false,l=performance.now();const tick=()=>{const n=performance.now();if(on)t+=(n-l)/1000;l=n;requestAnimationFrame(tick)};requestAnimationFrame(tick);Object.assign(this,{getCurrentTime:()=>t,getDuration:()=>3120,getVideoLoadedFraction:()=>.4,getPlayerState:()=>on?1:2,playVideo(){on=true;o.events.onStateChange({data:1})},pauseVideo(){on=false;o.events.onStateChange({data:2})},seekTo(x){t=x}});for(const n of['setPlaybackRate','loadModule','unloadModule','setOption','loadVideoById'])this[n]=()=>{};setTimeout(()=>o.events.onReady({target:this}),20);
const cv=document.createElement('canvas');cv.width=1920;cv.height=1080;cv.style.cssText='position:absolute;inset:0;width:960px;height:540px';document.getElementById('video').append(cv);const x=cv.getContext('2d');let s=7;const R=()=>(s=s*16807%2147483647)/2147483647,B=Array.from({length:60},()=>[R()*1920,R()*1080,R()*3+1,R()*.6+.2]),J=[[1250,420,170,'#ff8fd0',0],[560,640,110,'#7ff0ff',2],[1640,760,80,'#ffd76a',4],[260,300,60,'#b68cff',5]];
const draw=()=>{requestAnimationFrame(draw);const q=t-754;const g=x.createLinearGradient(0,0,0,1080);g.addColorStop(0,'#0d5aa5');g.addColorStop(.5,'#07306f');g.addColorStop(1,'#020c26');x.fillStyle=g;x.fillRect(0,0,1920,1080);x.globalAlpha=.07;x.fillStyle='#9fe0ff';for(let i=0;i<5;i++){const a=200+i*330+Math.sin(q*.5+i)*60;x.beginPath();x.moveTo(a,-10);x.lineTo(a+130,-10);x.lineTo(a+430+Math.sin(q*.4+i*2)*80,1090);x.lineTo(a+60,1090);x.fill()}x.globalAlpha=1;
x.fillStyle='#041a45';x.beginPath();x.moveTo(0,1080);for(let i=0;i<=40;i++)x.lineTo(i*48,900+Math.sin(i*.5+q*.06)*40+Math.sin(i*1.3)*22);x.lineTo(1920,1080);x.fill();
for(const [jx,jy,z,c,f] of J){const pu=Math.sin(q*2.4+f),X=jx+Math.sin(q*.5+f)*40,Y=jy-q*14-pu*16,w=z*(1+pu*.09),h=z*(1.05-pu*.12);const r=x.createRadialGradient(X,Y,0,X,Y,z*3);r.addColorStop(0,c+'66');r.addColorStop(1,c+'00');x.fillStyle=r;x.fillRect(X-z*3,Y-z*3,z*6,z*6);x.strokeStyle=c;x.lineCap='round';for(let k=-3;k<=3;k++){x.lineWidth=z*.06;x.globalAlpha=.7;x.beginPath();x.moveTo(X+k*w*.25,Y);for(let u=1;u<=8;u++)x.lineTo(X+k*w*.25*(1-u*.03)+Math.sin(q*2.4+f-u*.7+k)*z*.05*u*.6,Y+u*z*.3);x.stroke()}x.globalAlpha=1;x.fillStyle=c;x.beginPath();x.moveTo(X-w,Y);x.bezierCurveTo(X-w,Y-h*1.35,X+w,Y-h*1.35,X+w,Y);x.quadraticCurveTo(X+w*.5,Y+h*.2,X,Y);x.quadraticCurveTo(X-w*.5,Y+h*.2,X-w,Y);x.fill();x.fillStyle='#ffffff55';x.beginPath();x.ellipse(X-w*.35,Y-h*.55,w*.22,h*.14,-.6,0,7);x.fill()}
x.fillStyle='#dff6ff';for(const [bx,by,r,v] of B){x.globalAlpha=v;x.beginPath();x.arc(bx+Math.sin(q+by)*8,((by-q*40*v)%1080+1080)%1080,r,0,7);x.fill()}x.globalAlpha=1;
x.fillStyle='#010818';x.beginPath();x.moveTo(0,1080);for(let i=0;i<=30;i++)x.lineTo(i*64,1010+Math.sin(i*.9+2)*28);x.lineTo(1920,1080);x.fill()};requestAnimationFrame(draw)}}});
await p.goto('https://fr.zappette.tv/player.html');await p.evaluate(()=>{__load({queue:DEMO.vids.map((v,i)=>({...v})).concat(DEMO.idea.slice(0,4)),index:0,sounds:'off'});window.onYouTubeIframeAPIReady&&onYouTubeIframeAPIReady()})}
else{await p.addInitScript(([st,s])=>{window.__tv={open:true,house:true,evening:false,check:'',weather:DEMO.weather,...s};const D={videos:DEMO.videos,videosIdeas:DEMO.ideas,music:DEMO.music,musicTracks:DEMO.tracks,agenda:DEMO.agenda,album:DEMO.album,weather:DEMO.weather,musicPlay:{name:'Séjour'}};
st.home={...st.home,...DEMO.home,plans:[]};const sh=l=>Object.fromEntries(l.map(x=>[x.number,x]));
window.ZappetteNative={call(id,m,a){const x=typeof a==='string'?JSON.parse(a):a||{};const r=m==='state'||m==='start'?st:m==='home'?JSON.parse(JSON.stringify(st.home)):m==='images'||m==='gallery'?[]:m==='pilotState'?(()=>{const t=JSON.parse(JSON.stringify(__tv)),n=performance.now();for(const[k,f,d]of[['player','at',1000],['music','progress',1]]){const o=__tv[k];if(o){if(o.__l===undefined)o.__l=n;if(o.playing)o[f]+=(n-o.__l)/d;o.__l=n;t[k][f]=o[f];delete t[k].__l}}return t})():m==='pilotRead'?{data:D[x.what]===undefined?'Fait.':D[x.what]}:m==='pilot'||m==='tvGo'?(m==='tvGo'&&(__tv.page=x.page||x.to||__tv.page),''):m==='later'?[]:m==='cinemaHome'?DEMO.films:m==='cinemaFind'?[DEMO.F[0],DEMO.F[1],DEMO.F[7]]:m==='film'?DEMO.film(x.id):m==='guide'?{shows:{}}:m==='picks'?[]:m==='ask'?{answer:DEMO.answer}:null;setTimeout(()=>__reply(id,true,r),m==='ask'?1300:20)}}},[base,c.ph]);
await p.goto('file://'+AT+'app/src/main/assets/index.html');await p.waitForTimeout(500);await p.evaluate(st=>__event('state',{...st,home:{...st.home,...DEMO.home,plans:[]}}),base);await p.waitForTimeout(800);
if(c.room)await p.click(`.qkMenus [data-page=${c.room}]`);if(c.tab){await p.evaluate(t=>show(t),c.tab)}}
await p.waitForTimeout(c.player?700:2200);if(c.pre)await p.evaluate(s=>{(0,eval)(s)},c.pre);await p.waitForTimeout(c.player?0:900);
await p.evaluate(()=>{document.fonts.ready;const t=document.querySelector('#toast');if(t)t.className=''});
await p.evaluate(()=>__freeze());const N=Math.round(at*FPS)+1,ev=c.ev.map(e=>[Math.round(e[0]*FPS),e[1]]);
for(let i=0;i<N;i++){for(const[at,e]of ev)if(at===i){try{if(typeof e==='string')await p.evaluate(s=>{const r=(0,eval)(s);return r instanceof Element?(r.ok?r.ok():0,1):0},e);else{let box;if(e.tap.startsWith('pad:')){box=await p.evaluate(()=>{const e=document.querySelector('#rmBar .pad,.rmPad,.qkPad');const r=e.getBoundingClientRect();return{x:r.x,y:r.y,width:r.width,height:r.height}});const d={right:[.88,.5],left:[.12,.5],down:[.5,.88],up:[.5,.12]}[e.tap.slice(4)];taps.push([i/FPS,box.x+box.width*d[0],box.y+box.height*d[1]])}
else{const l=p.locator(e.tap).locator('visible=true').first();box=await l.boundingBox();taps.push([i/FPS,box.x+box.width/2,box.y+Math.min(box.height/2,60)]);await l.evaluate(x=>{x.dispatchEvent(new PointerEvent('pointerdown',{bubbles:true}));x.dispatchEvent(new PointerEvent('pointerup',{bubbles:true}));x.click()})}if(e.then)await p.evaluate(s=>{(0,eval)(s)},e.then)}}catch(x){errs.push(at/FPS+' '+JSON.stringify(e).slice(0,80)+' '+String(x).slice(0,200))}}
await p.evaluate(()=>__step(1000/30));if(ev.some(([a])=>i-a>=0&&i-a<4))await new Promise(r=>setTimeout(r,60));
}
await p.screenshot({path:AT+'docs/screenshots/'+n.replace('t_','tv-').replace('p_','phone-')+'.jpg',type:'jpeg',quality:85});
console.log(n,errs.length?errs:'ok');await p.context().close()}
await b.close()})();
