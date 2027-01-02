package com.artkashin.aiwalkingguide.m02s;

import org.junit.Test;
import static org.junit.Assert.*;
import java.util.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

public class TransportTest {
    private static byte[] b(int... data) {
        byte[] out=new byte[data.length];
        for(int i=0;i<out.length;i++) out[i]=(byte)data[i];
        return out;
    }
    @Test public void busyRetriesAreBoundedAndOtherFailuresAreFinal() {
        assertEquals(1000,Direct.retryDelay(2,0));
        assertEquals(2000,Direct.retryDelay(2,1));
        assertEquals(4000,Direct.retryDelay(2,2));
        assertEquals(0,Direct.retryDelay(2,3));
        assertEquals(0,Direct.retryDelay(0,0));
        assertEquals(0,Direct.retryDelay(1,0));
    }
    @Test public void bleFixtures() {
        assertArrayEquals(b(188,65,4,0,158,156,2,1,20,1),Wire.stream(true));
        assertArrayEquals(b(188,65,4,0,159,12,2,1,21,1),Wire.stream(false));
        assertArrayEquals(b(188,66,2,0,1,176,0,0),Wire.encode(66,0,0));
    }
    @Test public void splitAndBadChecksum() {
        Wire w=new Wire();
        byte[] a=Wire.encode(115,8,192,168,49,7);
        List<Integer> ids=new ArrayList<>();
        for(byte v:a) w.feed(new byte[]{v},(k,p)->{ids.add(k);assertEquals(7,p[4]);});
        a[6]=11;
        assertEquals(1,w.feed(a,(k,p)->fail()));
        w.feed(Wire.encode(66,77,0),(k,p)->ids.add(k));
        assertEquals(Arrays.asList(115,66),ids);
    }
    private static byte[] rtp(int seq,boolean last,int... nal) {
        byte[] r=Arrays.copyOf(b(128,last?224:96,seq>>8,seq,0,0,0,1,0,0,0,2),12+nal.length);
        System.arraycopy(b(nal),0,r,12,nal.length); return r;
    }
    @Test public void inBandAndFragmentation() throws Exception {
        List<byte[]> units=new ArrayList<>();
        Avc avc=new Avc((data,s,p)->units.add(data));
        avc.packet(rtp(65534,false,24,0,2,103,7,0,2,104,8));
        avc.packet(rtp(65535,false,124,133,1,2));
        avc.packet(rtp(0,true,124,69,3));
        assertEquals(1,units.size());
        assertArrayEquals(b(0,0,0,1,103,7,0,0,0,1,104,8,0,0,0,1,101,1,2,3),units.get(0));
        avc.packet(rtp(2,true,65,3));
        avc.packet(rtp(3,true,65,4));
        assertEquals(1,units.size());
        avc.packet(rtp(4,true,101,5));
        assertEquals(2,units.size());
    }
    @Test public void cameraCanStillBeStartingAfterWifiConnected() throws Exception {
        try(Rtsp client=new Rtsp(x->{})) {
            assertTrue(client.retry(new ConnectException()));
            assertTrue(client.retry(new SocketTimeoutException()));
            assertTrue(client.retry(new EOFException()));
            assertFalse(client.retry(new IOException("invalid camera response")));
            assertEquals("Подключение к камере · нет ответа",client.problem(new SocketTimeoutException()));
            assertFalse(client.problem(new IllegalArgumentException("private")).contains("private"));
        }
        assertEquals("track1",Rtsp.track("m=video 0 RTP/AVP 96\na=control: /track1 "));
        assertEquals("track1",Rtsp.track("m=video 0 RTP/AVP 96\na=control:ch0/track1"));
    }
    @Test public void controlFromVideoOnly() throws Exception {
        assertEquals("track1",Rtsp.track("m=audio 0\na=control:track2\nm=video 0\na=control:rtsp://other/ch0/track1\r\n"));
        assertThrows(IOException.class,()->Rtsp.track("m=audio 0\na=control:track1"));
        assertThrows(IOException.class,()->Rtsp.track("m=video 0\na=control:../xx"));
    }

    @Test(timeout=9000) public void localCamera() throws Exception {
        InetAddress local=InetAddress.getByName("127.0.0.1");
        try(ServerSocket server=new ServerSocket(0,1,local); Rtsp client=new Rtsp(s->{})) {
            FutureTask<Void> camera=new FutureTask<>(()->{
                try(Socket peer=server.accept()) {
                    peer.setSoTimeout(3500);
                    BufferedReader in=new BufferedReader(new InputStreamReader(peer.getInputStream(),StandardCharsets.US_ASCII));
                    OutputStream out=peer.getOutputStream();
                    int seq=0;
                    for(String method:new String[]{"DESCRIBE","SETUP","PLAY"}) {
                        String line=in.readLine();
                        assertTrue(line.startsWith(method+" rtsp://127.0.0.1:"));
                        if(method.equals("SETUP")) assertTrue(line.endsWith("/ch0/track1 RTSP/1.0"));
                        while (!in.readLine().isEmpty()) {}
                        String body=seq==0 ? "m=video 0 RTP/AVP 96\r\na=control:track1\r\n":"";
                        String reply="RTSP/1.0 200 OK\r\nCSeq: "+(++seq)+"\r\nSession: 42;timeout=65\r\nContent-Length: "+body.length()+"\r\n\r\n"+body;
                        out.write(reply.getBytes(StandardCharsets.US_ASCII));
                    }
                    byte[] data=rtp(1,true,24,0,2,103,7,0,2,104,8,0,2,101,9);
                    out.write(b(36,0,0,data.length)); out.write(data);
                }
                return null;
            });
            Thread t=new Thread(camera); t.setDaemon(true); t.start();
            List<byte[]> units=new ArrayList<>();
            client.run(local,local,server.getLocalPort(),new Avc((data,s,p)->{ units.add(data);client.close(); }));
            camera.get(2,TimeUnit.SECONDS);
            assertEquals(1,units.size());
        }
    }
}
