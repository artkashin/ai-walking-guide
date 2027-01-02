package com.artkashin.aiwalkingguide.m02s;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Consumer;

/** One IPv4 endpoint on the selected P2P interface. No redirects, server URLs or audio. */
final class Rtsp implements Closeable {
    private final Socket socket = new Socket();
    private DataInputStream input;
    private OutputStream output;
    private String root, session;
    private String stage="Подключение к камере";
    private int rejection;
    volatile long playingSince;
    String problem(Exception e) {
        if(rejection!=0)return stage+" · RTSP "+rejection;
        String detail=e instanceof SocketTimeoutException?"нет ответа":
            e instanceof ConnectException?"камера не принимает соединение":
            e instanceof NoRouteToHostException?"нет маршрута до камеры":
            e instanceof EOFException?"камера закрыла поток":
            e instanceof SocketException?"соединение прервано":
            e.getClass()==IOException.class && e.getMessage()!=null && e.getMessage().matches("[а-яА-ЯёЁa-zA-Z0-9 .·-]{1,60}")?
                e.getMessage():e.getClass().getSimpleName();
        return stage+" · "+detail;
    }
    boolean retry(Exception e) {
        return rejection==0 && (e instanceof SocketException || e instanceof SocketTimeoutException || e instanceof EOFException)
            || rejection==503;
    }
    private int sequence, channel;
    private final Consumer<String> log;
    Rtsp(Consumer<String> log) { this.log=log; }
    @Override public void close() { try { socket.close(); } catch(IOException ignored) {} }

    private void send(String method,String url,String extra) throws IOException {
        stage="RTSP "+method;
        String request=method+" "+url+" RTSP/1.0\r\nCSeq: "+(++sequence)+"\r\n"+
            "User-Agent: WalkingGuide/1\r\n"+(session==null?"":"Session: "+session+"\r\n")+extra+"\r\n";
        output.write(request.getBytes(StandardCharsets.US_ASCII));
    }
    private String line(int ch) throws IOException {
        StringBuilder s=new StringBuilder();
        while (ch!='\n') {
            if (ch<0) throw new EOFException();
            if (s.length()>8192) throw new IOException("RTSP header");
            if (ch!='\r') s.append((char)ch);
            ch=input.read();
        }
        return s.toString();
    }
    private String response(int first) throws IOException {
        String status=line(first);
        if (!status.startsWith("RTSP/1.0 200")) {
            if(status.matches("RTSP/1[.]0 [0-9]{3}.*"))rejection=Integer.parseInt(status.substring(9,12));
            throw new IOException("Ошибка ответа");
        }
        int len=0;
        for(int i=0;;i++) {
            if(i>100) throw new IOException("RTSP headers");
            String h=line(input.read());
            if (h.isEmpty()) break;
            int k=h.indexOf(':');
            if (k<0) continue;
            String value=h.substring(k+1).trim();
            switch (h.substring(0,k).toLowerCase(Locale.ROOT)) {
                case "content-length": len=Integer.parseInt(value); break;
                case "session":
                    session=value.split(";",2)[0].trim();
                    if(!session.matches("[a-zA-Z0-9_.$+-]{1,128}")) throw new IOException("Session");
                    break;
                case "transport":
                    java.util.regex.Matcher m=java.util.regex.Pattern.compile("interleaved=(\\d+)-").matcher(value);
                    if (m.find()) channel=Integer.parseInt(m.group(1));
                    break;
            }
        }
        if (len<0 || len>65536) throw new IOException("SDP length");
        byte[] body=new byte[len]; input.readFully(body);
        return new String(body, StandardCharsets.US_ASCII);
    }
    static String track(String sdp) throws IOException {
        boolean video=false;
        for (String part:sdp.split("\n")) {
            String l=part.trim();
            if(l.startsWith("m=")) video=l.startsWith("m=video ");
            if(video && l.startsWith("a=control:")) {
                String s=l.substring(10).trim();
                if(s.startsWith("rtsp://")) s=s.substring(s.lastIndexOf('/')+1);
                if(s.startsWith("/ch0/")) s=s.substring(5);
                else if(s.startsWith("ch0/")) s=s.substring(4);
                else if(s.startsWith("/")) s=s.substring(1);
                if(s.matches("[A-Za-z0-9_=-]{1,100}")) return s;
            }
        }
        throw new IOException("SDP без видеодорожки");
    }
    private void report() throws IOException {
        // Empty RR + SDES (CNAME "m02s"). TCP interleaving avoids UDP routing.
        byte[] report={36,(byte)(channel+1),0,24, (byte)128,(byte)201,0,1, 0x47,0x55,0x49,0x44,
            (byte)129,(byte)202,0,3, 0x47,0x55,0x49,0x44,1,4,109,48,50,115,0,0};
        output.write(report);
        // Avoid frequent control requests during the first keyframe.
    }
    void run(InetAddress local, InetAddress remote, Avc avc) throws IOException {
        run(local,remote,8554,avc);
    }
    void run(InetAddress local, InetAddress remote, int port, Avc avc) throws IOException {
        socket.bind(new InetSocketAddress(local,0));
        socket.connect(new InetSocketAddress(remote,port),3500);
        socket.setSoTimeout(4500); socket.setTcpNoDelay(true);
        root="rtsp://"+remote.getHostAddress()+":"+port+"/ch0";
        input=new DataInputStream(new BufferedInputStream(socket.getInputStream(),65536));
        output=socket.getOutputStream();
        send("DESCRIBE",root,"Accept: application/sdp\r\n");
        String video=track(response(input.read()));
        send("SETUP",root+"/"+video,"Transport: RTP/AVP/TCP;unicast;interleaved=0-1\r\n");
        response(input.read());
        if(session==null) throw new IOException("Нет RTSP Session");
        send("PLAY",root,"Range: npt=0.000-\r\n");
        response(input.read());
        stage="Видео H.264";
        playingSince=System.nanoTime()/1000000L;
        log.accept("RTSP PLAY · ожидаю ключевой кадр");
        long last=System.nanoTime();
        while(!socket.isClosed()) {
            int first=input.readUnsignedByte();
            if(first!=36) { response(first); continue; }
            int id=input.readUnsignedByte();
            byte[] packet=new byte[input.readUnsignedShort()];
            input.readFully(packet);
            if(id==channel) avc.packet(packet);
            long now=System.nanoTime();
            if(now-last>25000000000L) { report(); send("OPTIONS",root,""); stage="Видео H.264"; last=now; }
        }
    }
}
