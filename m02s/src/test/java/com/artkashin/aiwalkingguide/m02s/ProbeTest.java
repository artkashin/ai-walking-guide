package com.artkashin.aiwalkingguide.m02s;

import org.junit.Test;
import static org.junit.Assert.*;
import java.util.Arrays;
import java.net.InetAddress;

public class ProbeTest {
    @Test public void delayedAndDuplicateBlocks() {
        Thumbnail photo=new Thumbnail();
        assertArrayEquals(Wire.encode(0xfd,1,0,0),photo.request());
        byte[] first={1,2,0,0,0,-1,-40,1};
        assertTrue(photo.accept(first));
        assertFalse(photo.accept(first));
        assertArrayEquals(Wire.encode(0xfd,1,1,0),photo.request());
        assertThrows(IllegalStateException.class,photo::complete);
        assertTrue(photo.accept(new byte[]{1,2,0,1,0,2,-1,-39}));
        assertArrayEquals(new byte[]{-1,-40,1,2,-1,-39},photo.complete());
    }
    @Test public void invalidTransfers() {
        Thumbnail photo=new Thumbnail();
        assertThrows(IllegalArgumentException.class,()->photo.accept(new byte[5]));
        assertThrows(IllegalArgumentException.class,()->photo.accept(new byte[6]));
        assertThrows(IllegalArgumentException.class,()->photo.accept(new byte[]{1,2,0,1,0,2}));
        assertTrue(photo.accept(new byte[]{1,2,0,0,0,-1,-40,1}));
        assertThrows(IllegalArgumentException.class,()->photo.accept(new byte[]{1,3,0,1,0,1}));
        assertTrue(photo.accept(new byte[]{1,2,0,1,0,2,3,4}));
        assertThrows(IllegalArgumentException.class,photo::complete);
    }
    @Test public void fragmentedTransport() {
        Wire wire=new Wire();
        Thumbnail photo=new Thumbnail();
        byte[] packet=Wire.encode(0xfd,1,1,0,0,0,255,216,2,255,217);
        for(byte b:packet) wire.feed(new byte[]{b},(id,p)->{
            assertEquals(253,(int)id); photo.accept(p);
        });
        assertEquals(5,photo.complete().length);
        assertArrayEquals(Wire.encode(65,2,1,6,2,2,2),Thumbnail.shoot());
    }
    @Test public void meterDistinguishesZerosAndStalls() {
        MicStats stats=new MicStats();
        short[] frame=new short[320];
        assertEquals(-96,stats.add(frame,320,0));
        stats.add(frame,320,20);
        Arrays.fill(frame,(short)16384);
        assertEquals(-6,stats.add(frame,320,200));
        String text=stats.summary();
        assertTrue(text.contains("PCM 60 мс"));
        assertTrue(text.contains("нули до 40 мс"));
        assertTrue(text.contains(">120 мс 1"));
    }

    @Test public void sparseScoSilenceCannotArmCamera() {
        for(int gap:new int[]{2074,2077,2079}) {
            MicStats data=new MicStats();
            short[] frame=new short[320];
            data.add(frame,320,0);
            data.add(frame,320,gap);
            assertFalse(data.ready(gap));
            assertTrue(data.summary().contains("PCM 40 мс"));
            assertTrue(data.summary().contains("нули до 40 мс"));
        }
    }

    @Test public void signalAndContinuousSamplesAreBothRequiredAtEitherRate() {
        for(int rate:new int[]{8000,16000}) {
            MicStats data=new MicStats(rate);
            short[] frame=new short[rate/50];
            for(int i=0;i<80;i++) data.add(frame,frame.length,i*20);
            assertFalse(data.ready(1580));
            Arrays.fill(frame,(short)1200);
            // After a stall the previous data cannot count towards readiness.
            data.add(frame,frame.length,2000);
            assertFalse(data.ready(2000));
            for(int i=1;i<=60;i++) data.add(frame,frame.length,2000+i*20);
            assertTrue(data.ready(3200));
            assertTrue(data.summary().contains("сигнал > −60 dBFS 1220 мс"));
            assertFalse(data.ready(3330));
            data.add(frame,frame.length,3330);
            assertFalse(data.ready(3330));
        }
    }

    @Test public void fewActiveBuffersOrBulkDeliveryDoNotArmCamera() {
        short[] frame=new short[320];
        Arrays.fill(frame,(short)1100);
        MicStats sparse=new MicStats(), burst=new MicStats();
        for(int i=0;i<65;i++) {
            sparse.add(frame,10,i*20);
            burst.add(frame,320,100);
        }
        assertFalse(sparse.ready(1280));
        assertFalse(burst.ready(100));
    }

    @Test public void cameraMustBeOnLocalP2pInterface() throws Exception {
        java.net.InetAddress local=java.net.InetAddress.getByName("192.168.49.1");
        assertTrue(CameraAddress.usable(local,24,java.net.InetAddress.getByName("192.168.49.182")));
        assertFalse(CameraAddress.usable(local,24,local));
        assertFalse(CameraAddress.usable(local,24,null));
        for(String bad:new String[]{"192.168.49.0","192.168.49.255","192.168.48.7","127.0.0.1","::1","224.1.1.1","8.8.8.8"})
            assertFalse(CameraAddress.usable(local,24,java.net.InetAddress.getByName(bad)));
        assertFalse(CameraAddress.usable(local,28,java.net.InetAddress.getByName("192.168.49.182")));
        assertTrue(CameraAddress.usable(local,28,java.net.InetAddress.getByName("192.168.49.9")));
    }

