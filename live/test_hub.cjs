const assert=require('node:assert/strict');
const {chromium}=require('playwright');
// Synthetic media only. No account, external requests or Bluetooth.
(async()=>{
 const browser=await chromium.launch({executablePath:process.env.CHROMIUM,
   args:['--autoplay-policy=no-user-gesture-required','--use-fake-device-for-media-stream','--use-fake-ui-for-media-stream']});
 try{
  const p=await browser.newPage({viewport:{width:360,height:740}});
  const failures=[];p.setDefaultTimeout(11000);
  p.on('pageerror',e=>failures.push(e.message));
  await p.route('**/*',r=>r.request().url().endsWith('/group-processor.js')
    ?r.fulfill({path:'app/src/main/assets/live/group-processor.js',contentType:'application/javascript'})
    :r.fulfill({path:'app/src/main/assets/live/hub.html',contentType:'text/html'}));
  await p.addInitScript(fake=>{
    navigator.mediaDevices.getUserMedia=()=>{throw Error('raw microphone forbidden')};
    window.clip=id=>({id,question:42,topic:'Museum',pcm:btoa('ab'.repeat(3200))});
    window.messages=[];window.drops=[];window.acks=[];
    window.emit=(name,obj={})=>hub(name,JSON.stringify(obj));
    window.deliver=o=>remote.send(JSON.stringify(o));
    window.audioFrames=[];window.errors=[];
    window.Walk={
      answerFailed(id,q){errors.push([id,q])},
      storyFailed(id,ticket){errors.push([id,ticket])},
      retryVoice(){window.retryClicked=true},
      testReply(){window.replyTested=true},
      placeStory(id){window.selectedId=id},
      groupAction(name){window.lastAction=name},
      groupFailure(){throw Error('audio tap failed')},
      groupFrame(id,epoch,data){audioFrames.push([id,epoch,atob(data).length])},
      stop(){},pair(){window.paired=true},
      connected(id){window.connectedId=id},
      storyDone(id,ticket){acks.push([id,ticket])},answerDone(id,q){acks.push([id,q])},remember(){},lost(id,reason){drops.push([id,reason])},
      tool(id,call,name){window.called=name;emit('result',{id,call,output:{title:'Museum'}})},
      async offer(id,sdp){
        const created={type:'session.created'};
        if(fake){
          const c=active.dc;
          Object.defineProperty(c,'readyState',{get:()=>'open'});
          c.send=data=>messages.push(JSON.parse(data));
          window.remote={send:data=>c.onmessage({data})};
          deliver(created);
          return;
        }
        const pc=window.other=new RTCPeerConnection();
        pc.ondatachannel=({channel})=>{
          window.remote=channel;
          channel.onmessage=({data})=>messages.push(JSON.parse(data));
          deliver(created);
        };
        await pc.setRemoteDescription({sdp,type:'offer'});
        if(id===3){
          const ctx=window.testAudio=new AudioContext();
          await ctx.resume();
          const source=ctx.createOscillator(),gain=window.testGain=ctx.createGain(),sink=ctx.createMediaStreamDestination();
          gain.gain.value=0;
          source.connect(gain);gain.connect(sink);source.start();
          pc.addTrack(sink.stream.getAudioTracks()[0],sink.stream);
        }
        await pc.setLocalDescription(await pc.createAnswer());
        if(pc.iceGatheringState!=='complete')await new Promise(r=>pc.onicegatheringstatechange=()=>{
          if(pc.iceGatheringState==='complete')r();
        });
        emit('answer',{id,sdp:pc.localDescription.sdp});
      }
    };
  },!!process.env.HUB_FAKE);
  await p.goto('https://appassets.androidplatform.net/hub.html');
  await p.evaluate(()=>{
    emit('init',{});
    const area=(status,places=[])=>emit('state',{scene:{gps:{accuracy_m:9},map:'Загружаю места рядом…',osm:{status,places}}});
    area('unavailable');
    if(!by('local').textContent.includes('Загружаю'))throw Error('missing download status');
    area('ok',[{name:'Nyhavn',id:'way/4',distance_m:33}]);
    if(!by('places').textContent.includes('Nyhavn'))throw Error('missing area');
    area('empty');
    if(by('places').children.length || !by('local').textContent.includes('90 м'))throw Error('stale area');
    emit('state',{scene:{gps:{accuracy_m:6},database:true,localEnabled:true,local:{title:'H.C. Andersens Hus'},
      osm:{status:'ok',places:[{id:'way/198',name:'Odense Slot',distance_m:47},{id:'node/13',name:'Lille Café',kind:'cafe',distance_m:60}]}},voice:'Realtime 2.1 · слушаю',sound:'Bluetooth',input:'Микрофон · -33 дБFS',online:true,ready:true,glasses:'Нет сигнала · поиск через 4 с'});
    const c=document.createElement('canvas');c.width=128;c.height=100;
    c.getContext('2d').fillRect(0,0,128,100);
    window.jpeg=c.toDataURL('image/jpeg').split(',')[1];
  });
  assert.match(await p.innerText('#inputStatus'),/-33/);
  await p.click('#replyTest');
  assert(await p.evaluate(()=>window.replyTested));
  assert.match(await p.innerText('#places'),/Odense Slot/);
  await p.click('#places button:has-text("Lille Café")');
  assert.equal(await p.evaluate(()=>selectedId),'node/13');
  await p.click('#places button:has-text("H.C. Andersens Hus")');
  assert.equal(await p.evaluate(()=>selectedId),'local:H.C. Andersens Hus');
  await p.evaluate(()=>emit('placeStatus',{busy:true,message:'Готовлю рассказ',reset:true}));
  assert(await p.isDisabled('#places button:first-child'));
  await p.evaluate(()=>emit('placeStatus',{busy:false,message:'Готово',source:'https://example.org/cafe'}));
  assert.equal(await p.innerText('#placeSource'),'Источник · example.org');
  if(process.env.HUB_FAKE)await p.screenshot({path:'../hub-screen.png'});
  assert(await p.isHidden('#share'));
  assert(await p.isHidden('#glassesRow'));
  assert(await p.isHidden('#gps'));
  await p.evaluate(()=>{emit('init',{group:true,photos:true});groupStatus('','Жду Wi-Fi',true)});
  assert(await p.isVisible('#glassesRow'));
  assert(await p.isVisible('#groupHint'));
  assert(await p.isHidden('#groupStart'));
  await p.evaluate(()=>groupStatus('','Подтвердите сеть'));
  await p.click('#groupStart');
  assert.equal(await p.evaluate(()=>lastAction),'Start');
  await p.evaluate(()=>emit('open',{id:1,live:false}));
  await p.waitForFunction(()=>window.connectedId===1);
  await p.evaluate(()=>{
    emit('background',{active:true});
    Object.defineProperty(document,'hidden',{value:true,configurable:true});
    document.dispatchEvent(new Event('visibilitychange'));
    if(active?.mic.getAudioTracks()[0].readyState!=='live')throw Error('mic stopped in background');
    emit('tools',{id:1,list:[{name:'get_location'}]});
    emit('question',clip(1));
    deliver({type:'response.done',response:{status:'completed',output:[{type:'function_call',name:'get_location',arguments:'{}',call_id:'abc'}]}});
  });
  await p.waitForFunction(()=>messages.some(m=>m.type==='response.create'));
  assert.equal(await p.evaluate(()=>called),'get_location');
  assert.equal(await p.evaluate(()=>messages[0].session.tools.length),1);
  await p.evaluate(()=>{
    emit('tools',{id:1,list:[{name:'get_location'},{name:'get_view'}]});
    emit('frame',{id:1,age:10,jpeg,scene:{}});
    emit('clear',{id:1});
    emit('tools',{id:1,list:[{name:'get_location'}]});
  });
  await p.waitForFunction(()=>messages.filter(m=>m.type==='session.update').length===3);
  assert(await p.isHidden('#preview'));
  assert.equal(await p.evaluate(()=>active.id),1);
  assert.equal(await p.evaluate(()=>messages.filter(m=>m.item?.content?.some(c=>c.type==='input_image')).length),1);
  await p.evaluate(()=>{
    if(active.turn.kind!=='answer' || !active.sink)throw Error('missing addressed audio');
    // Simulate the end of the question for the group tests below.
    active.turn=null;active.question=null;
    deliver({type:'input_audio_buffer.speech_started'});
    if(active.turn || acks.length)throw Error('VAD acquired the floor');
  });
  await p.evaluate(async()=>{
    if(groupTap)throw Error('unexpected solo audio tap');
    window.ctx=new AudioContext();
    await ctx.resume();
    const source=ctx.createOscillator(),sink=ctx.createMediaStreamDestination();
    source.connect(sink); source.start();
    by('audio').srcObject=sink.stream;
    groupStatus('guide','Группа · 2/10');
    groupMode(1,21,'guide');
  });
  await p.waitForFunction(()=>audioFrames.some(([id,e,len])=>id===1 && e===21 && len>52));
  assert.equal(await p.evaluate(()=>!!groupTap.sources[1]),false);
  await p.evaluate(()=>groupMode(1,22,'mixed'));
  await p.waitForFunction(()=>audioFrames.some(([id,e])=>id===1 && e===22));
  assert.equal(await p.evaluate(()=>!!groupTap.sources[1]),true);
  await p.evaluate(()=>{
    groupMode(0,23,'private');groupStatus('private','Приватно');
    window.countAtPause=audioFrames.length;
  });
  await p.waitForTimeout(300);
  assert(await p.isHidden('#groupVoice'));
  assert(await p.evaluate(()=>!groupTap && countAtPause===audioFrames.length));
  await p.evaluate(()=>groupMode(1,24,'guide'));
  await p.waitForFunction(()=>audioFrames.some(([id,e])=>id===1 && e===24));
  await p.evaluate(()=>{window.old=active;lost(old,'network');emit('open',{id:2,live:false})});
  await p.waitForFunction(()=>window.connectedId===2);
  await p.evaluate(()=>{
    emit('frame',{id:1,age:0,jpeg,scene:{}});
    lost(old,'network');
  });
  assert(await p.isHidden('#preview'));
  assert.equal(await p.evaluate(()=>active.id),2);
  assert.deepEqual(await p.evaluate(()=>drops),[[1,'network']]);
  await p.evaluate(()=>emit('question',{id:2,question:55,acknowledge:true}));
  await p.waitForFunction(()=>messages.some(m=>m.item?.content?.[0]?.text?.includes('Да, я здесь')) && messages.at(-1)?.type==='response.create');
  const [probe,request]=await p.evaluate(()=>messages.slice(-2));
  assert.equal(probe.type,'conversation.item.create');
  assert.equal(probe.item.role,'user');
  assert.equal(probe.item.content.length,1);
  assert.equal(probe.item.content[0].type,'input_text');
  assert(!request.response && request.event_id && probe.event_id!==request.event_id);
  await p.evaluate(key=>{
    deliver({type:'error',error:{code:'invalid_value',param:'response.instructions',event_id:key,message:'DO NOT DISPLAY'}});
  },request.event_id);
  await p.waitForFunction(()=>errors.length===1);
  assert.match(await p.innerText('#rtIssue'),/Проверка голоса.*invalid_value.*response.instructions/);
  assert(!(await p.innerText('#rtIssue')).includes('DO NOT DISPLAY'));
  await p.evaluate(oldKey=>{
    if(!active?.ready || active.question || active.turn)throw Error('probe locked the peer');
    emit('question',{id:2,question:56,acknowledge:true});
    deliver({type:'error',error:{event_id:oldKey,code:'late_update'}});
    deliver({type:'response.created',response:{id:'r2'}});
    deliver({type:'response.done',response:{id:'r2',status:'failed',status_details:{error:{code:'rate_limit_exceeded'}}}});
  },request.event_id);
  await p.waitForFunction(()=>errors.length===2);
  assert.match(await p.innerText('#rtIssue'),/rate_limit_exceeded/);
  assert.deepEqual(await p.evaluate(()=>errors),[[2,55],[2,56]]);
  await p.evaluate(()=>{
    emit('question',clip(2));
    if(active?.id!==2 || active.turn?.kind!=='answer' || active.question.question!==42)throw Error('next question lost');
    deliver({type:'error',error:{type:'authentication_error',code:'invalid_api_key'}});
  });
  await p.waitForFunction(()=>drops.length===2);
  assert.deepEqual(await p.evaluate(()=>drops[1]),[2,'auth']);
  await p.evaluate(()=>emit('state',{blocked:true,scene:{}}));
  await p.click('#retryVoice');
  assert(await p.evaluate(()=>window.retryClicked));
  await p.evaluate(()=>emit('close'));
  if(!process.env.HUB_FAKE){
    await p.evaluate(()=>{
      window.localFrames=[];
      Walk.playPcm=(id,rate,seq,data)=>{
        const bytes=Uint8Array.from(atob(data),x=>x.charCodeAt(0));
        if(seq && bytes.some(x=>x))localFrames.push([id,seq,bytes.length]);
        return true;
      };
      Walk.audioReady=(id,seq)=>!window.holdOutput && localFrames.some(f=>f[0]===id && f[1]===seq);
      emit('open',{id:3,live:true});
    });
    await p.waitForFunction(()=>window.connectedId===3);
    await p.evaluate(()=>{
      emit('arrive',{id:3,ticket:13,place:{title:'Museum'}});
      groupMode(3,25,'guide'); testGain.gain.value=0.15;
    });
    await p.waitForFunction(()=>messages.some(m=>m.response?.instructions?.includes('Автоэкскурсия')));
    try {
      await p.waitForFunction(()=>audioFrames.some(([id,e,len])=>id===3 && e===25 && len>52));
    } catch(e) {
      console.log(failures,await p.evaluate(async()=>[drops,active?.ctx.state,active?.turn,groupTap?.ctx.state,
        audioFrames.slice(-2),active && Array.from((await active.pc.getStats()).values())
          .filter(t=>t.type==='inbound-rtp').map(r=>[r.totalAudioEnergy,r.audioLevel])]));
      throw e;
    }
    await p.evaluate(()=>{
      deliver({type:'input_audio_buffer.speech_started'});
      if(!by('audio').muted || !localFrames.some(f=>f[0]===3 && f[2]===4096))throw Error('missing local output');
      if(!active.story.heard || acks.length)throw Error('premature completion');
      emit('hold',{id:3,held:true});
    });
    await p.waitForFunction(()=>active.story.queue.length>5);
    await p.evaluate(()=>{
      testGain.gain.value=0;
      emit('placeStatus',{busy:true,message:'Рассказываю',reset:true});
      emit('question',{id:3,question:42,place:{name:'Lille Café',id:'node/13'},style:'Проверка.'});
      deliver({type:'response.done',response:{status:'completed'}});
      deliver({type:'output_audio_buffer.stopped'});
    });
    await p.waitForFunction(()=>{emit('pulse',{id:3});return active.turn?.kind==='answer'},null,{polling:100});
    await p.waitForFunction(()=>messages.some(m=>m.response?.instructions?.includes('По прямой просьбе')));
    await p.evaluate(()=>{
      if(active.story.ticket!==13)throw Error('nearby place changed GPS reservation');
      deliver({type:'response.output_audio_transcript.delta',delta:'Lille Café'});
      groupMode(0,26,'');window.beforeAnswer=localFrames.length;window.holdOutput=true;
      window.tail=active.story.queue.length;testGain.gain.value=0.12
    });
    await p.waitForFunction(()=>by('placeText').textContent==='Lille Café');
    await p.waitForFunction(()=>active.turn.sound);
    await p.evaluate(()=>{
      testGain.gain.value=0;
      deliver({type:'response.done',response:{status:'completed'}});
      deliver({type:'output_audio_buffer.stopped'});
    });
    await p.waitForFunction(()=>{emit('pulse',{id:3});return active.waitAudio>0},null,{polling:100});
    assert(await p.evaluate(()=>!acks.length && localFrames.length>beforeAnswer));
    await p.evaluate(()=>window.holdOutput=false);
    await p.waitForFunction(()=>{emit('pulse',{id:3});return acks.length===1},null,{polling:100});
    await p.evaluate(()=>{
      if(active.story.queue.length!==tail || acks[0][1]!==42)throw Error('lost bookmark');
      emit('hold',{id:3,held:false});
    });
    await p.waitForFunction(()=>{emit('pulse',{id:3});return acks.length===2},null,{polling:100});
    assert.deepEqual(await p.evaluate(()=>acks),[[3,42],[3,13]]);
    await p.evaluate(()=>groupMode(0,26,''));
    await p.evaluate(()=>emit('close'));
  }
  await p.evaluate(()=>emit('init',{devices:true}));
  await p.click('#pair');
  assert(await p.evaluate(()=>window.paired));
  assert.deepEqual(failures,[]);
  console.log('PASS: Realtime, GPS, addressed input, tools, images, group, audio pause, answer and buffered continuation.');
 } finally {await browser.close()}
})().catch(e=>{console.error(e);process.exitCode=1});
