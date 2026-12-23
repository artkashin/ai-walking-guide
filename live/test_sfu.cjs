// Real encoded audio transforms. Two local synthetic tracks replace Live and the microphone.
const {chromium}=require('playwright');
const assert=require('node:assert/strict');
const fs=require('node:fs');
const http=require('node:http');
(async()=>{
  const browser=await chromium.launch({executablePath:process.env.CHROMIUM,args:['--autoplay-policy=no-user-gesture-required']});
  const server=http.createServer((req,res)=>{
    const worker=req.url==='/sfu-worker.js';
    res.writeHead(200,{'Content-Type':worker?'application/javascript':'text/html'});
    res.end(fs.readFileSync('app/src/main/assets/live/'+(worker?'sfu-worker.js':'walk.html')));
  });
  try {
    await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
    const page=await browser.newPage({viewport:{width:360,height:720}});
    page.on('pageerror',e=>console.error(e.message));
    if(process.env.LEGACY) await page.addInitScript(()=>Object.defineProperty(window,'RTCRtpScriptTransform',{value:undefined}));
    await page.goto('http://127.0.0.1:'+server.address().port+'/');
    await page.selectOption('#groupTransport','sfu');
    const config={iceServers:[]};
    const result=await page.evaluate(async cfg=>{
      const wait=ms=>new Promise(resolve=>setTimeout(resolve,ms));
      const ctx=new AudioContext();
      await ctx.resume();
      const tone=f=>{
        const src=ctx.createOscillator(),dest=ctx.createMediaStreamDestination();
        src.frequency.value=f;
        src.connect(dest);src.start();
        return dest.stream;
      };
      const mic=tone(440),voice=tone(770);
      groupMode(0,0,'guide',true);
      const pc=livePeer(cfg),other=new RTCPeerConnection(cfg);
      const counts={},errors=[];
      window.Walk={
        groupOpus(id,epoch,kind,t,data) {
          if(id!==7 || !isFinite(t) || !atob(data).length) errors.push('bad bridge frame');
          const key=epoch+'-'+kind;
          counts[key]=(counts[key]||0)+1;
        },groupFailure(epoch){errors.push(epoch)}
      };
      current={pc,id:7,mic,started:true};
      prepareOpus(current,pc.addTrack(mic.getAudioTracks()[0],mic));
      other.addTrack(voice.getAudioTracks()[0],voice);
      pc.ontrack=({track})=>by('audio').srcObject=new MediaStream([track]);
      const negotiate=async(from,to,description)=>{
        await from.setLocalDescription(description);
        if(from.iceGatheringState!=='complete') await new Promise(resolve=>{
          from.onicegatheringstatechange=()=>{if(from.iceGatheringState==='complete')resolve()};
        });
        await to.setRemoteDescription(from.localDescription);
      };
      await negotiate(pc,other,await pc.createOffer());
      await negotiate(other,pc,await other.createAnswer());
      for(let i=0;i<80 && pc.connectionState!=='connected';i++) await wait(100);
      if(pc.connectionState!=='connected') throw Error('local ICE unavailable');
      await wait(200);
      groupMode(7,1,'guide',true);
      await wait(1100);
      groupMode(7,2,'mixed',true);
      await wait(1000);
      groupMode(0,3,'private',true);
      const before=JSON.stringify(counts);
      await wait(350);
      const privateSilent=before===JSON.stringify(counts);
      groupMode(7,4,'guide',true);
      await wait(700);
      const noPCM=groupTap===null;
      pc.close();other.close();current.relays?.forEach(w=>w.terminate());
      await ctx.close();
      return {counts,errors,noPCM,privateSilent};
    },config);
    console.log(result);
    assert.deepEqual(result.errors,[]);
    assert(result.noPCM && result.privateSilent);
    assert.deepEqual(Object.keys(result.counts).sort(),['1-0','2-0','2-1','4-0']);
    assert(Object.values(result.counts).every(n=>n>5));
    console.log('PASS original Opus transforms, separate microphone, private pause, guide-only resume');
  } finally {server.close();await browser.close()}
})().catch(err=>{console.error(err);process.exitCode=1});