    @Test public void groupSelectionAndIpLookupUseTheSamePeer() {
        assertTrue(CameraAddress.sameClient("ab","AB",false,2));
        assertTrue(CameraAddress.sameClient("discovered","connected",true,1));
        assertFalse(CameraAddress.sameClient("discovered","other",false,1));
        assertFalse(CameraAddress.sameClient("discovered","other",true,2));
        assertFalse(CameraAddress.sameClient(null,"other",true,1));
    }

    @Test public void eventCanPrecedeLocalIpAndSurviveEmptyPoll() throws Exception {
        CameraAddress lease=new CameraAddress();
        InetAddress local=InetAddress.getByName("192.168.49.1");
        InetAddress client=InetAddress.getByName("192.168.49.182");
        lease.remember("A","p2p0","GLASSES",client);
        lease.remember("A","p2p0","GLASSES",null);
        InetAddress event=lease.lookup("A","p2p0","glasses");
        assertTrue(CameraAddress.choose(null,24,null,event,null)==null);
        assertEquals(client,CameraAddress.choose(local,24,null,event,null));
        assertTrue(lease.lookup("B","p2p0","GLASSES")==null);
        assertTrue(lease.lookup("A","p2p1","GLASSES")==null);
        assertTrue(lease.lookup("A","p2p0","OTHER")==null);
        assertTrue(new CameraAddress().lookup("A","p2p0","GLASSES")==null);
    }

    @Test public void noAddressMeansNoSocketAndNoGuessing() throws Exception {
        InetAddress local=InetAddress.getByName("192.168.49.1");
        InetAddress outside=InetAddress.getByName("192.168.48.5");
        InetAddress client=InetAddress.getByName("192.168.49.5");
        assertTrue(CameraAddress.choose(local,24,null,null,null)==null);
        assertTrue(CameraAddress.choose(local,24,local,outside,null)==null);
        assertEquals(client,CameraAddress.choose(local,24,local,outside,client));
        assertEquals(client,CameraAddress.choose(local,24,client,null,null));
    }

    @Test public void stalledGlassesDifferFromNormalSilenceAtBothRates() {
        for(int gap:new int[]{2077,2083,2084,2085}) {
            MicStats wide=new MicStats(16000);
            MicStats narrow=new MicStats(8000);
            for(int i=0;i<4;i++) {
                wide.add(new short[320],320,i*gap);
                narrow.add(new short[160],160,i*gap);
            }
            assertTrue(wide.sparseZeros());
            assertTrue(narrow.sparseZeros());
            assertTrue(narrow.summary().contains("PCM 80 мс"));
            assertFalse(wide.ready(3L*gap));
            assertFalse(narrow.ready(3L*gap));
        }
        MicStats quiet=new MicStats(16000);
        for(int i=0;i<200;i++) quiet.add(new short[320],320,i*20);
        assertFalse(quiet.sparseZeros());
        MicStats narrow=new MicStats(8000);
        for(int i=0;i<3;i++) narrow.add(new short[160],160,2077L*i);
        assertTrue(narrow.sparseZeros());
        assertTrue(narrow.summary().contains("PCM 60 мс"));
        assertTrue(narrow.summary().contains("нули до 60 мс"));
    }

    @Test public void cameraIpQueryAndFragmentedReply() throws Exception {
        assertArrayEquals(new byte[]{(byte)188,65,2,0,64,(byte)209,2,3},Wire.cameraIp());
        Wire wire=new Wire();
        byte[] response=Wire.encode(0x73,8,192,168,49,22);
        java.util.List<byte[]> packets=new java.util.ArrayList<>();
        for(byte b:response) wire.feed(new byte[]{b},(id,data)->{
            assertEquals(115,(int)id);
            if(data[0]==8) packets.add(Arrays.copyOfRange(data,1,5));
        });
        assertEquals(1,packets.size());
        InetAddress local=InetAddress.getByName("192.168.49.1");
        assertEquals(InetAddress.getByName("192.168.49.22"),
            CameraAddress.choose(local,24,null,null,InetAddress.getByAddress(packets.get(0))));
    }

    @Test public void directAudioModeAndOpusFraming() {
        assertArrayEquals(Wire.encode(65,2,1,7),Wire.speech(true));
        assertArrayEquals(Wire.encode(65,2,1,11),Wire.speech(false));
        assertArrayEquals(Wire.encode(69,7,1),Wire.speechHeartbeat());
        assertEquals(0,Wire.speechOffset(40));
        assertEquals(0,Wire.speechOffset(120));
        assertEquals(6,Wire.speechOffset(46));
        assertEquals(6,Wire.speechOffset(86));
        for(int bad:new int[]{0,6,39,41,85}) assertEquals(-1,Wire.speechOffset(bad));
        MicStats decoded=new MicStats(48000);
        for(int i=0;i<50;i++) decoded.add(new short[960],960,i*20);
        assertTrue(decoded.summary().contains("PCM 1000 мс"));
    }
}
