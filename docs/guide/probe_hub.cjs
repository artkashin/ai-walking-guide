// Drive the deployed WebView handlers with deterministic PCM and VAD events.
const fs=require('node:fs'),vm=require('node:vm'),assert=require('node:assert/strict');
const html=fs.readFileSync(__dirname+'/../../app/src/main/assets/live/hub.html','utf8');
const edges=JSON.parse(fs.readFileSync(0,'utf8'));
assert(edges.length);
const acks=[],sent=[];
let time=10;
const session={id:1,ready:true,calls:new Set(),ctx:{sampleRate:24000,
  createBuffer:()=>({getChannelData:()=>new Float32Array(2),duration:0.1}),
  createBufferSource:()=>({connect(){},start(){}})},
  dc:{readyState:'open',send:raw=>sent.push(JSON.parse(raw))}};
const c=vm.createContext({session,atob,Date:{now:()=>time},
  document:{getElementById:()=>({paused:false,muted:false,volume:1})},
  Walk:{storyDone:(_,ticket)=>acks.push(ticket),answerDone:(_,question)=>acks.push(question)}});
vm.runInContext(html.match(/<script>([\s\S]*?)<\/script>/)[1]+'\nactive=session;',c);
function emit(name,data={}){c.hub(name,JSON.stringify({id:1,...data}))}
function sample(x){
  const out=new Float32Array(128);
  c.render(session,new Float32Array(128).fill(x),out);
  return out[0];
}
function finish(){
  c.peerEvent(session,{type:'response.done',response:{status:'completed',output:[]}});
  c.peerEvent(session,{type:'output_audio_buffer.stopped'});
  time+=1000;emit('pulse');
}
emit('arrive',{ticket:77,place:{title:'Музей'}});
for(const type of edges)c.peerEvent(session,{type});
assert.equal(sample(.25),.25);
emit('pulse');assert.deepEqual(acks,[]);
emit('hold',{held:true});
assert.equal(sample(.5),0);
emit('question',{question:42,pcm:'AAAAAA=='});
assert.equal(sample(.75),0);
finish();
assert.equal(sample(.125),.125);
finish();
assert.deepEqual(acks,[42]);
emit('hold',{held:false});
assert.equal(sample(0),.5);
emit('pulse');assert.deepEqual(acks,[42]);
assert.equal(sample(0),.75);
emit('pulse');emit('pulse');
assert.deepEqual(acks,[42,77]);
assert.equal(sent.filter(m=>m.type==='response.create').length,1);
console.log('PASS',edges.length,'VAD edges, one question, exact PCM continuation and one completion');
