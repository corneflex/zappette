// Phone and TV stay in sync: reloads, lost answers, no endless loading.
const { chromium } = require('playwright');const fs=require('fs');setTimeout(()=>{console.log('TIMEOUT failed 1');process.exit(1)},75000).unref();
let bad=0;const X=(n,ok,x='')=>{if(!ok)bad++;console.log(ok?'ok  ':'FAIL',n,ok?'':JSON.stringify(x))};
(async()=>{const b=await chromium.launch(),errs=[];
const base=JSON.parse(fs.readFileSync((process.env.CHECKS_DIR||'/tmp/zappette-checks')+'/phone_state.json'));base.pilot=true;base.tv={...base.tv,link:'CONNECTED',on:true,app:'fr.zappette.tv',appName:'Zappette',name:'Séjour',host:'192.168.1.20',volume:14,volumeMax:50};
base.home.ready=true;base.home.devices=[{id:'l1',name:'Cuisine',room:'Cuisine',light:true,lamp:true,on:false,via:true,known:true,feeds:[],dims:true,bright:50,hue:0,saturation:0,warmth:50}];
const S={open:true,house:true,check:'1',page:'accueil',scene:'auto',sound:'real',evening:false,weather:{city:'Lyon',temp:3,code:1,day:true,days:[]},glow:{id:'a',name:'x',ms:1},lyrics:{on:true,lag:0,found:'yes'},music:{source:'spotify',title:'Morceau 0',detail:'Artiste 0',playing:true,shuffle:false,device:'Séjour',elsewhere:false,image:'',progress:14e4,duration:2e5}};
const day={date:'2026-12-31',code:1,max:5,min:0};
const D={videos:{resume:[{id:'aaaaaaaaaaa',title:'Reprise',channel:'C',at:10,part:.2}],lists:[],follows:[]},videosIdeas:[],agenda:{events:[]},album:{photos:[]},weather:{city:'Lyon',temp:3,code:1,day:true,hours:[],days:[day,day,day]},musicTracks:[{uri:'t:1',title:'Un',detail:'A',duration:2e5}],musicDevices:[]};
const open=async()=>{const p=await(await b.newContext({locale:'fr-FR',viewport:{width:390,height:844},hasTouch:true})).newPage();p.setDefaultTimeout(4000);p.on('pageerror',e=>errs.push(e.stack.slice(0,300)));
await p.route(/^https/,r=>r.abort());
await p.addInitScript(([st,s,d])=>{window.__log=[];window.S=s;window.D=d;window.MUTE=null;window.N=0;window.LATE=20;window.HOME=JSON.parse(JSON.stringify(st.home));window.FAIL=null;localStorage.setItem('follow','oui');window.ZappetteNative={call(id,m,a){const x=typeof a==='string'?JSON.parse(a):a||{};__log.push([m,x.what||x.do||x.to||'',Date.now()]);
 if(MUTE&&MUTE.includes(m))return;
 const v=m==='state'||m==='start'?st:m==='pilotState'?JSON.parse(JSON.stringify(S)):m==='pilotRead'?{data:x.what==='music'?{playlists:[{uri:'p:'+(++N),kind:'playlist',title:'Liste '+N,detail:'',image:''}],recent:[],top:[],albums:[]}:x.what==='musicQueue'?{id:1,track:{uri:'t:0',title:'Morceau 0'},items:[{uri:'t:1',title:'Un',detail:''},{uri:'t:2',title:'Deux',detail:''}],more:0}:D[x.what]===undefined?'Fait.':D[x.what]}:m==='accounts'?{musique:true}:m==='home'?JSON.parse(JSON.stringify(HOME)):m==='cinemaHome'?{rows:[],kept:[]}:['later','logos'].includes(m)?[]:m==='musicHand'||m==='pilot'?'Fait.':null;
 setTimeout(()=>FAIL===m?__reply(id,false,'Non.'):__reply(id,true,v),m==='pilotState'?LATE:20)}}},[base,S,D]);
await p.goto('file://'+require('path').resolve(__dirname,'../app/src/main/assets/index.html'));await p.waitForTimeout(400);await p.evaluate(st=>__event('state',st),base);await p.waitForTimeout(500);return p};
const go=async(p,r)=>{await p.evaluate(r=>openRoom(r),r);await p.waitForTimeout(250)};
const n=(p,w)=>p.evaluate(w=>__log.filter(l=>l[1]===w).length,w);
const waits=p=>p.evaluate(()=>[...document.querySelectorAll('#rmBody .wait, #rmBody [class*=ait]')].length);
const back=p=>p.evaluate(()=>document.dispatchEvent(new Event('visibilitychange')));
const parts=[
async()=>{const p=await open(); // passage au téléphone
 await go(p,'musique');const w0=await waits(p);X('musique affichée',w0===0,w0);await p.evaluate(()=>{beaming=true;drawBeam()});
 await p.evaluate(()=>{FAIL='musicHand'});await p.click('[aria-label="Continuer sur ce téléphone"]');await p.waitForTimeout(300);X('refus : bouton TV et liste intacts',await p.evaluate(()=>beaming&&!!roomData.music));
 await p.evaluate(()=>{FAIL=null});await p.click('[aria-label="Continuer sur ce téléphone"]');await p.evaluate(()=>{S.music.elsewhere=true;S.music.device='Mon téléphone'});await p.waitForTimeout(500);
 X('pas de chargement infini',await waits(p)===0&&await p.evaluate(()=>!!roomData.music.data));X('icône TV éteinte',await p.evaluate(()=>!beaming&&![...document.querySelectorAll('.beam')].some(x=>x.classList.contains('on')||x.getAttribute('aria-pressed')==='true')));
 await p.waitForTimeout(2000);X('propose le retour sur la TV',await p.isVisible('[aria-label="Continuer sur la TV"]'));X('dit où ça joue',(await p.textContent('#rmHead')).includes('Mon téléphone'),await p.textContent('#rmHead'));
 // une playlist ouverte pendant le changement
 await p.evaluate(()=>openSound({uri:'p:x',kind:'playlist',title:'X',detail:'',image:''}));await p.waitForTimeout(200);await p.evaluate(()=>{freeRoom('musique')});await p.waitForTimeout(300);X('playlist ouverte relue',await p.evaluate(()=>document.querySelector('#rmBody').textContent.includes('Un')&&!!roomData['sound:p:x'].data));
 await p.evaluate(()=>{openQueue()});await p.waitForTimeout(200);await p.evaluate(()=>{freeRoom('musique')});await p.waitForTimeout(300);X('suite ouverte relue',(await p.textContent('#rmBody')).includes('Deux'));
 await p.evaluate(()=>{queueEdit();loadRoom()});await p.waitForTimeout(200);X('un brouillon n’est pas relu',await p.evaluate(()=>!!queueDraft));},
async()=>{const p=await open(); // retour dans l'appli
 for(const [r,k,w] of [['videos','mine','videos'],['musique','music','music'],['agenda','agenda','agenda'],['photos','album','album'],['meteo','weather','weather']]){await go(p,r);const c=await n(p,w);await p.evaluate(k=>{roomData[k].at=1},k);await back(p);await p.waitForTimeout(150);X('retour : '+r+' relu',await n(p,w)===c+1,[c,await n(p,w)]);
  await p.evaluate(k=>{delete roomData[k];drawRoom()},k);await p.waitForTimeout(200);X('écran vidé : '+r+' se recharge seul',await p.evaluate(k=>!!(roomData[k]||{}).data,k));}
 await p.evaluate(()=>{roomRead.limit=600;MUTE=['pilotRead'];for(const k in roomData)delete roomData[k];drawRoom()});await p.waitForTimeout(1000);X('sans réponse : un message, pas d’attente sans fin',(await p.textContent('#rmBody')).includes('Réessayer'));
 await p.evaluate(()=>{MUTE=null});await p.click('text=Réessayer');await p.waitForTimeout(300);X('réessayer recharge',!(await p.textContent('#rmBody')).includes('Réessayer'));
 await go(p,'meteo');const c=await n(p,'weather');await p.evaluate(()=>{S.weather.city='Brest'});await p.waitForTimeout(2300);X('ville changée sur la TV',await n(p,'weather')===c+1);
 await go(p,'videos');const v=await n(p,'videos');await p.evaluate(()=>{S.player={id:'bbbbbbbbbbb',title:'V',playing:true,at:1,duration:100}});await p.waitForTimeout(2300);X('vidéo lancée sur la TV : « Reprendre » relu',await n(p,'videos')===v+1,[v,await n(p,'videos')]);},
async()=>{const p=await open(); // commandes et réponses en vol
 await go(p,'musique');await p.waitForTimeout(100);await p.evaluate(()=>{LATE=500;tvAsking=0;tvHeld=0;readTv()});await p.click('#rmNow [aria-label=Pause]');await p.waitForTimeout(100);
 const seen=[];await p.evaluate(()=>{setTimeout(()=>{S.music.playing=false},150)});for(let i=0;i<12;i++){seen.push(await p.evaluate(()=>tvNow.music.playing));await p.waitForTimeout(120)}X('pause : jamais défaite par une vieille réponse',seen.every(x=>!x),seen);
 await p.evaluate(()=>{LATE=20;window.OLD=S;S={open:false,silent:true}});await p.waitForTimeout(2200);X('une réponse perdue garde l’écran',await p.evaluate(()=>tvNow.open));await p.evaluate(()=>{S=OLD});await p.waitForTimeout(2100);X('puis reprend',await p.evaluate(()=>tvNow.open&&tvMissed===0));
 await p.evaluate(()=>{S={open:false,silent:true}});await p.waitForTimeout(6600);X('trois de suite : la TV est partie',await p.evaluate(()=>!tvNow.open));},
async()=>{const p=await open(); // maison, films, radio
 await p.evaluate(()=>show('home'));await p.waitForTimeout(300);const c=await n(p,'');const h=()=>p.evaluate(()=>__log.filter(l=>l[0]==='home').length);const h0=await h();
 await p.evaluate(()=>{homeAsked=0;HOME.devices[0].on=true;S.evening=true});await p.waitForTimeout(2400);X('soirée film lancée sur la TV : lampes relues',await h()>h0,[h0,await h()]);X('la lampe se voit allumée',await p.evaluate(()=>state.home.devices[0].on));
 await p.evaluate(()=>show('films'));await p.waitForTimeout(300);await p.evaluate(()=>{filmPages={x:1};__event('marks',{})});await p.waitForTimeout(100);X('films : la liste repart à neuf',await p.evaluate(()=>!filmPages.x));
 await p.evaluate(()=>{S.music={source:'radio',title:'France Inter',detail:'',playing:true}});await p.evaluate(()=>show('radio'));await p.waitForTimeout(2400);X('radio de la TV affichée',(await p.textContent('#radioNow')).includes('France Inter'),await p.textContent('#radioNow'));
 await p.click('[aria-label="Arrêter la radio"]');await p.waitForTimeout(100);X('arrêter agit sur la TV',await p.evaluate(()=>__log.some(l=>l[0]==='pilot'&&l[1]==='music')));}];
await Promise.all(parts.map((f,i)=>f().catch(e=>{bad++;console.log('FAIL part',i,String(e).slice(0,400))})));
console.log(errs.join('\n')||'no errors','failed',bad);await b.close();process.exit(bad||errs.length?1:0)})();
