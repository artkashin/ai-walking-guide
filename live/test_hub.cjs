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
  await p.route('**/*',r=>r.fulfill({path:'app/src/main/assets/live/hub.html',contentType:'text/html'}));
  await p.addInitScript(fake=>{
    window.messages=[];window.drops=[];
    window.emit=(name,obj={})=>hub(name,JSON.stringify(obj));
    window.deliver=o=>remote.send(JSON.stringify(o));
    window.Walk={
      save(k,v){window.saved=[k,v]},stop(){},pair(){window.paired=true},
      connected(id){window.connectedId=id},
      story(id,ticket,result){window.ack=[id,ticket,result]},remember(){},lost(id,reason){drops.push([id,reason])},
      tool(id,call,name){window.called=name;emit('result',{id,call,output:{title:'Museum'}})},
      async offer(id,sdp){
        const created={type:id===3?'session.started':'session.created'};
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
    emit('state',{scene:{gps:{accuracy_m:6},database:true,localEnabled:true,local:{title:'H.C. Andersens Hus'},
      osm:{status:'ok',places:[{name:'Odense Slot',distance_m:47}]}},voice:'Realtime 2.1 · слушаю',online:true,ready:true,glasses:'Нет сигнала · поиск через 4 с'});
    const c=document.createElement('canvas');c.width=128;c.height=100;
    c.getContext('2d').fillRect(0,0,128,100);
    window.jpeg=c.toDataURL('image/jpeg').split(',')[1];
  });
  assert.match(await p.innerText('#places'),/Odense Slot/);
  if(process.env.HUB_FAKE)await p.screenshot({path:'../hub-screen.png'});
  await p.evaluate(()=>emit('open',{id:1,live:false}));
  await p.waitForFunction(()=>window.connectedId===1);
  await p.evaluate(()=>{
    emit('background',{active:true});
    Object.defineProperty(document,'hidden',{value:true,configurable:true});
    document.dispatchEvent(new Event('visibilitychange'));
    if(active?.mic.getAudioTracks()[0].readyState!=='live')throw Error('mic stopped in background');
    emit('tools',{id:1,list:[{name:'get_location'}]});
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
  // GPS alone must initiate a story, even with no image, and must yield to speech.
  await p.evaluate(()=>{
    window.arrival={ticket:10,id:1,place:{title:'Музей Карла Нильсена',facts:'В музее есть музыкальный коллаж.'}};
    emit('arrive',arrival);
  });
  await p.waitForFunction(()=>messages.some(m=>m.response?.instructions?.includes('Автоэкскурсия')));
  assert(await p.evaluate(()=>messages.some(m=>JSON.stringify(m).includes('Нильсена'))));
  assert.equal(await p.evaluate(()=>window.ack),undefined);
  await p.evaluate(()=>{
    deliver({type:'input_audio_buffer.speech_started'});
  });
  await p.waitForFunction(()=>window.ack?.[2]==='busy');
  assert.deepEqual(await p.evaluate(()=>ack),[1,10,'busy']);
  await p.evaluate(()=>{
    emit('arrive',{...arrival,ticket:11});
  });
  assert.deepEqual(await p.evaluate(()=>ack),[1,11,'busy']);
  await p.evaluate(()=>{
    active.speaking=false;active.quietAfter=0;
    emit('arrive',{...arrival,ticket:12});
  });
  await p.waitForFunction(()=>active.story?.baseline!==undefined);
  await p.evaluate(()=>{
    active.story.at-=13000;
    emit('storyPulse',{id:1,ticket:12});
  });
  await p.waitForFunction(()=>window.ack?.[2]==='silent');
  assert.deepEqual(await p.evaluate(()=>ack),[1,12,'silent']);
  await p.evaluate(()=>{window.old=active;lost(old,'network');emit('open',{id:2,live:false})});
  await p.waitForFunction(()=>window.connectedId===2);
  await p.evaluate(()=>{
    emit('frame',{id:1,age:0,jpeg,scene:{}});
    lost(old,'network');
  });
  assert(await p.isHidden('#preview'));
  assert.equal(await p.evaluate(()=>active.id),2);
  assert.deepEqual(await p.evaluate(()=>drops),[[1,'network']]);
  await p.evaluate(()=>emit('close'));
  if(!process.env.HUB_FAKE){
    await p.evaluate(()=>emit('open',{id:3,live:true}));
    await p.waitForFunction(()=>window.connectedId===3);
    await p.evaluate(()=>emit('arrive',{...arrival,id:3,ticket:13}));
    await p.waitForFunction(()=>messages.some(m=>m.type==='session.commentary.append' && m.content?.includes('Автоэкскурсия')));
    await p.evaluate(()=>{testGain.gain.value=0.15});
    await p.waitForFunction(()=>{
      emit('storyPulse',{id:3,ticket:13});
      return window.ack?.[1]===13 && window.ack[2]==='heard';
    },null,{polling:200});
    await p.evaluate(()=>{testGain.gain.value=0});
    await p.evaluate(()=>emit('frame',{id:3,age:20,jpeg,scene:{}}));
    await p.waitForFunction(()=>!!active.track);
    await p.evaluate(()=>emit('clear',{id:3}));
    await p.waitForFunction(()=>!active.video.sender.track);
    assert(await p.evaluate(()=>active.mic.getAudioTracks()[0].readyState==='live'));
    await p.evaluate(()=>deliver({type:'session.delegation.created',delegation:{id:'x',target:'client'}}));
    await p.waitForFunction(()=>messages.some(m=>m.delegation_id==='x'));
    await p.evaluate(()=>emit('close'));
  }
  await p.evaluate(()=>emit('init',{setup:true,photos:true,gps:true,model:'AUTO'}));
  await p.uncheck('#photos');
  assert.deepEqual(await p.evaluate(()=>saved),['photos','false']);
  await p.evaluate(()=>emit('init',{devices:true}));
  await p.click('#pair');
  assert(await p.evaluate(()=>window.paired));
  assert.deepEqual(failures,[]);
  console.log('PASS: GPS-only narration, speech priority, silent response fallback, audio confirmation, hub membership, tools, image invalidation, new generation, preferences and device page.');
 } finally {await browser.close()}
})().catch(e=>{console.error(e);process.exitCode=1});
