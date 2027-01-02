package cn.fieldlens.mobile;

import java.io.*;
import java.util.Arrays;
import java.util.Random;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;

public final class PageScanTest {
    private static final int W=600,H=216,TAG=240;
    private static void check(boolean ok,String msg){if(!ok)throw new AssertionError(msg);}
    private static int[] pattern(int seed,int length){
        Random rng=new Random(seed);
        int[] pixels=new int[length];
        for(int p=0;p<length;p++)pixels[p]=rng.nextInt(13)==0?0xffffff:0x202020;
        return pixels;
    }
    public static void main(String[] args) throws Exception {
        File root=new File(args[0]);
        int[] a=pattern(12,W*H),b=pattern(44,W*H),tab=pattern(76,TAG*20);
        PageScan scan=new PageScan(new File(root,"normal"),W,H,5,TAG);
        check(scan.reference(tab),"reference");
        check(scan.sample(b,tab,10)==PageScan.HOME,"home");
        check(scan.sample(a,tab,10)==0 && scan.duplicates==1,"stale");
        check(scan.sample(new int[W*H],tab,300)==0 && scan.sample(new int[W*H],tab,380)==0,"blank screen");
        check(scan.sample(a,tab,450)==0 && scan.sample(a,tab,520)==PageScan.NEXT,"first stable view");
        check(scan.sample(b,tab,900)==0 && scan.sample(b,tab,980)==PageScan.NEXT,"second stable view");
        check(scan.sample(b,tab,1300)==0 && scan.sample(b,tab,1380)==PageScan.NEXT && scan.same==1,"one repeat");
        check(scan.sample(b,tab,1800)==0 && scan.sample(b,tab,1880)==0,"second repeat");
        check(scan.terminal && scan.phase.equals("partial") && scan.reason.equals("unchanged_after_pagedown"),"no proof of EOF");
        check(scan.book.sealed==2 && scan.book.tiles.size()==2 && scan.scrolls==3,"two pages");
        for(int i=0;i<2;i++){
            BufferedImage im=ImageIO.read(scan.book.tiles.get(i).file);
            int[] raw=im.getRGB(0,0,W,H,null,0,W);
            for(int x=0;x<raw.length;x++)raw[x]&=0xffffff;
            check(Arrays.equals(i==0?a:b,raw),"original pixels in order");
        }
        PageScan swapped=new PageScan(new File(root,"swap"),W,H,4,TAG);
        check(swapped.reference(tab),"tab before change");
        check(swapped.sample(a,pattern(11,tab.length),10)==0 && swapped.reason.equals("tab_changed"),"wrong tab before Home");
        PageScan limited=new PageScan(new File(root,"limit"),W,H,1,TAG);
        check(limited.reference(tab),"tab before limited capture");
        limited.sample(b,tab,10);limited.sample(a,tab,400);
        check(limited.sample(a,tab,460)==0 && limited.reason.equals("page_limit") && limited.scrolls==0,"bounded");
        PageScan cancelled=new PageScan(new File(root,"cancel"),W,H,3,TAG);
        check(cancelled.reference(tab),"tab before cancellation");
        cancelled.stop("cancelled","cancelled");
        check(cancelled.sample(a,tab,1000)==0 && cancelled.book.sealed==0,"cancel before Home");
        PageScan fast=new PageScan(new File(root,"pipelined"),W,H,5,TAG);
        fast.pipeline();
        check(fast.reference(tab),"reference for fast mode");
        int[] track=new int[4*200];
        Arrays.fill(track,0,64,0xaaaaaa);
        fast.scrollbar(track,4);
        fast.sample(b,tab,10);fast.afterKey(80);
        check(fast.sample(b,tab,120)==0 && fast.sample(b,tab,160)==0 && fast.unchangedFrames==1,"stale after key");
        int[] dst=fast.buffer();
        System.arraycopy(a,0,dst,0,a.length);
        check(fast.sample(dst,tab,200)==0 && fast.sample(dst,tab,240)==PageScan.NEXT,"early stable view");
        Arrays.fill(track,0);Arrays.fill(track,4*174,4*190,0xaaaaaa);
        fast.scrollbar(track,4);
        int[] next=fast.buffer();
        check(next!=dst,"encoder owns first buffer");
        System.arraycopy(b,0,next,0,b.length);
        fast.afterKey(300);
        check(fast.sample(next,tab,340)==0 && fast.sample(next,tab,380)==PageScan.NEXT,"second buffer");
        fast.afterKey(400);
        check(fast.sample(b,tab,450)==0 && fast.sample(b,tab,495)==0 && !fast.terminal,"no early stop");
        check(fast.sample(b,tab,750)==0 && fast.endHint && fast.terminal && fast.same==1,"scrollbar cue");
        check(fast.book.sealed==2 && fast.book.tiles.size()==2,"drained");
        for(int i=0;i<2;i++)
            check(fast.book.tiles.get(i).sha256.equals(scan.book.tiles.get(i).sha256),"async content");
        // A repeated block may be a different page. Motion in the scrollbar
        // keeps both pages, and a second highlight must not fast-forward EOF.
        PageScan repeated=new PageScan(new File(root,"repeated"),W,H,6,TAG);
        repeated.reference(tab);
        repeated.sample(b,tab,10);
        Arrays.fill(track,0);Arrays.fill(track,4*12,4*28,0xaaaaaa);
        repeated.scrollbar(track,4);
        repeated.sample(a,tab,100);
        check(repeated.sample(a,tab,150)==PageScan.NEXT,"first repeated block");
        Arrays.fill(track,0);Arrays.fill(track,4*174,4*190,0xaaaaaa);
        repeated.scrollbar(track,4);
        repeated.sample(a,tab,500);
        check(repeated.sample(a,tab,550)==PageScan.NEXT && repeated.book.sealed==2 &&
            repeated.same==0,"keep identical text when thumb advanced");
        Arrays.fill(track,4*45,4*61,0xaaaaaa);
        repeated.scrollbar(track,4);
        repeated.sample(a,tab,900);
        check(repeated.sample(a,tab,950)==PageScan.NEXT && repeated.same==1 &&
            !repeated.endHint && !repeated.terminal,"ambiguous scrollbar is not a shortcut");
        Arrays.fill(track,0);repeated.scrollbar(track,4);
        repeated.sample(a,tab,1300);
        check(repeated.sample(a,tab,1350)==0 && repeated.terminal && !repeated.endHint &&
            repeated.same==2 && repeated.phase.equals("partial"),"missing thumb falls back to two repeats");
        PageScan interrupted=new PageScan(new File(root,"interrupted"),W,H,5,TAG);
        interrupted.pipeline();interrupted.reference(tab);interrupted.sample(b,tab,10);
        interrupted.sample(a,tab,75);interrupted.sample(a,tab,115);interrupted.stop("cancelled","cancelled");
        check(interrupted.book.sealed==1 && interrupted.terminal,"cancel drains pending file");
        PageScan bad=new PageScan(scan.book.tiles.get(0).file,W,H,5,TAG);
        bad.pipeline();bad.reference(tab);bad.sample(b,tab,10);bad.sample(a,tab,50);bad.sample(a,tab,90);
        try{bad.stop("partial","test");throw new AssertionError("write error omitted");}
        catch(IOException expected){bad.failed();}
        check(bad.book.sealed==0 && "failed".equals(bad.phase),"failed write not published");
        System.out.println("PageDown order, unchanged view, limits, blank, stale, tab and cancel passed");
    }
}
