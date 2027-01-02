package cn.fieldlens.mobile;

import java.io.*;
import java.util.Arrays;
import java.util.zip.DeflaterOutputStream;

/** Lossy reading copy. No font, line grid or character recognition required. */
final class TextPng {
    final int width;
    final byte[] data;

    private TextPng(int width,byte[] data){this.width=width;this.data=data;}

    private static boolean dark(int[] rgb){
        int low=0,n=0;
        for(int i=0;i<rgb.length;i+=Math.max(1,rgb.length/4093)){
            int c=rgb[i];
            if((c>>16&255)+2*(c>>8&255)+(c&255)<512)low++;
            n++;
        }
        return low*2>n;
    }

    // A saturated keyword may stand out in just one channel.
    private static int signal(int c,boolean dark){
        int r=c>>16&255,g=c>>8&255,b=c&255;
        int avg=(r+2*g+b)>>2;
        int extreme=dark?Math.max(r,Math.max(g,b)):255-Math.min(r,Math.min(g,b));
        return (extreme+3*(dark?avg:255-avg))>>2;
    }

    static TextPng encode(int[] rgb,int w,int h,int bits) throws IOException {
        if(w<=0 || h<=0 || (long)w*h!=rgb.length || (bits!=1 && bits!=2 && bits!=4 && bits!=8))
            throw new IllegalArgumentException("text PNG dimensions or bit depth");
        int levels=(1<<bits)-1;
        boolean dark=dark(rgb);
        byte[] signal=new byte[rgb.length],samples=new byte[rgb.length];
        for(int i=0;i<rgb.length;i++)signal[i]=(byte)signal(rgb[i],dark);
        int[] hist=new int[64];
        int right=0;
        // Estimate the background locally to follow screen glare and rolling bands.
        // Balance the last block so a single dot never fills a narrow edge block.
        int nx=Math.max(1,(w+16)/32),ny=Math.max(1,h/12);
        for(int by=0;by<ny;by++)for(int bx=0;bx<nx;bx++){
            int x0=bx*w/nx,x1=(bx+1)*w/nx,y0=by*h/ny,y1=(by+1)*h/ny;
            Arrays.fill(hist,0);
            for(int y=y0;y<y1;y++)for(int x=x0;x<x1;x++){
                hist[(signal[y*w+x]&255)>>2]++;
            }
            int left=(x1-x0)*(y1-y0)/4,bg=0;
            while(left>=hist[bg])left-=hist[bg++];
            int floor=bg*4+24;
            int span=Math.max(64,255-floor);
            for(int y=y0;y<y1;y++)for(int x=x0;x<x1;x++){
                int p=y*w+x;
                int v=signal[p]&255;
                // Restore thin strokes after camera blur, before reducing bit depth.
                int near=(signal[x==0?p:p-1]&255)+(signal[x==w-1?p:p+1]&255)
                    +(signal[y==0?p:p-w]&255)+(signal[y==h-1?p:p+w]&255);
                int ink=Math.max(0,v+(4*v-near)*3/8-floor);
                int q=Math.min(levels,(ink*levels+span/2)/span);
                if(q>0 && x>=right)right=x+1;
                samples[p]=(byte)(levels-q);
            }
        }
        // Keep the origin and every scanline, including blank lines. Never scale.
        int width=right==0?w:Math.min(w,right+8);
        return new TextPng(width,pack(samples,w,width,h,bits));
    }

    private static byte[] pack(byte[] samples,int stride,int width,int height,int bits) throws IOException {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        DataOutputStream png=new DataOutputStream(bytes);
        png.writeLong(0x89504e470d0a1a0aL);
        ByteArrayOutputStream buffer=new ByteArrayOutputStream();
        DataOutputStream header=new DataOutputStream(buffer);
        header.writeInt(width);header.writeInt(height);header.writeByte(bits);
        header.writeInt(0); // grayscale, deflate, standard filters, no interlace
        CaptureBook.chunk(png,"IHDR",buffer.toByteArray(),13);
        buffer.reset();
        int perByte=8/bits;
        byte[] row=new byte[1+(width+perByte-1)/perByte];
        try(DeflaterOutputStream z=new DeflaterOutputStream(buffer)){
            for(int y=0;y<height;y++){
                // Filter 0, most significant sample first, pad each row independently.
                for(int x=0,k=1;x<width;k++){
                    int v=0;
                    for(int shift=8-bits;shift>=0 && x<width;shift-=bits)
                        v|=(samples[y*stride+x++]&255)<<shift;
                    row[k]=(byte)v;
                }
                z.write(row);
            }
        }
        byte[] compressed=buffer.toByteArray();
        CaptureBook.chunk(png,"IDAT",compressed,compressed.length);
        CaptureBook.chunk(png,"IEND",row,0);
        return bytes.toByteArray();
    }
}
