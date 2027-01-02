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
      audioReady(){return true},output(id,on){window.playing=on},remember(){},videoFailed(){throw Error('video failed')},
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
              if(window.dropGps)return;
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
  // Await each stats promise explicitly before checking packet counters.
  const waitMedia=async predicate=>{
    for(let i=0;i<60;i++){
      const rows=await page.evaluate(async()=>[...(await peer.getStats()).values()]
        .filter(r=>r.type==='inbound-rtp'));
      const row=rows.find(predicate);
      if(row)return row;
      await page.waitForTimeout(150);
    }
    throw Error('RTP did not reach the receiving peer');
  };
  const initial=await waitMedia(r=>r.kind==='audio' && r.packetsReceived>12 && r.totalAudioEnergy===0);
  const later=await waitMedia(r=>r.kind==='audio' && r.packetsReceived>initial.packetsReceived+30 && r.totalAudioEnergy===0);
  console.log('PASS digital silence before the wake word, RTP received',initial.packetsReceived,later.packetsReceived);
  assert(await page.evaluate(()=>!window.outputFrames && active.silence.offset.value===0));
  await page.evaluate(()=>{
    let finished=0;
    Walk.storyDone=()=>finished++;
    Walk.storyFailed=()=>{throw Error('story discarded')};
    liveCommand(active,'arrive',{ticket:45,place:{name:'Тест'}});
    active.story.heard=true;active.story.voiced=1;active.lastSound=Date.now()-1900;active.output=true;
    livePulse(active);
    if(!active.output || finished)throw Error('short pause ended story');
    active.lastSound-=3000;
    livePulse(active);
    if(finished || !active.story.continued)throw Error('one phrase ended story');
    active.story.heard=true;active.story.voiced=6;active.output=true;
    livePulse(active);
    if(finished!==1 || active.story)throw Error('full story not finished');
  });
  console.log('PASS short pauses and one incomplete phrase do not complete a story');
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
  await page.waitForFunction(()=>document.querySelector('#gpsLive').textContent.includes('не подтвердил'));
  const before=await page.evaluate(()=>window.blocks);
  await page.waitForFunction(()=>positions.length===2 && !active.pendingGps && document.querySelector('#gpsLive').textContent.includes('подтвердил'));
  assert(await page.evaluate(n=>window.blocks>n && positions.every(p=>new TextEncoder().encode(p.content).length<=480)
     && positions[0].event_id!==positions[1].event_id,before));
  console.log('PASS incomplete context: session retained, group audio continues, one GPS retry acknowledged');
  await page.evaluate(()=>{
    window.dropGps=true;
    hub('position',JSON.stringify({id:11,gps:{latitude:55.68}}));
  });
  await page.waitForFunction(()=>positions.length===3);
  await page.evaluate(()=>{
    window.dropGps=false;
    hub('position',JSON.stringify({id:11,gps:{latitude:55.69}}));
  });
  await page.waitForFunction(()=>positions.length===4 && !active.pendingGps);
  assert(await page.evaluate(()=>positions[3].content.includes('55.69') && active.ready && playing));
  console.log('PASS missing GPS ack releases the newest fix without interrupting audio');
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
  await waitMedia(r=>r.kind==='video' && r.framesDecoded>=2);
  await page.evaluate(()=>channel.send(JSON.stringify({type:'session.output_transcript.delta',delta:'Ответ'})));
  await page.waitForFunction(()=>document.querySelector('#action').textContent.includes('Получаю'));
  const n=await page.evaluate(()=>{
    clearInterval(window.feedTimer);
    return window.blocks;
  });
  await page.waitForFunction(()=>document.querySelector('#preview').hidden);
  assert(await page.evaluate(()=>active.ready && !active.camera));
  await page.evaluate(async()=>{
    const jpeg=document.createElement('canvas').toDataURL('image/jpeg').split(',')[1];
    await liveFrame(11,jpeg);
    await liveFrame(11,'aaaa');
    if(!active.camera || by('preview').hidden)throw Error('camera lost on corrupt JPEG');
    await liveFrame(11,jpeg);
    hub('videoOff','{}');
  });
  console.log('PASS video gap, next frame and corrupt JPEG on a single peer');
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
