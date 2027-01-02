package com.artkashin.aiwalkingguide.m02s;

import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.media.Image;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/** Sample the decoder on its own thread. Respect crop, row padding and interleaved chroma. */
final class VideoSample {
    static byte[] jpeg(Image image) {
        Rect r=image.getCropRect();
        int step=Math.max(1,(Math.max(r.width(),r.height())+639)/640);
        int w=(r.width()/step)&~1, h=(r.height()/step)&~1;
        if(w==0 || h==0) throw new IllegalArgumentException("Invalid video dimensions");
        byte[] nv21=new byte[w*h*3/2];
        Image.Plane[] planes=image.getPlanes();
        for(int p=0;p<3;p++) {
            int div=p==0?1:2;
            ByteBuffer data=planes[p].getBuffer();
            int row=planes[p].getRowStride(), pixel=planes[p].getPixelStride();
            int start=data.position()+(r.top/div)*row+(r.left/div)*pixel;
            int dest=p==0?0:w*h+(2-p);
            for(int y=0;y<h/div;y++) {
                int pos=start+y*step*row;
                for(int x=0;x<w/div;x++,pos+=step*pixel,dest+=div)
                    nv21[dest]=data.get(pos);
            }
        }
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        YuvImage frame=new YuvImage(nv21,ImageFormat.NV21,w,h,null);
        if(!frame.compressToJpeg(new Rect(0,0,w,h),78,out)) throw new IllegalStateException("JPEG");
        return out.toByteArray();
    }
}
