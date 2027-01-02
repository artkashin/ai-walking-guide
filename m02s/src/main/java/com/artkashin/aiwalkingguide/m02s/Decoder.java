package com.artkashin.aiwalkingguide.m02s;

import android.media.*;
import android.view.Surface;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.function.Consumer;

final class Decoder implements Avc.Sink, AutoCloseable {
    private final Surface surface;
    private final Consumer<String> info;
    private final Runnable rendered;
    private MediaCodec codec;
    private final MediaCodec.BufferInfo buffer=new MediaCodec.BufferInfo();
    boolean software;
    private int frames;
    private MediaCodec createDecoder() throws IOException {
        if(!software)return MediaCodec.createDecoderByType("video/avc");
        for(MediaCodecInfo info:new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if(info.isEncoder())continue;
            String name=info.getName();
            if(!name.startsWith("c2.android.") && !name.startsWith("OMX.google."))continue;
            for(String type:info.getSupportedTypes())if(type.equalsIgnoreCase("video/avc"))
                return MediaCodec.createByCodecName(name);
        }
        throw new IOException("Нет программного декодера");
    }
    private long nextSample;
    Consumer<byte[]> sample;
    Decoder(Surface surface, Consumer<String> info, Runnable rendered) {
        this.surface=surface; this.info=info; this.rendered=rendered;
    }
    private static ByteBuffer header(byte[] nal) {
        ByteBuffer b=ByteBuffer.allocate(4+nal.length);
        b.putInt(1).put(nal); b.flip(); return b;
    }
    @Override public void picture(byte[] access,byte[] sps,byte[] pps) throws IOException {
        if(codec==null) {
            MediaFormat f=MediaFormat.createVideoFormat("video/avc",1600,1200);
            f.setByteBuffer("csd-0",header(sps)); f.setByteBuffer("csd-1",header(pps));
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,3000000);
            if(sample!=null) f.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            codec=createDecoder();
            codec.configure(f,surface,null,0); codec.start();
            info.accept("H.264 · "+codec.getName());
        }
        drain();
        int slot=codec.dequeueInputBuffer(30000);
        if(slot<0) { drain(); slot=codec.dequeueInputBuffer(50000); }
        if(slot<0) throw new IOException("Декодер занят");
        ByteBuffer in=codec.getInputBuffer(slot);
        if(in==null || in.capacity()<access.length) throw new IOException("Размер кадра");
        in.clear(); in.put(access);
        codec.queueInputBuffer(slot,0,access.length,System.nanoTime()/1000,0);
        drain();
    }
    private void drain() {
        while(true) {
            int index=codec.dequeueOutputBuffer(buffer,0);
            if(index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                MediaFormat f=codec.getOutputFormat();
                info.accept("Видео · "+f.getInteger("width")+" × "+f.getInteger("height"));
            } else if(index>=0) {
                try {
                    long now=android.os.SystemClock.elapsedRealtime();
                    if(sample!=null && now>=nextSample && buffer.size>0) {
                        nextSample=now+350;
                        try(Image image=codec.getOutputImage(index)) {
                            if(image==null) throw new IllegalStateException("YUV");
                            sample.accept(VideoSample.jpeg(image));
                        }
                    }
                } finally { codec.releaseOutputBuffer(index,surface!=null); }
                frames++;
                if(frames==1 || frames%15==0 || sample!=null) rendered.run();
            } else break;
        }
    }
    @Override public void close() { if(codec!=null) codec.release(); }
}
