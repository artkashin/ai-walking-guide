// One PCM stream, 16 kHz mono. Frame production is credit-limited even if the UI thread sleeps.
class GroupMixer {
  constructor(rate, mixed, emit) {
    this.rate=rate;
    this.mixed=mixed;
    this.emit=emit;
    this.phase=this.sum=this.count=this.used=0;
    this.data=new DataView(new ArrayBuffer(3200));
  }
  push(ai, mic, length) {
    for(let i=0;i<length;i++) {
      const sample=(ai?.[i] || 0)+(this.mixed ? mic?.[i] || 0 : 0);
      this.sum+=sample;
      this.count++;
      this.phase+=16000;
      if(this.phase<this.rate) continue;
      this.phase-=this.rate;
      const value=this.sum/this.count*(this.mixed ? .72 : .95);
      this.sum=this.count=0;
      this.data.setInt16(this.used,Math.round(32767*Math.max(-1,Math.min(1,value))),true);
      this.used+=2;
      if(this.used===3200) {
        this.emit(this.data.buffer);
        this.used=0;
        this.data=new DataView(new ArrayBuffer(3200));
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
