package com.artkashin.aiwalkingguide.m02s;

import org.junit.Test;
import static org.junit.Assert.*;
import java.util.Arrays;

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
}
