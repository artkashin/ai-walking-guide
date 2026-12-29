package com.artkashin.aiwalkingguide.m02s;

import java.io.ByteArrayOutputStream;

/** One photo per session. A 0xFD reply contains one indexed block, not necessarily a whole JPEG. */
final class Thumbnail {
    private final ByteArrayOutputStream image = new ByteArrayOutputStream();
    private int count = -1;
    private int next;
    static byte[] shoot() { return Wire.encode(0x41, 2,1,6,2,2,2); }
    byte[] request() { return Wire.encode(0xfd, 1, next & 255, next >>> 8); }
    int received() { return next; }
    int total() { return count; }
    private static int u16(byte[] p, int i) { return (p[i]&255) | ((p[i+1]&255)<<8); }
    boolean accept(byte[] p) {
        if(p.length<=5) throw new IllegalArgumentException("Пустой блок JPEG");
        int total=u16(p,1), index=u16(p,3);
        if(total<1 || total>2048 || index>=total || (count!=-1 && count!=total))
            throw new IllegalArgumentException("Некорректный счётчик JPEG");
        if(index<next) return false;
        if(index!=next) throw new IllegalArgumentException("Разрыв последовательности JPEG");
        if(image.size()+p.length-5>2097152) throw new IllegalArgumentException("JPEG больше 2 МБ");
        count=total;
        image.write(p,5,p.length-5);
        next++;
        return true;
    }
    byte[] complete() {
        if(next!=count) throw new IllegalStateException("Нет всех блоков");
        byte[] b=image.toByteArray();
        int n=b.length;
        if(n<=4 || b[0]!=-1 || b[1]!=(byte)0xd8 || b[n-2]!=-1 || b[n-1]!=(byte)0xd9)
            throw new IllegalArgumentException("Неполный JPEG");
        return b;
    }
}
