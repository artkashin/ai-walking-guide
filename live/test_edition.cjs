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
    r.request().url().endsWith('.js')?'group-processor.js':'hub.html')}));
  await page.addInitScript(()=>{
    window.blocks=0;window.positions=[];window.outputFrames=0;
    window.Walk={
      stop(){window.stopped=true}, lost(id,reason){throw Error('lost '+reason)},
      playPcm(id,rate,seq,base64){
        if(id!==11 || rate<16000 || atob(base64).length!==4096)return false;
        if(seq>0)window.outputFrames++;
        return true;
      },
      output(id,on){window.playing=on},remember(){},videoFailed(){throw Error('video failed')},
      connected(id){groupMode(id,5,'guide');groupStatus('guide','Группа');window.up=true},
      groupFrame(id,epoch,encoded){
        if(id===11 && epoch===5 && atob(encoded).length>100) window.blocks++;
      },
      groupFailure(){throw Error('group failed')},
      stopGlasses(){window.videoStopped=true},done(){window.done=true},transcript(){},
      async offer(id,sdp){
        const peer=window.peer=new RTCPeerConnection();
        const audio=window.tone=new AudioContext(),out=audio.createMediaStreamDestination();
        const osc=audio.createOscillator();osc.connect(out);window.greet=()=>osc.start();await audio.resume();
        peer.addTrack(out.stream.getAudioTracks()[0],out.stream);
        peer.ondatachannel=({channel})=>{
          window.channel=channel;
          channel.onmessage=({data})=>{
            const event=JSON.parse(data);
            if(event.type==='session.instructions.append' && event.content.includes('я здесь')) window.comment=true;
            if(event.type==='session.thinking.append' && event.content.startsWith('GPS')){
              window.positions.push(event);
              channel.send(JSON.stringify(positions.length===1?
                {type:'error',error:{code:'context_injection_incomplete',event_id:event.event_id}}:
                {type:'session.thinking.appended',client_event_id:event.event_id}));
            }
          };
          channel.send(JSON.stringify({type:'session.started'}));
        };
        await peer.setRemoteDescription({type:'offer',sdp});
        await peer.setLocalDescription(await peer.createAnswer());
        if(peer.iceGatheringState!=='complete') await new Promise(resolve=>{
          peer.onicegatheringstatechange=()=>{if(peer.iceGatheringState==='complete')resolve()};
        });
        await hub('answer',JSON.stringify({id,sdp:peer.localDescription.sdp}));
      }
    };
  });
  await page.goto('https://appassets.androidplatform.net/hub.html');
  await page.evaluate(()=>{
    hub('init',JSON.stringify({model:'LIVE',photos:true,group:true}));
    return hub('open',JSON.stringify({id:11,live:true,video:true}));
  });
  // An absent camera cannot prevent the first audible response or group broadcast.
  await page.waitForFunction(()=>window.up);
  // A connected data channel by itself did not prove the input timeline ran.
  await page.waitForFunction(async()=>[...(await peer.getStats()).values()]
    .some(r=>r.type==='inbound-rtp' && r.kind==='audio' && r.packetsReceived>12 && r.totalAudioEnergy===0));
  const readPackets=()=>page.evaluate(async()=>[...(await peer.getStats()).values()]
    .find(r=>r.type==='inbound-rtp' && r.kind==='audio').packetsReceived);
  const initial=await readPackets();
  await page.waitForFunction(async n=>[...(await peer.getStats()).values()]
    .some(r=>r.type==='inbound-rtp' && r.kind==='audio' && r.packetsReceived>n+30 && r.totalAudioEnergy===0),initial);
  console.log('PASS digital silence before the wake word, RTP received',initial,await readPackets());
  assert(await page.evaluate(()=>!window.outputFrames && active.silence.offset.value===0));
  await page.evaluate(()=>window.greet());
  await page.waitForFunction(()=>window.outputFrames>2 && window.blocks>=3 && window.playing);
  assert(await page.isHidden('#preview'));
  await page.evaluate(()=>{
    hub('position',JSON.stringify({id:11}));
    channel.send(JSON.stringify({type:'error',error:{message:'Context injection incomplete'}}));
  });
  await page.waitForFunction(()=>document.querySelector('#rtIssue').textContent.includes('не весь контекст'));
  assert(await page.evaluate(()=>!active.position && active.ready));
  await page.evaluate(()=>{
    const update={id:11,gps:{latitude:55.67,longitude:12.58},osm:{places:[{name:'Дания🇩🇰'.repeat(120)}]}};
    hub('position',JSON.stringify(update));
    update.gps.age_s=2;
    hub('position',JSON.stringify(update));
  });
  await page.waitForFunction(()=>document.querySelector('#rtIssue').textContent.includes('не подтвердил'));
  const before=await page.evaluate(()=>window.blocks);
  await page.waitForFunction(()=>positions.length===2 && !active.pendingGps && !document.querySelector('#rtIssue').textContent);
  assert(await page.evaluate(n=>window.blocks>n && positions.every(p=>new TextEncoder().encode(p.content).length<=480)
     && positions[0].event_id!==positions[1].event_id,before));
  console.log('PASS incomplete context: session retained, group audio continues, one GPS retry acknowledged');
  await page.evaluate(()=>hub('question',JSON.stringify({id:11,question:1,acknowledge:true})));
  await page.waitForFunction(()=>window.comment);
  await page.evaluate(()=>{
    const c=document.createElement('canvas'),ctx=c.getContext('2d');
    window.feedTimer=setInterval(()=>{
      ctx.fillStyle=Date.now()%2?'red':'blue';ctx.fillRect(0,0,300,150);
      liveFrame(11,c.toDataURL('image/jpeg').split(',')[1]);
    },350);

    channel.send(JSON.stringify({type:'session.input_transcript.delta',delta:'Гид, дом?'}));
  });
  await page.waitForFunction(()=>document.querySelector('#action').textContent.includes('жду ответ'));
  await page.waitForFunction(async()=>window.blocks>2 && [...(await peer.getStats()).values()]
    .some(r=>r.type==='inbound-rtp' && r.kind==='video' && r.framesDecoded>=2));
  await page.evaluate(()=>channel.send(JSON.stringify({type:'session.output_transcript.delta',delta:'Ответ'})));
  await page.waitForFunction(()=>document.querySelector('#action').textContent.includes('Получаю'));
  const n=await page.evaluate(()=>{
    clearInterval(window.feedTimer);
    hub('videoOff','{}');
    return window.blocks;
  });
  assert(await page.isHidden('#preview'));
  await page.waitForFunction(n=>window.blocks>n+4,n);
  await page.evaluate(()=>{
    const c=document.createElement('canvas');
    c.getContext('2d').fillRect(0,0,300,150);
    hub('frame',JSON.stringify({id:11,age:800,jpeg:c.toDataURL('image/jpeg').split(',')[1]}));
  });
  await page.waitForFunction(()=>document.querySelector('#age').textContent.includes('снимок по запросу'));
  await page.waitForFunction(()=>document.querySelector('#preview').hidden);
  assert(await page.evaluate(()=>active.ready && !active.camera));
  console.log('PASS single requested JPEG expires without treating it as video loss');
  await page.click('#stop');
  await page.waitForFunction(()=>window.stopped && !active);
  assert.deepEqual(errors,[]);
  console.log('PASS Live edition: voice before video, camera frames decoded, group uninterrupted on camera loss, teardown');
 } finally {await browser.close()}
})().catch(err=>{console.error(err);process.exitCode=1});
