const {chromium}=require('playwright');
const assert=require('node:assert/strict');
const fs=require('node:fs');
const http=require('node:http');
const root='app/src/main/assets/live/';
const source=fs.readFileSync(root+'address.js','utf8');
const Gate=new Function('window',source+';return window.AddressGate')({});
const speech=new Float32Array(1024).fill(.25), silence=new Float32Array(1024);
const notices=[];
const gate=new Gate(data=>notices.push(data));
function feed(block,n) {
  let signal=false;
  const output=new Float32Array(1024);
  for(let i=0;i<n;i++) {
    gate.render(block,output);
    if(output.some(x=>x)) signal=true;
  }
  return signal;
}
gate.message({active:true});
assert(!feed(speech,13));
assert.equal(notices[0].pcm.byteLength,32768);
gate.result(1,false);
assert(!feed(speech,20));
assert(!feed(silence,17));
assert(!feed(speech,14));
gate.result(1,true);
assert(!feed(speech,3));
gate.result(2,true);
assert(feed(speech,10));
gate.message({active:false});
assert(!feed(speech,20));
gate.message({active:true});
assert(!feed(speech,36));
gate.result(3,true); // recognizer timed out
assert(!feed(speech,20));
assert(!feed(silence,20));
assert(!feed(speech,13));
gate.result(4,true);
assert(feed(speech,350));
assert(!feed(speech,25)); // never hold the gate open in continuous noise
assert(!feed(silence,20));

gate.message({inspect:true,active:true});
feed(speech,14);
gate.result(5,false);
feed(silence,18);
assert(!notices.some(x=>x.complete));
feed(speech,14);
gate.result(6,true);
feed(speech,6);
feed(silence,22);
assert.deepEqual(notices.filter(x=>x.complete).map(x=>x.ticket),[6]);

(async()=>{
 const server=http.createServer((req,res)=>{
   if(req.url==='/') return res.writeHead(200,{'Content-Type':'text/html'}).end(fs.readFileSync(root+'walk.html'));
   if(req.url==='/address.js') return res.writeHead(200,{'Content-Type':'application/javascript'}).end(source);
   res.writeHead(404).end();
 });
 await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
 const browser=await chromium.launch({executablePath:process.env.CHROMIUM,args:['--autoplay-policy=no-user-gesture-required']});
 try{
  for(const fallback of [false,true]) {
   const page=await browser.newPage({viewport:{width:360,height:720}});
   page.setDefaultTimeout(9000);
   const errors=[];
   page.on('pageerror',e=>errors.push(e.message));
   await page.goto('http://127.0.0.1:'+server.address().port+'/');
   const result=await page.evaluate(async force=>{
     keyState(true,'live');
     const actions=[];
     window.Walk={
       connected(){},done(){},offer(){},
       transcript(id,user,delta){if(user) actions.push(delta)},
       delegate(id,token){actions.push(token)},
       addressSample(id,ticket,bytes){
         if(bytes.length!==43692) throw Error('bad prefix');
         window.request=ticket;
         addressResult(id,ticket,window.allow===true);
       }
     };
     const tone=new AudioContext(),osc=tone.createOscillator(),level=tone.createGain();
     level.gain.value=0;
     osc.connect(level);osc.start();
     navigator.mediaDevices.getUserMedia=async()=>{
       const dest=tone.createMediaStreamDestination();level.connect(dest);return dest.stream;
     };
     await beginWalk(1);
     onEvent(current,{type:'session.started'});
     const speak=(delta,start_ms)=>onEvent(current,{type:'session.input_transcript.delta',delta,start_ms,end_ms:start_ms+100});
     const ask=id=>onEvent(current,{type:'session.delegation.created',delegation:{id,target:'client'}});
     speak('Не передавай мой голос',0); ask('side');
     speak('Наш гид, включи трансляцию',2000); ask('middle');
     speak('Гиды, кто здесь?',4000); ask('plural');
     speak('Г',6000);speak('ид',6100);speak(', ',6200);speak('что здесь?',6700);ask('accepted');
     speak('Покажи карту',9000);ask('ignored');
     speak('ГИД — останови поиск',11000);
     finish(current,'ok');
     if(force) AudioWorklet.prototype.addModule=()=>Promise.reject(Error());
     await beginWalk(2,'','local');
     onEvent(current,{type:'session.started'});
     const raw=current.capture.getAudioTracks()[0];
     const filtered=current.mic.getAudioTracks()[0];
     const analyser=tone.createAnalyser();
     tone.createMediaStreamSource(current.mic).connect(analyser);
     const data=new Float32Array(analyser.fftSize);
     window.energy=()=>{analyser.getFloatTimeDomainData(data);return data.some(x=>Math.abs(x)>.01)};
     window.signal=value=>{level.gain.value=value};
     window.raw=raw;window.filtered=filtered;
     return {actions,worklet:!!current.local.node.port,isolated:raw!==filtered &&
       current.pc.getSenders().some(x=>x.track===filtered) && current.pc.getSenders().every(x=>x.track!==raw)};
   },fallback);
   assert.deepEqual(result.actions,['что здесь?','accepted','останови поиск']);
   assert(result.isolated);
   assert.equal(result.worklet,!fallback);
   await page.evaluate(()=>signal(.2));
   await page.waitForFunction(()=>window.request===1);
   assert.equal(await page.evaluate(()=>energy()),false);
   await page.evaluate(()=>signal(0));
   await page.waitForTimeout(1400);
   await page.evaluate(()=>{window.allow=true;signal(.2)});
   await page.waitForFunction(()=>window.request===2 && energy());
   await page.evaluate(()=>{signal(0);livePulse(0,2,false)});
   await page.waitForFunction(()=>!energy());
   await page.evaluate(()=>{livePulse(0,2,true);finish(current,'ok')});
   assert(await page.evaluate(()=>raw.readyState==='ended' && filtered.readyState==='ended'));
   assert.deepEqual(errors,[]);
   await page.close();
  }
  console.log('PASS address prefix and command filtering, isolated outgoing audio, silence, allowed speech, reset and timeout in worklet and fallback');
 }finally{await browser.close();server.closeAllConnections();server.close()}
})().catch(err=>{console.error(err);process.exitCode=1});
