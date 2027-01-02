// One 16 kHz microphone, 64 ms per block. The outgoing track is generated
// from approved blocks only. Keep at most ~2 s while waiting for Vosk.
class AddressGate {
  constructor(report) {
    this.report=report;
    this.serial=0;
    this.configure(false);
  }
  configure(active) {
    this.active=active;
    this.out=[];
    this.idle();
  }
  idle() {
    this.state='idle';
    this.pending=[];
    this.command=null;
    this.pre=[];
    this.quiet=this.age=0;
  }
  result(ticket,ok) {
    if(ticket!==this.serial || this.state!=='checking') return;
    if(ok) {
      if(this.inspect)this.command=this.pending.slice();
      this.out.push(...this.pending);
      this.state='open';
    } else this.state='blocked';
    this.pending=[];
    this.report({state:this.state});
  }
  block(samples) {
    if(!this.active) return;
    let power=0;
    for(const x of samples) power+=x*x;
    const voice=power>samples.length*(320/32768)**2;
    if(this.state==='idle') {
      if(!voice) {
        this.pre.push(samples);
        if(this.pre.length>3) this.pre.shift();
        return this.out.shift();
      }
      while(this.pre.length<3) this.pre.unshift(new Float32Array(1024));
      this.pending=this.pre;
      this.pre=[];
      this.serial++;
      this.state='prefix';
    }
    this.age++;
    this.quiet=voice?0:this.quiet+1;
    if(this.state==='prefix' || this.state==='checking') {
      this.pending.push(samples);
      if(this.pending.length===16) {
        const pcm=new Int16Array(16384);
        this.pending.forEach((b,j)=>{
          for(let i=0;i<1024;i++) pcm[1024*j+i]=Math.max(-32768,Math.min(32767,Math.round(b[i]*32768)));
        });
        this.state='checking';
        this.report({ticket:this.serial,pcm:pcm.buffer});
      }
      if(this.pending.length>=32) this.result(this.serial,false);
    } else if(this.state==='open') {
      this.out.push(samples);
      if(this.command && this.command.length<150)this.command.push(samples);
      else this.command=null;
    }
    if(this.age>=313 && this.state==='open') {
      this.state='blocked';
      this.report({state:'blocked'});
    }
    if(this.quiet>=16) {
      // Only a prefix-approved, complete request may authorize an exposure.
      if(this.command && this.state==='open'){
        const pcm=new Int16Array(this.command.length*1024);
        this.command.forEach((b,j)=>{
          for(let i=0;i<1024;i++)pcm[j*1024+i]=Math.max(-32768,Math.min(32767,Math.round(b[i]*32768)));
        });
        this.report({ticket:this.serial,pcm:pcm.buffer,complete:true});
      }
      this.idle();
      this.report({state:'idle'});
    }
    return this.out.shift();
  }
  render(input,output) {
    output.fill(0);
    if(!this.active) return;
    if(!this.buf) this.buf=new Float32Array(1024);
    for(let i=0;i<output.length;i++) {
      if(this.playing) output[i]=this.playing[this.offset];
      this.buf[this.offset++]=input?.[i]||0;
      if(this.offset===1024) {
        this.playing=this.block(this.buf);
        this.buf=new Float32Array(1024);
        this.offset=0;
      }
    }
  }
  message(data) {
    if('inspect' in data)this.inspect=data.inspect;
    if('active' in data) {
      this.offset=0;
      this.playing=this.buf=null;
      this.configure(data.active);
    } else this.result(data.ticket,data.ok);
  }
}
if(typeof registerProcessor==='function') {
  registerProcessor('address-gate',class extends AudioWorkletProcessor {
    constructor() {
      super();
      this.gate=new AddressGate(data=>this.port.postMessage(data,data.pcm?[data.pcm]:[]));
      this.port.onmessage=e=>this.gate.message(e.data);
    }
    process(inputs,outputs) {
      this.gate.render(inputs[0][0],outputs[0][0]);
      return true;
    }
  });
} else window.AddressGate=AddressGate;
