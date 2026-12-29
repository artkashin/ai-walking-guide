package com.artkashin.aiwalkingguide.m02s;

import java.util.Locale;

/** PCM is discarded. Delivery stalls and digital zero runs are indicators, not proof of packet loss. */
final class MicStats {
    private long samples, last, worst, zeros, maxZeros, active;
    private int stalls, peak;
    static final int RATE=16000;
    synchronized int add(short[] buf,int n,long now) {
        if(samples>0) {
            long delta=now-last;
            worst=Math.max(worst,delta);
            if(delta>120) stalls++;
        }
        last=now;
        samples+=n;
        long energy=0;
        for(int i=0;i<n;i++) {
            int v=buf[i];
            energy+=(long)v*v;
            zeros=v==0 ? zeros+1 : 0;
            maxZeros=Math.max(maxZeros,zeros);
        }
        int rms=(int)Math.sqrt((double)energy/n);
        peak=Math.max(peak,rms);
        if(rms>32) active+=n;
        return db(rms);
    }
    private static int db(int rms) {
        return rms==0 ? -96 : (int)Math.round(20*Math.log10(rms/32768.0));
    }
    synchronized String summary() {
        return String.format(Locale.ROOT,"PCM %d мс · сигнал > −60 dBFS %d мс · пик RMS %d dBFS · паузы чтения >120 мс %d (макс. интервал %d мс) · нули до %d мс",
            samples/16,active/16,db(peak),stalls,worst,maxZeros/16);
    }
}
