package com.artkashin.aiwalkingguide.m02s;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;

/** RFC 6184 mode 1 -> complete Annex B access units. Discard partial pictures. */
final class Avc {
    interface Sink { void picture(byte[] accessUnit, byte[] sps, byte[] pps) throws IOException; }
    private final Sink sink;
    Avc(Sink sink) { this.sink = sink; }
    private static final byte[] START = {0,0,0,1};
    private final ByteArrayOutputStream unit = new ByteArrayOutputStream();
    private final ByteArrayOutputStream fragments = new ByteArrayOutputStream();
    private byte[] sps, pps;
    private boolean ready, key, picture, broken;
    private int next = -1;
    private long timestamp = -1;
    int packets, gaps;
    long ssrc;
    static int u16(byte[] p, int i) { return ((p[i]&255)<<8) | (p[i+1]&255); }
    static long u32(byte[] p, int i) { return ((long)u16(p,i)<<16) | u16(p,i+2); }
    private void reset() {
        unit.reset(); fragments.reset(); picture = key = broken = false;
    }
    private void nal(byte[] p, int a, int b) {
        if (b <= a || unit.size()+b-a > 3000000) { broken = true; return; }
        int type = p[a]&31;
        if (type == 7 || type == 8) {
            if (b-a > 65536) { broken = true; return; }
            byte[] data = Arrays.copyOfRange(p,a,b);
            if (type == 7) sps = data; else pps = data;
        } else if (type == 5 || type == 1) {
            key |= type == 5; picture = true;
        }
        unit.write(START,0,4); unit.write(p,a,b-a);
    }
    void packet(byte[] p) throws IOException {
        if (p.length < 13 || (p[0]&192)!=128) return;
        int from = 12 + 4*(p[0]&15), end = p.length;
        if ((p[0]&32)!=0) end -= p[end-1]&255;
        if ((p[0]&16)!=0) {
            if (from+4>end) return;
            from += 4+4*u16(p,from+2);
        }
        if (from>=end) return;
        long t = u32(p,4);
        if (t!=timestamp) { reset(); timestamp=t; }
        int seq = u16(p,2);
        if (next>=0 && seq!=next) { gaps++; ready=false; broken=true; }
        next=(seq+1)&65535; ssrc=u32(p,8); packets++;
        int kind = p[from]&31;
        if (kind>=1 && kind<=23) nal(p,from,end);
        else if (kind==24) {
            int a=from+1;
            while (a+2<=end) {
                int n=u16(p,a); a+=2;
                if (n==0 || a+n>end) { broken=true; break; }
                nal(p,a,a+n); a+=n;
            }
            if (a!=end) broken=true;
        } else if (kind==28 && from+2<end) {
            int flags=p[from+1]&255;
            if ((flags&128)!=0) {
                fragments.reset(); fragments.write((p[from]&224)|(flags&31));
            }
            if (fragments.size()==0 || fragments.size()>3000000) { broken=true; fragments.reset(); }
            else {
                fragments.write(p,from+2,end-from-2);
                if ((flags&64)!=0) {
                    byte[] data=fragments.toByteArray(); fragments.reset(); nal(data,0,data.length);
                }
            }
        } else broken=true;
        if ((p[1]&128)==0) return;
        if (broken || fragments.size()!=0) ready=false;
        else if (picture && (ready||key) && sps!=null && pps!=null) {
            sink.picture(unit.toByteArray(),sps,pps); ready=true;
        }
        reset();
    }
}
