// Local WebRTC peer, generated video and a tone. No credentials or external calls.
const {chromium}=require('playwright');
const assert=require('node:assert/strict');
const path=require('node:path');
(async()=>{
 const browser=await chromium.launch({executablePath:process.env.CHROMIUM,
   args:['--use-fake-device-for-media-stream','--use-fake-ui-for-media-stream','--autoplay-policy=no-user-gesture-required']});
 try {
  const page=await browser.newPage({viewport:{width:360,height:740}});
  const errors=[];
  page.on('pageerror',e=>{errors.push(e.message);console.error(e.message)});
  await page.route('**/*',r=>r.fulfill({path:path.resolve('app/src/main/assets/live',
    r.request().url().endsWith('.js')?'group-processor.js':'walk.html')}));
  await page.addInitScript(()=>{
    window.blocks=0;
    window.Walk={
      startEdition(...args){window.args=args},
      connected(id){groupMode(id,5,'guide');groupStatus('guide','Группа');window.up=true},
      groupFrame(id,epoch,encoded){
        if(id===11 && epoch===5 && atob(encoded).length>100) window.blocks++;
      },
      groupFailure(){throw Error('group failed')},
      stopGlasses(){window.videoStopped=true},done(){window.done=true},transcript(){},
      async offer(id,sdp){
        const peer=window.peer=new RTCPeerConnection();
        const audio=window.tone=new AudioContext(),out=audio.createMediaStreamDestination();
        const osc=audio.createOscillator();osc.connect(out);osc.start();await audio.resume();
        peer.addTrack(out.stream.getAudioTracks()[0],out.stream);
        peer.ondatachannel=({channel})=>{
          window.channel=channel;
          channel.onmessage=({data})=>{
            if(JSON.parse(data).type==='session.close') channel.send(JSON.stringify({type:'session.closed'}));
          };
          channel.send(JSON.stringify({type:'session.started'}));
        };
        await peer.setRemoteDescription({type:'offer',sdp});
        await peer.setLocalDescription(await peer.createAnswer());
        if(peer.iceGatheringState!=='complete') await new Promise(resolve=>{
          peer.onicegatheringstatechange=()=>{if(peer.iceGatheringState==='complete')resolve()};
        });
        await answer(id,peer.localDescription.sdp,'');
      }
    };
  });
  await page.goto('https://appassets.androidplatform.net/walk.html');
  await page.evaluate(()=>{liveEdition('0.5.4-build-123',false);keyState(true,'local')});
  assert.equal(await page.locator('button:visible').count(),1);
  assert(!await page.isChecked('#broadcast'));
  await page.check('#broadcast');
  await page.click('#start');
  assert.deepEqual(await page.evaluate(()=>window.args),[true,false,true,true]);
  await page.evaluate(()=>beginWalk(11,'','live',0,true,false,false,false));
  await page.waitForFunction(()=>window.up);
  await page.evaluate(()=>{
    const c=document.createElement('canvas'),ctx=c.getContext('2d');
    window.feedTimer=setInterval(()=>{
      ctx.fillStyle=Date.now()%2?'red':'blue';ctx.fillRect(0,0,300,150);
      glassesFrame(11,c.toDataURL('image/jpeg').split(',')[1],'{"age":0}');
    },350);
    current.began-=190000;tick(current);
    channel.send(JSON.stringify({type:'session.input_transcript.delta',delta:'Гид, дом?'}));
  });
  await page.waitForFunction(()=>document.querySelector('#status').textContent.includes('Жду ответ'));
  await page.waitForFunction(async()=>window.blocks>2 && [...(await peer.getStats()).values()]
    .some(r=>r.type==='inbound-rtp' && r.kind==='video' && r.framesDecoded>=2));
  await page.evaluate(()=>channel.send(JSON.stringify({type:'session.output_transcript.delta',delta:'Ответ'})));
  await page.waitForFunction(()=>document.querySelector('#status').textContent.includes('Получаю'));
  await page.evaluate(()=>clearInterval(window.feedTimer));
  await page.click('#stop');
  await page.waitForFunction(()=>window.done && window.videoStopped);
  assert(await page.isHidden('#group'));
  assert(await page.isVisible('#start'));
  assert.deepEqual(errors,[]);
  console.log('PASS Live edition: one button, decoded video, group audio, wait feedback, teardown');
 } finally {await browser.close()}
})().catch(err=>{console.error(err);process.exitCode=1});
