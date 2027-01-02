// Measure media on the receiving peer. Never rely on async predicates being
// polled by a browser automation library. This test never contacts OpenAI.
const {chromium}=require('playwright');
const assert=require('node:assert/strict');
const path=require('node:path');
async function measure(browser,html){
 const page=await browser.newPage();
 try{
  await page.route('**/*',r=>r.fulfill({path:path.resolve(html)}));
  await page.addInitScript(()=>{
   window.Walk={
    connected(){window.up=true},lost(id,reason){window.failure=reason},
    output(){},remember(){},stop(){},answerFailed(){},videoFailed(){window.failure='video'},
    async offer(id,sdp){
     const remote=window.remote=new RTCPeerConnection();
     window.nonSilent=0;
     remote.ontrack=({track})=>{
      const el=document.createElement(track.kind);
      el.muted=track.kind==='video';el.srcObject=new MediaStream([track]);
      document.body.append(el);el.play();
      if(track.kind!=='audio')return;
      // Pull decoded samples, including on Chromium builds that do not update
      // totalAudioEnergy for muted MediaStreams.
      const ctx=window.reader=new AudioContext();
      const src=window.source=ctx.createMediaStreamSource(el.srcObject);
      const node=window.processor=ctx.createScriptProcessor(1024,1,1);
      node.onaudioprocess=e=>{
       if(e.inputBuffer.getChannelData(0).some(v=>Math.abs(v)>.005))window.nonSilent++;
      };
      src.connect(node);node.connect(ctx.destination);ctx.resume();
     };
     remote.ondatachannel=({channel})=>{window.control=channel;channel.send('{"type":"session.started"}')};
     await remote.setRemoteDescription({type:'offer',sdp});
     await remote.setLocalDescription(await remote.createAnswer());
     if(remote.iceGatheringState!=='complete')await new Promise(resolve=>{
      remote.onicegatheringstatechange=()=>{if(remote.iceGatheringState==='complete')resolve()}
     });
     await hub('answer',JSON.stringify({id,sdp:remote.localDescription.sdp}));
    }
   };
  });
  await page.goto('https://appassets.androidplatform.net/hub.html');
  await page.evaluate(()=>hub('open',JSON.stringify({id:42,live:true,video:true})));
  await page.waitForFunction(()=>window.up);
  const read=async()=>page.evaluate(async()=>{
   let packets=0,energy=0,frames=0;
   for(const r of (await remote.getStats()).values()){
    if(r.type!=='inbound-rtp')continue;
    if(r.kind==='audio'){packets+=r.packetsReceived;energy+=r.totalAudioEnergy}
    if(r.kind==='video')frames+=r.framesDecoded||0;
   }
   return {packets,energy,frames,audible:window.nonSilent,error:window.failure};
  });
  await page.waitForTimeout(600);
  const a=await read();
  await page.waitForTimeout(2000);
  const b=await read();
  await page.evaluate(()=>{
   const pcm=Int16Array.from({length:9600},(_,i)=>Math.round(6000*Math.sin(i/5)));
   hub('question',JSON.stringify({id:42,question:1,pcm:btoa(String.fromCharCode(...new Uint8Array(pcm.buffer)))}));
   const c=document.createElement('canvas'),ctx=c.getContext('2d');
   window.frames=setInterval(()=>{
    ctx.fillStyle=Date.now()%2?'red':'blue';ctx.fillRect(0,0,300,150);
    liveFrame(42,c.toDataURL('image/jpeg').split(',')[1]);
   },300);
  });
  await page.waitForTimeout(1700);
  const c=await read();
  await page.waitForTimeout(2000);
  const d=await read();
  console.log(html,JSON.stringify([a,b,c,d]));
  return {a,b,c,d};
 }finally{await page.close()}
}
(async()=>{
 const browser=await chromium.launch({executablePath:process.env.CHROMIUM,args:['--autoplay-policy=no-user-gesture-required']});
 try{
  await measure(browser,'previous.html');
  const {a,b,c,d}=await measure(browser,'app/src/main/assets/live/hub.html');
  assert(!d.error);
  assert(b.packets>a.packets+20 && b.audible===0,'no continuous silent uplink before question');
  assert(c.audible>0,'question missing');
  assert(d.packets>c.packets+20 && d.audible===c.audible,'no return to silence after question');
  assert(d.frames>=2,'remote peer did not decode video');
  console.log('PASS RTP before and after the question with decoded video');
 }finally{await browser.close()}
})().catch(err=>{console.error(err);process.exitCode=1});
