// node live/compare.cjs /private/speech.wav /private/output
// ffmpeg and the production PCM packer. All samples stay outside source control.
const fs=require('node:fs'),path=require('node:path'),os=require('node:os');
const {execFileSync}=require('node:child_process');
const assert=require('node:assert/strict');
const [input,out]=process.argv.slice(2);
assert(input && out,'Expected speech file and output directory');
fs.mkdirSync(out,{recursive:true});
const save=(name,data)=>fs.writeFileSync(path.join(out,name),data);
const ff=(args,data)=>execFileSync('ffmpeg',['-v','error','-y',...args],{input:data,maxBuffer:5000000});
const raw=rate=>['-ar',String(rate),'-ac','1','-f','s16le'];
const source=ff(['-i',input,'-t','12',...raw(48000),'pipe:1']);
const length=Math.floor(source.length/4800)*4800;
assert(length>=96000,'Use at least one second of speech');
const speech=source.subarray(0,length);
const resample=(b,from,to)=>ff([...raw(from),'-i','pipe:0',...raw(to),'pipe:1'],b);
const variants=[];
function add(name,data) {
  const pcm=new Int16Array(data.buffer,data.byteOffset,length/2);
  let squares=0,peak=0;
  for(const x of pcm){squares+=x*x;peak=Math.max(peak,Math.abs(x))}
  assert(squares>0);
  variants.push({name,pcm,peak,rms:Math.sqrt(squares/pcm.length)});
}
add('Исходник',speech);
for(const rate of [16000,24000]) {
  const pcm=resample(speech,48000,rate);
  add('PCM '+rate/1000+' кГц',resample(pcm,rate,48000));
  if(rate!==24000) continue;
  const assets='app/src/main/assets/';
  const pack=new Function('window',fs.readFileSync(assets+'live/group-processor.js','utf8')+';return packAudio')({});
  const guest=fs.readFileSync(assets+'group/listen.html','utf8');
  const unpack=new Function(guest.slice(guest.indexOf('function unpackAudio'),guest.indexOf('function play('))+';return unpackAudio')();
  const reconstructed=[],frames=[];
  for(let i=0;i<pcm.length;i+=2400) {
    const b=Buffer.from(pack(new Int16Array(pcm.buffer,pcm.byteOffset+i,1200),new Uint16Array(24)));
    frames.push(b);
    const channel=new Float32Array(1200),packet=Buffer.concat([Buffer.alloc(9),b]);
    unpack(new DataView(packet.buffer,packet.byteOffset,packet.length),channel);
    reconstructed.push(Buffer.from(Int16Array.from(channel,v=>v*32768).buffer));
  }
  save('check.pcm',framed(frames));
  const decoded=Buffer.concat(reconstructed);
  assert.deepEqual(decoded,pcm);
  add('PCM 24 кГц · упаковка без потерь',resample(decoded,rate,48000));
}
function framed(frames){
  return Buffer.concat(frames.flatMap(f=>{
    const n=Buffer.alloc(2);
    n.writeUInt16BE(f.length);
    return [n,f];
  }));
}
const tmp=fs.mkdtempSync(path.join(os.tmpdir(),'guide-'));
try {
  function variant(name,file,args) {
    const dest=path.join(tmp,file);
    // Seekable MP4 preserves AAC priming metadata, Ogg preserves Opus pre-skip.
    const start=performance.now();
    ff([...raw(48000),'-i','pipe:0',...args,dest],speech);
    const encoded=performance.now();
    const decoded=ff(['-i',dest,...raw(48000),'pipe:1']);
    console.log(name,'ms including ffmpeg startup',Math.round(encoded-start),Math.round(performance.now()-encoded));
    add(name,decoded);
    return dest;
  }
  for(const rate of [32,48]) for(const level of [0,5,10]) {
    const dest=variant('Opus '+rate+' кбит/с · сложность '+level,'speech.ogg',
      ['-c:a','libopus','-application','voip','-frame_duration','20','-b:a',rate+'k','-compression_level',String(level)]);
    if(rate===48 && level===5) {
      const packets=JSON.parse(execFileSync('ffprobe',['-v','error','-show_packets','-show_data','-of','json',dest])).packets;
      const frames=packets.map(p=>{
        const hex=p.data.trim().split('\n').map(l=>l.split(': ')[1].split('  ')[0].replaceAll(' ','')).join('');
        const bytes=Buffer.from(hex,'hex');
        assert.equal(bytes.length,Number(p.size));
        return bytes;
      });
      save('check.opus',framed(frames));
    }
  }
  variant('AAC-LC 48 кбит/с','speech.m4a',['-c:a','aac','-profile:a','aac_low','-b:a','48k']);
} finally {fs.rmSync(tmp,{recursive:true,force:true})}
const target=Math.min(...variants.map(v=>v.rms*30000/v.peak));
const samples=variants.map(v=>[v.name,Buffer.from(Int16Array.from(v.pcm,x=>Math.round(x*target/v.rms)).buffer).toString('base64')]);
save('compare.html',fs.readFileSync('live/compare.html','utf8').replace('/*SAMPLES*/[]',JSON.stringify(samples)));
