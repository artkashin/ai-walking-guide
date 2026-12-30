package com.artkashin.aiwalkingguide.m02s;

import java.util.Arrays;
import java.util.function.BiConsumer;

/** M02S large-data framing. No generic command interface exposed to the UI. */
final class Wire {
    static int checksum(byte[] b, int start, int end) {
        int crc = 65535;
        for (int i = start; i < end; i++) {
            crc ^= b[i] & 255;
            for (int j = 0; j < 8; j++)
                crc = (crc >>> 1) ^ ((crc & 1) != 0 ? 0xa001 : 0);
        }
        return crc;
    }
    static byte[] encode(int code, int... values) {
        byte[] b = new byte[6 + values.length];
        b[0] = (byte)0xbc;
        b[1] = (byte)code;
        b[2] = (byte)values.length;
        b[3] = (byte)(values.length >> 8);
        for (int i = 0; i < values.length; i++) b[i+6] = (byte)values[i];
        int c = checksum(b, 6, b.length);
        b[4] = (byte)c;
        b[5] = (byte)(c >> 8);
        return b;
    }
    static byte[] stream(boolean start) { return encode(0x41, 2, 1, start ? 0x14 : 0x15, 1); }
    static byte[] cameraIp() { return encode(0x41,2,3); }
    static byte[] speech(boolean on) { return encode(0x41,2,1,on?7:11); }
    static byte[] speechHeartbeat() { return encode(0x45,7,1); }

    // The transport header has already been consumed. Some firmware also
    // prefixes a batch with a separate six-byte frame header.
    static int speechOffset(int size) {
        if(size<40) return -1;
        int prefix=size%40;
        return prefix==0 || prefix==6 ? prefix : -1;
    }
    private final byte[] pending = new byte[8192];
    private int count;
    private int word(int pos) { return (pending[pos]&255) | ((pending[pos+1]&255)<<8); }
    int feed(byte[] chunk, BiConsumer<Integer,byte[]> sink) {
        int errors = 0;
        for (byte value : chunk) {
            if (count == 0 && value != (byte)0xbc) continue;
            pending[count++] = value;
            if (count < 6) continue;
            int size = word(2) + 6;
            if (size > pending.length) { errors++; count = 0; continue; }
            if (size != count) continue;
            count = 0;
            if (checksum(pending, 6, size) != word(4)) { errors++; continue; }
            sink.accept(pending[1]&255, Arrays.copyOfRange(pending, 6, size));
        }
        return errors;
    }
}
