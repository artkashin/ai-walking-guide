// Run from the repository root with Node and FFmpeg. Audio stays in memory.
// node live/bench_quality.cjs /path/to/mono-speech.wav
const {execFileSync}=require('node:child_process');
const fs=require('node:fs');
const assert=require('node:assert/strict');
const root='app/src/main/assets/';
const source=fs.readFileSync(root+'live/group-processor.js','utf8');
const guest=fs.readFileSync(root+'group/listen.html','utf8');
const encode=new Function('window',source+';return packAudio')({});
const decode=new Function(guest.slice(guest.indexOf('function unpackAudio'),guest.indexOf('function play('))+';return unpackAudio')();
const args=process.argv[2]?['-i',process.argv[2]]:['-f','lavfi','-i','sine=frequency=660:sample_rate=24000:duration=20'];
const pcm=execFileSync('ffmpeg',['-v','error',...args,'-t','60','-ar','24000','-ac','1','-f','s16le','pipe:1'],{maxBuffer:3000000});
const count=Math.floor(pcm.length/2400);
assert(count>0);
const samples=Array.from({length:count},(_,i)=>new Int16Array(pcm.buffer,pcm.byteOffset+i*2400,1200));
const scratch=new Uint16Array(24);
const blocks=samples.map(input=>Buffer.concat([Buffer.alloc(9),Buffer.from(encode(input,scratch))]));
const views=blocks.map(b=>new DataView(b.buffer,b.byteOffset,b.length));
const channel=new Float32Array(1200);
views.forEach((v,i)=>{
  decode(v,channel);
  assert.deepEqual(Int16Array.from(channel,x=>x*32768),samples[i]);
});
console.log({seconds:count/20,verifiedSamples:count*1200,kbpsIncludingHeaders:blocks.reduce((sum,b)=>sum+b.length,0)*.16/count});
function measure(label,fn) {
  for(let i=0;i<1000;i++) fn(i%count);
  const times=[];
  const cpu=process.cpuUsage();
  for(let i=0;i<10000;i++){
    const t=performance.now();
    fn(i%count);
    times.push(performance.now()-t);
  }
  const elapsed=process.cpuUsage(cpu);
  times.sort((a,b)=>a-b);
  console.log(label,{p95_ms:times[9499],cpu_ms_per_audio_second:(elapsed.user+elapsed.system)/500000});
}
measure('host codec only',i=>encode(samples[i],scratch));
measure('guest codec only',i=>decode(views[i],channel));
