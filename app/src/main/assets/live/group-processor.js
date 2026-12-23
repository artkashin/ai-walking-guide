// Independent 50 ms blocks. Second differences modulo 2^16, packed in
// groups of 24 at 0 to 16 bits. Never spend cycles compressing twice.
// For noisy material fall back to the original 24 kHz mono samples.
function packAudio(samples, scratch) {
  const out=new Uint8Array(2452);
  let at=2, prev=0, step=0;
  for(let base=0;base<1200;base+=24) {
    let mask=0;
    for(let i=0;i<24;i++) {
      const sample=samples[base+i], delta=sample-prev;
      const diff=((delta-step)<<16)>>16;
      const code=(diff<<1)^(diff>>15);
      scratch[i]=code;
      mask|=code;
      step=delta; prev=sample;
    }
    const width=32-Math.clz32(mask);
    out[at++]=width;
    if(!width) continue;
    let bits=0,used=0;
    for(let i=0;i<24;i++) {
      bits|=scratch[i]<<used;
      used+=width;
      while(used>=8) {
        out[at++]=bits;
        bits>>>=8;
        used-=8;
      }
    }
  }
  if(at>=2402) {
    at=2402;
    const raw=new DataView(out.buffer);
    for(let i=0;i<1200;i++) raw.setInt16(2+i*2,samples[i],true);
  }
  // Includes the length itself. 2402 is reserved for uncompressed audio.
  out[0]=at>>8;out[1]=at;
  return out.buffer.slice(0,at);
}
// One PCM stream, 24 kHz mono. Frame production is credit-limited even if the UI thread sleeps.
class GroupMixer {
  constructor(rate, mixed, emit) {
    this.rate=rate;
    this.mixed=mixed;
    this.emit=emit;
    this.phase=this.sum=this.count=this.used=0;
    this.data=new Int16Array(1200);
    this.scratch=new Uint16Array(24);
  }
  push(ai, mic, length) {
    for(let i=0;i<length;i++) {
      const sample=(ai?.[i] || 0)+(this.mixed ? mic?.[i] || 0 : 0);
      this.sum+=sample;
      this.count++;
      this.phase+=24000;
      if(this.phase<this.rate) continue;
      this.phase-=this.rate;
      const value=this.sum/this.count*(this.mixed ? .72 : .95);
      this.sum=this.count=0;
      this.data[this.used++]=Math.round(32767*Math.max(-1,Math.min(1,value)));
      if(this.used===1200) {
        this.emit(packAudio(this.data,this.scratch));
        this.used=0;
      }
    }
  }
}
if(typeof registerProcessor==='function') {
  registerProcessor('group-mixer',class extends AudioWorkletProcessor {
    constructor(options) {
      super();
      this.credits=2;
      this.port.onmessage=()=>this.credits++;
      this.mixer=new GroupMixer(sampleRate,options.processorOptions.mixed,buffer=>{
        if(this.credits>0) {
          this.credits--;
          this.port.postMessage({buffer,time:currentTime},[buffer]);
        }
      });
    }
    process(inputs,outputs) {
      this.mixer.push(inputs[0][0],inputs[1][0],outputs[0][0].length);
      return true; // Output remains zero. Never monitor the microphone locally.
    }
  });
} else window.GroupMixer=GroupMixer;
