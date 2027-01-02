package cn.fieldlens.mobile;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import javax.imageio.ImageIO;

/** Ground truth belongs to the renderer and the final comparator, never the stitcher. */
public final class CaptureReplay {
    static final int W=1664,H=30,N=30,G=84;
    static final int[] TAB={0xffffffff,0xff252525,0xff707070,0xff151515,0xffafafaf};
    static final String[] TYPES={"java","vue","xml","sql"};
    static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    private static final class Board {
        final int total;
        final int[] image;
        final String[] text;
        Board(int total,String type,boolean dark){
            this.total=total;text=new String[total];
            BufferedImage source=new BufferedImage(W,H*Math.max(N,total),BufferedImage.TYPE_INT_RGB);
            image=((DataBufferInt)source.getRaster().getDataBuffer()).getData();
            Graphics2D g=source.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(new Color(dark?0x1e2025:0xfcfcfc));g.fillRect(0,0,W,source.getHeight());
            Font font=new Font("Consolas",Font.PLAIN,20);
            if(!font.getFamily().equals("Consolas"))font=new Font("Monospaced",Font.PLAIN,19);
            g.setFont(font);
            int advance=g.getFontMetrics().charWidth('1');
            for(int i=1;i<=total;i++){
                int y=(i-1)*H+21;
                g.setColor(new Color(dark?0xa2aab7:0x606978));
                g.drawString(""+i,G-9-(""+i).length()*advance,y);
                String s;
                switch(type){
                    case "sql": s="SELECT id, code_"+i+" FROM inventory WHERE price != "+i+".07;";break;
                    case "xml": s=i==1?"<lines>":i==total?"</lines>":"    <line id=\""+i+"\">"+(i%8)+"</line>";break;
                    case "vue": s=i==1?"<template>":i==total?"</template>":"    <span v-if=\"qty != "+i+"\">{{ qty }}</span>";break;
                    default: s=i==1?"final class CaptureExample {":i==total?"}":
                        i%83>=63?"":i%53>=46?"    // repeated block { }":
                        "    static boolean item_"+i+"(int id) { return id != "+(i+1)+" && id == "+i+"; }";
                }
                if(i%19==0 && i<total && type.equals("java"))s+="  // 核对金额 0.03，编号 "+i;
                text[i-1]=s;
                g.setColor(new Color(dark?0xc7d4e6:0x222633));
                int marker=s.indexOf("核对");
                g.drawString(marker<0?s:s.substring(0,marker),G+12,y);
                if(marker>=0){
                    g.setFont(new Font("Microsoft YaHei",Font.PLAIN,17));
                    g.setColor(new Color(dark?0x8dcf98:0x177039));
                    g.drawString(s.substring(marker),G+12+marker*advance,y);g.setFont(font);
                }
            }
            g.dispose();
        }
        int[] screen(CaptureRun run,int first){
            int[] p=run.buffer();
            System.arraycopy(image,(first-1)*H*W,p,0,p.length);
            return p;
        }
    }
    static CaptureRun run(File output,int expected,int hz){
        CaptureRun job=new CaptureRun(new CodeRows(W,N,H,G,0,expected),new CaptureBook(output,W,H),4,2,hz);
        check(job.reference(TAB),"reference");
        return job;
    }
    static int pair(CaptureRun run,Board board,int first) throws Exception {
        int before=run.frames;
        check(run.sample(board.screen(run,first),TAB,before*10L+1)==0,"single exposure accepted");
        int ticks=run.sample(board.screen(run,first),TAB,before*10L+2);
        check(run.terminal || ticks!=0,"page "+first+" rejected "+run.lastReject);
        return ticks;
    }
    static void compare(Board board,CaptureRun job) throws Exception {
        int n=0;
        for(CaptureBook.Tile tile:job.book.tiles){
            check(tile.first==n+1,"gap at "+n);
            BufferedImage img=ImageIO.read(tile.file);
            check(img!=null && img.getWidth()==W && img.getHeight()==(tile.last-n)*H,"tile size");
            int[] pixels=new int[W];
            for(int y=0;y<img.getHeight();y++){
                img.getRGB(0,y,W,1,pixels,0,W);
                for(int x=0;x<W;x++)if((pixels[x]&0xffffff)!=(board.image[(n*H+y)*W+x]&0xffffff))
                    throw new AssertionError("pixel mismatch at "+x+","+(n*H+y));
            }
            n=tile.last;
        }
        check(n==board.total && job.book.sealed==n && "complete".equals(job.phase),"incomplete "+n+" "+job.reason);
    }
    static void faultCases(File root) throws Exception {
        // The one-tick probe can round up to four lines on a real display.
        // Six ticks then span 19 lines. Five more would leave a short tail.
        Board rounded=new Board(71,"java",true);
        CaptureRun end=run(new File(root,"rounded-probe"),71,10);
        check(pair(end,rounded,1)==-1 && pair(end,rounded,5)==-6,"rounded probe");
        check(pair(end,rounded,24)==-6,"use the measured multi-tick rate near EOF");
        check(pair(end,rounded,42)==0 && end.scrolls==3,"no extra tail scroll");
        compare(rounded,end);
        Board b=new Board(110,"java",true);
        CaptureRun r=run(new File(root,"fault"),110,10);
        check(pair(r,b,1)==-1,"first trial");
        check(r.sample(b.screen(r,1),TAB,3)==0 && r.duplicates==1,"stationary");
        check(r.sample(b.screen(r,4),TAB,3)==0 && r.duplicates==2,"stale");
        check(pair(r,b,4)==-8,"measured ticks");
        check(pair(r,b,38)>0 && r.repairs==1 && r.book.covered==33,"overshoot");
        check(pair(r,b,28)<0 && r.corrected==1,"repair");
        r.stop("cancelled","cancelled");
        check(r.sample(b.screen(r,31),TAB,120)==0 && r.book.covered==57,"cancelled");
        try{r.resume(63);throw new AssertionError("wrong gap");}catch(IllegalArgumentException ok){}
        r.resume(58);
        check(pair(r,b,28)<0 && r.book.covered==57,"resume anchor");
        check(pair(r,b,52)<0 && pair(r,b,76)<0 && pair(r,b,81)==0,"bottom clamp");
        compare(b,r);
        r=run(new File(root,"two-repairs"),110,10);pair(r,b,1);pair(r,b,4);
        check(pair(r,b,38)>0,"first correction");
        check(r.sample(b.screen(r,38),TAB,61)==0 && r.scrolls==3,"stuck correction");
        check(r.sample(b.screen(r,36),TAB,62)==0 && r.sample(b.screen(r,36),TAB,63)>0,"second measured correction");
        check(r.sample(b.screen(r,35),TAB,64)==0 && r.sample(b.screen(r,35),TAB,65)==0 &&
            r.repairs==2 && "partial".equals(r.phase) && r.book.sealed==33,"repair cap");
        r=run(new File(root,"fault-tab"),110,10);pair(r,b,1);
        check(r.sample(b.screen(r,4),new int[TAB.length],33)==0 && "tab_changed".equals(r.reason)
                && !r.labelFocusNeeded(),"tab");
        r=run(new File(root,"fault-gap"),110,10);pair(r,b,1);
        int[] pixels=b.screen(r,10);
        System.arraycopy(b.image,23*H*W,pixels,12*H*W,H*W);
        check(r.sample(pixels,TAB,33)==0 && r.rejected==1 && r.book.covered==30,"fold/torn");
        pixels=b.screen(r,10);
        Arrays.fill(pixels,0);
        check(r.sample(pixels,TAB,34)==0 && r.rejected==2,"blur");
        for(int i=0;i<2;i++){
            pixels=b.screen(r,10);
            for(int y=0;y<H;y++)Arrays.fill(pixels,y*W+G,(y+1)*W,0);
            check(r.sample(pixels,TAB,35+i)==0,"intervention");
        }
        check("overlap_changed".equals(r.reason) && r.book.sealed==30,"wrong seam");
        r=run(new File(root,"unknown"),0,10);pair(r,b,1);
        r.stop("partial","no_progress");
        check(!"complete".equals(r.phase) && r.book.sealed==30,"unknown EOF");
        CaptureRun source=run(new File(root,"step-source"),110,20);
        int top=1;
        while(!source.terminal)top=Math.min(81,top-3*pair(source,b,top));
        compare(b,source);
        r=run(new File(root,"step-new"),110,20);r.suggest(source);
        check(pair(r,b,1)==-8 && r.reusedStep,"step hint");
        check(pair(r,b,33)>0 && r.book.covered==30,"changed scroll multiplier");
        check(pair(r,b,25)<0 && r.book.covered==54,"correct changed multiplier");
        r.stop("paused","interrupted");
        CaptureRun next=run(new File(root,"step-ignore"),110,20);next.suggest(r);
        check(pair(next,b,1)==-1 && !next.reusedStep,"paused hint");
        next.stop("cancelled","test");
        next=run(new File(root,"step-small"),35,20);
        Board shortFile=new Board(35,"java",true);
        pair(next,shortFile,1);pair(next,shortFile,4);pair(next,shortFile,6);
        r=run(new File(root,"step-clamped"),110,20);r.suggest(next);
        check(pair(r,b,1)==-1 && !r.reusedStep,"EOF cannot train a step");
        r.stop("cancelled","test");
        check(!new CodeRows(W,N,H-1,G,0,110).matchesFont(source.rows),"uncalibrated font");
        CaptureRun primed=run(new File(root,"proof"),110,20);
        primed.prime(b.screen(primed,1),100);
        check(primed.sample(b.screen(primed,1),TAB,100)==0 && primed.book.covered==0,"same exposure");
        check(primed.sample(b.screen(primed,1),TAB,150)==-1 && primed.proofUsed &&
            primed.book.spans.get(0).frame==1 && primed.book.spans.get(0).time==150,"live frame only");
        primed.stop("cancelled","done");
        primed=run(new File(root,"stale-proof"),110,20);
        primed.prime(b.screen(primed,1),100);
        check(primed.sample(b.screen(primed,1),TAB,601)==0 && primed.book.covered==0,"expired reference");
        check(primed.sample(b.screen(primed,1),TAB,651)==-1 && !primed.proofUsed,"two fresh frames");
        primed.stop("cancelled","done");
        primed=run(new File(root,"mismatch-proof"),110,20);
        primed.prime(b.screen(primed,1),100);
        int[] altered=b.screen(primed,1);
        altered[H*W*3+16*W+122]^=0xffffff;
        check(primed.sample(altered,TAB,150)==0 && primed.reason.equals("reference_changed") &&
            primed.book.covered==0 && primed.scrolls==0,"one pixel conflict");
        FinderRate rate=new FinderRate();
        for(int fps:new int[]{30,60}){
            rate.reset();
            for(int i=0;i<=fps*3;i++){
                long clock=1000L*i/fps;
                rate.frame(i+1,clock);rate.frame(i+1,clock+1);
            }
            check(rate.fps(3000)==fps && rate.fps(3401)==0,"cadence or stale finder");
        }
        System.out.println("Interruption, resume, stale, fold, blur, file change, overshoot, overlap and EOF checks passed");
    }
    static void export(File dir,Board b,CaptureRun r) throws Exception {
        Files.write(new File(dir,"CaptureExample.java").toPath(),Arrays.asList(b.text),StandardCharsets.UTF_8);
        try(PrintWriter w=new PrintWriter(new File(dir,"lines.csv"),"UTF-8")){
            w.println("line,tile,tile_y,height,source_frame,editor_y,gutter_confidence_pct");
            for(CaptureBook.Span span:r.book.spans)for(int i=span.first;i<=span.last;i++){
                CaptureBook.Tile t=r.book.tiles.get((i-1)/CaptureBook.TILE_LINES);
                w.println(i+","+t.file.getName()+","+(i-t.first)*H+","+H+","+span.frame+","+(span.sourceTop+(i-span.first)*H)+","+span.quality);
            }
        }
        try(PrintWriter w=new PrintWriter(new File(dir,"tiles.csv"),"UTF-8")){
            w.println("tile,first,last,bytes,sha256");
            for(CaptureBook.Tile t:r.book.tiles)w.println(t.file.getName()+","+t.first+","+t.last+","+t.file.length()+","+t.sha256);
        }
        BufferedImage frame=new BufferedImage(1920,1080,BufferedImage.TYPE_INT_RGB);
        Graphics2D g=frame.createGraphics();
        g.setColor(new Color(0x24262c));g.fillRect(0,0,1920,1080);
        g.setColor(Color.WHITE);g.setFont(new Font("Consolas",Font.PLAIN,20));g.drawString("CaptureExample.java",140,60);
        g.dispose();frame.setRGB(128,90,W,N*H,b.image,0,W);
        ImageIO.write(frame,"PNG",new File(dir,"first-screen.png"));
        // The product streams tiles. This bounded test fixture also exports a single PNG
        // reconstructed only from those tiles for side-by-side manual inspection.
        BufferedImage longImage=new BufferedImage(W,H*b.total,BufferedImage.TYPE_INT_RGB);
        Graphics2D join=longImage.createGraphics();
        for(CaptureBook.Tile tile:r.book.tiles){
            BufferedImage part=ImageIO.read(tile.file);
            join.drawImage(part,0,(tile.first-1)*H,null);part.flush();
        }
        join.dispose();
        ImageIO.write(longImage,"PNG",new File(dir,"long.png"));
        longImage.flush();
    }
    static void replay(Board b,File dir,int hz,boolean pace,boolean export,PrintWriter csv,String mode) throws Exception {
        long start=System.nanoTime();
        CaptureRun r=run(dir,b.total,hz);
        int first=1;
        long mark=start;
        while(!r.terminal){
            int ticks=pair(r,b,first);
            if(ticks==0)break;
            first=Math.min(b.total-N+1,first-ticks*3);
            if(pace){
                long delay=mark+1000000000L/hz-System.nanoTime();
                if(delay>0)Thread.sleep(delay/1000000L,(int)(delay%1000000L));
                mark=System.nanoTime();
            }
        }
        long elapsed=System.nanoTime()-start;
        compare(b,r);
        if(export)export(dir,b,r);
        if(csv!=null){
            csv.printf(Locale.ROOT,"%s,%d,%d,%d,%d,%d,%d,%.3f,%.2f,%.2f,%d%n",mode,pace?hz:0,b.total,r.book.spans.size(),
                r.frames,r.repairs,r.rejected,elapsed/1e6,(r.book.spans.size()-1)*1e9/elapsed,b.total*1e9/elapsed,r.book.bytes);
            csv.flush();
        }
    }
    // Synthetic camera disturbance. Apply one-pixel lens spread, fractional horizontal
    // drift, rolling bands and independent sensor noise. No source text enters the reader.
    static int[] exposure(Board b,CaptureRun job,int first,int serial,int jitter,int noise){
        int[] a=job.buffer();
        int pos=(first-1)*H*W;
        int seed=serial+100;
        for(int y=0;y<H*N;y++){
            int band=(int)Math.round(5*Math.sin((y+serial*11)*.095));
            for(int x=0;x<W;x++){
                int p=pos+y*W+x;
                int left=p-(x>0?1:0),right=p+(x<W-1?1:0);
                int above=p-(y>0?W:0),below=p+(y<N*H-1?W:0);
                int v=4*CodeRows.gray(b.image[p])+(1+jitter)*CodeRows.gray(b.image[left])+
                    (1-jitter)*CodeRows.gray(b.image[right])+CodeRows.gray(b.image[above])+CodeRows.gray(b.image[below]);
                seed=seed*1664525+1013904223;
                v=Math.min(255,Math.max(0,v/8+band+((seed>>>16)%(2*noise+1))-noise));
                a[y*W+x]=0xff000000|v*0x10101;
            }
        }
        return a;
    }
    static void camera(File root) throws Exception {
        Board board=new Board(1000,"java",true);
        try(PrintWriter out=new PrintWriter(new File(root,"camera.csv"),"UTF-8")){
            out.println("noise,jitter_px,covered,accepted,rejected,phase,reason,pixels_checked");
            for(int[] level:new int[][]{{3,0},{5,1},{10,1},{20,1}}){
                int noise=level[0],jitter=level[1],first=1;
                CaptureRun job=run(new File(root,"camera-"+noise),board.total,10);
                ArrayList<Integer> origins=new ArrayList<>();
                for(int i=1;i<=160 && !job.terminal;i++){
                    int ticks=job.sample(exposure(board,job,first,i,(i%2)*jitter,noise),TAB,i);
                    origins.add(first);
                    if(ticks!=0)first=Math.min(board.total-N+1,first-ticks*3);
                    if(job.rejected>6)job.stop("partial",job.lastReject);
                }
                if(!job.terminal)job.stop("partial",job.lastReject.isEmpty()?"no_progress":job.lastReject);
                if(noise<=10)check(job.phase.equals("complete"),"unexpected loss at +/-"+noise);
                int checked=0;
                BufferedImage tile=null;int previous=-1;
                for(CaptureBook.Span span:job.book.spans){
                    int serial=(int)span.time,origin=origins.get(serial-1);
                    check(span.frame==serial,"picked frame ID does not match its timestamp");
                    int[] original=exposure(board,job,origin,serial,(serial%2)*jitter,noise);
                    for(int row=span.first;row<=span.last;row++){
                        int part=(row-1)/CaptureBook.TILE_LINES;
                        if(previous!=part){tile=ImageIO.read(job.book.tiles.get(part).file);previous=part;}
                        int y0=((row-1)%CaptureBook.TILE_LINES)*H;
                        int[] pixels=tile.getRGB(0,y0,W,H,null,0,W);
                        for(int x=0;x<pixels.length;x++)check(pixels[x]==original[(row-origin)*W*H+x],"wrong source pixels");
                        checked++;
                    }
                }
                check(checked==job.book.covered,"unindexed noise run");
                out.println(noise+","+(jitter*.25)+","+checked+","+job.book.spans.size()+","+job.rejected+","+
                    job.phase+","+job.reason+","+(checked*H*W));
                System.out.println("Camera noise +/-"+noise+" jitter "+(jitter*.25)+" verified "+checked+" rows "+job.phase+" "+job.reason);
            }
        }
    }
    // Offline comparator only. No phone input here. A new position every sample, with
    // a half-line phase on alternating exposures. Single-frame acceptance has less evidence.
    static void continuous(Board b,File dir,int hz,PrintWriter csv) throws Exception {
        CaptureRun job=run(dir,b.total,hz);
        int[][] buffers={new int[W*N*H],new int[W*N*H]};
        int n=0,bottom=(b.total-N)*H;
        CodeRows.Page prev=null;
        long start=System.nanoTime(),mark=start;
        for(int offset=0;;offset=Math.min(bottom,offset+H*24+H/2)){
            int[] p=buffers[n%2];
            System.arraycopy(b.image,offset*W,p,0,p.length);
            CodeRows.Page page=job.rows.inspect(p,System.nanoTime()/1000000,n==0);
            if(prev!=null)check(page.first>prev.first && prev.last()-page.first+1>=4 &&
                job.rows.agrees(prev,page,page.first,prev.last()),"continuous seam "+page.first);
            job.book.append(page,++n);
            prev=page;
            if(offset==bottom)break;
            long delay=mark+1000000000L/hz-System.nanoTime();
            if(delay>0)Thread.sleep(delay/1000000L,(int)(delay%1000000L));
            mark=System.nanoTime();
        }
        job.stop("complete","");
        long elapsed=System.nanoTime()-start;
        compare(b,job);
        csv.printf(Locale.ROOT,"continuous_replay,%d,%d,%d,%d,0,0,%.3f,%.2f,%.2f,%d%n",hz,b.total,n,n,
            elapsed/1e6,(n-1)*1e9/elapsed,b.total*1e9/elapsed,job.book.bytes);
        csv.flush();
    }
    public static void main(String[] args) throws Exception {
        ImageIO.setUseCache(false);
        File root=new File(args[0]);Files.createDirectories(root.toPath());
        if(args.length>1 && "camera".equals(args[1])){camera(root);return;}
        faultCases(root);
        if(args.length==1){
            replay(new Board(1000,"java",true),new File(root,"sample"),10,false,false,null,"single");
            System.out.println("1000 source lines pixel-exact");return;
        }
        try(PrintWriter csv=new PrintWriter(new File(root,"replay.csv"),"UTF-8")){
            csv.println("mode,target_hz,lines,accepted,sampled,repairs,rejected,ms,updates_per_s,lines_per_s,bytes");
            for(int i=0;i<50;i++){
                int lines=i<5?new int[]{1,7,10,29,30}[i]:31+(i*59)%137;
                String type=TYPES[i%4];
                replay(new Board(lines,type,i%3!=0),new File(root,"regression/"+i+"-"+type),10,false,false,csv,type);
            }
            System.out.println("50 rendered files verified pixel by pixel");
            Board sample=new Board(1000,"java",true);
            File dir=new File(root,"sample");
            for(int i=0;i<20;i++)replay(sample,dir,10,false,i==0,csv,"unpaced");
            for(int hz:new int[]{5,10,15,20,30})replay(sample,dir,hz,true,false,csv,"adaptive_replay");
            for(int hz:new int[]{5,10,15,20,30})continuous(sample,new File(root,"continuous"),hz,csv);
            camera(root);
            System.out.println("20 unpaced, 5 step and 5 continuous 1000-line references verified");
        }
    }
}
