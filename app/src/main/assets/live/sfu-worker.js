// One worker per tapped audio direction. Never wait for Android or modify
// a Live frame. At most three copies can wait for the UI thread.
let active=null, pending=0;
onmessage=({data})=>{
  if(data?.readable) pipe(data);
  else if(data==='ack') pending=Math.max(0,pending-1);
  else active=data;
};
self.onrtctransform=({transformer})=>pipe(transformer);
function pipe(transformer) {
  transformer.readable.pipeThrough(new TransformStream({
    transform(frame,controller) {
      try {
        if(active && pending<3 && frame.data.byteLength<=1275) {
          const pt=frame.getMetadata().payloadType;
          if(active.types.includes(pt)) {
            const bytes=frame.data.slice(0);
            postMessage({epoch:active.epoch,ts:frame.timestamp,at:performance.timeOrigin+performance.now(),bytes},[bytes]);
            pending++;
          } else if(!active.ignore.includes(pt)) {
            postMessage({epoch:active.epoch,error:true});
            active=null;
          }
        }
      } catch {
        if(active) postMessage({epoch:active.epoch,error:true});
        active=null;
      } finally {controller.enqueue(frame)}
    }
  })).pipeTo(transformer.writable).catch(()=>{});
};
