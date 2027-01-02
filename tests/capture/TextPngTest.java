package cn.fieldlens.mobile;

import java.awt.image.BufferedImage;
import java.io.*;
import java.util.Arrays;
import javax.imageio.ImageIO;

public final class TextPngTest {
    static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}

    static BufferedImage decode(TextPng png,int height,int bits) throws IOException {
        check(png.data[24]==bits && png.data[25]==0,"PNG grayscale depth");
        BufferedImage im=ImageIO.read(new ByteArrayInputStream(png.data));
        check(im.getWidth()==png.width && im.getHeight()==height,"dimensions");
        return im;
    }

    private static void test(int w,int bits,boolean dark) throws Exception {
        int h=31,white=(1<<bits)-1;
        int[] pixels=new int[w*h];
        for(int y=0;y<h;y++)for(int x=0;x<w;x++){
            int v=24+30*x/w+(y%3);
            pixels[y*w+x]=(dark?v:255-v)*0x10101;
        }
        TextPng blank=TextPng.encode(pixels,w,h,bits);
        check(blank.width==w,"blank dimensions");
        int end=w>90?w-23:w-1;
        for(int i=0;i<3;i++)pixels[(4+i)*w+end-i]=dark?255<<(8*i):0xffffff^(255<<(8*i));
        for(int x=7;x<19;x++)pixels[20*w+x]=dark?0xffffff:0;
        int[] before=pixels.clone();
        TextPng png=TextPng.encode(pixels,w,h,bits);
        check(Arrays.equals(before,pixels),"original pixels changed");
        check(png.width==Math.min(w,end+9),"right trim");
        BufferedImage im=decode(png,h,bits);
        for(int y=0;y<h;y++)for(int x=0;x<png.width;x++){
            boolean ink=y>=4 && y<=6 && x==end-y+4 || y==20 && x>=7 && x<19;
            int v=im.getRaster().getSample(x,y,0);
            check(ink?v<white:v==white,"sample "+x+","+y+" depth="+bits);
        }
    }
    public static void main(String[] args) throws Exception {
        int[] steps=new int[80*19];
        for(int j=1;j<=3;j++)for(int y=8;y<=10;y++)for(int x=0;x<3;x++)
            steps[y*80+10*j+x]=(24+77*j)*0x10101;
        for(int b:new int[]{1,2,4,8}){
            BufferedImage im=decode(TextPng.encode(steps,80,19,b),19,b);
            int white=(1<<b)-1;
            for(int j=0;j<=3;j++)
                check(im.getRaster().getSample(10*j+1,9,0)==white-(white*j+1)/3,"gray ramp "+b);
        }
        for(int b:new int[]{1,2,4,8})for(boolean dark:new boolean[]{true,false}){
            test(85,b,dark);test(141,b,dark);
        }
        for(int bits:new int[]{0,3,5,16})try{
            TextPng.encode(new int[4],2,2,bits);
            throw new AssertionError("invalid depth");
        }catch(IllegalArgumentException expected){ /* invalid */ }
        System.out.println("Text PNG 1/2/4/8-bit round trips passed");
    }
}
