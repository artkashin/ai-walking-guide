package com.artkashin.aiwalkingguide.m02s;

import java.util.Locale;

/** PCM is discarded. Delivery stalls and digital zero runs are indicators, not proof of packet loss. */
final class MicStats {
    private long samples, last, worst, zeros, maxZeros, active;
    private int stalls, peak;
    private final int perMs;
    private long runStart, runSamples, runActive;

    MicStats() { this(16000); }
    MicStats(int rate) {
        if(rate!=8000 && rate!=16000) throw new IllegalArgumentException("PCM rate");
        perMs=rate/1000;
    }
    // A selected SCO input can deliver sparse zero buffers. Require both a
    // real-time interval and audio in this run, independent of previous runs.
    synchronized boolean ready(long now) {
        return samples>0 && now>=last && now-last<=120 && last-runStart>=1200
                && runSamples>=1200L*perMs && runActive>=100L*perMs
                && runSamples>=(last-runStart-120)*perMs;
    }
    // Separate stalled delivery from ordinary silence. With the latter, Android
    // keeps supplying buffers on schedule even in a quiet room.
    synchronized boolean sparseZeros() {
        return samples>0 && samples<=200L*perMs && maxZeros==samples && worst>1400;
    }
    synchronized boolean retryNarrowband(boolean glasses,boolean startedCamera) {
        return glasses && !startedCamera && perMs==16 && sparseZeros();
    }
    synchronized boolean hasSignal() { return active>=100L*perMs; }
    synchronized int add(short[] buf,int n,long now) {
        if(samples>0) {
            long delta=now-last;
            worst=Math.max(worst,delta);
            if(delta>120) stalls++;
        }
        if(samples==0 || now-last>120 || now<last) {
            runStart=now;
            runSamples=runActive=0;
        }
        runSamples+=n;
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
        if(rms>32) { active+=n; runActive+=n; }
        return db(rms);
    }
    private static int db(int rms) {
        return rms==0 ? -96 : (int)Math.round(20*Math.log10(rms/32768.0));
    }
    synchronized String summary() {
        return String.format(Locale.ROOT,"PCM %d мс · сигнал > −60 dBFS %d мс · пик RMS %d dBFS · паузы чтения >120 мс %d (макс. интервал %d мс) · нули до %d мс",
            samples/perMs,active/perMs,db(peak),stalls,worst,maxZeros/perMs);
    }
}
