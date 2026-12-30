package cn.fieldlens.mobile;

import java.io.*;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;
import static cn.fieldlens.mobile.DensityReplay.*;

/**
 * Offline display experiment only. Generates the text from the measured file lengths.
 * In the marked variant a visible 16-bit page number and a 32-bit check value occupy
 * a separate strip above the editor. The receiver has the grid, never the source text.
 */
public final class StreamTrial {
    static final int ROWS=48,H=18,STRIDE=42,SIZE=ROWS*W*H;
    static final int[] BAD_TAB={0xffffffff,0xffffffff,0xffffffff,0xff151515,0xffafafaf};
    static final String[] FAULTS={"punctuation","torn_row","digit","wrong_page","tab","fold","missing_body","stale"};
    static final String[] PIECES=CodeReadback.generate();
    static final long PERIOD=16666667L;
    static PrintWriter profile;
    static boolean timed;
    static String[] program(List<String[]> files){
        ArrayList<String> text=new ArrayList<>();
        for(String[] file:files){
            int n=Integer.parseInt(file[6]),id=Integer.parseInt(file[4]);
            text.add("// FILE "+file[5]+"  rows="+n);
            for(int i=1;i<=n;i++){
                String code=PIECES[1+(id*59+i)%998];
                text.add(code.isEmpty()?"":"  "+(id<10?"0":"")+id+"."+i+"  "+code);
            }
        }
        return text.toArray(new String[0]);
    }
    static long checksum(int id,String[] lines,int at){
        CRC32 sum=new CRC32();
        sum.update(id>>8);sum.update(id);
        for(int i=0;i<ROWS;i++){
            byte[] data=lines[at+i].getBytes(StandardCharsets.US_ASCII);
            sum.update(data,0,data.length);sum.update('\n');
        }
        return sum.getValue();
    }
    // 48 cells, each 8 by 8 pixels. No out-of-band checksum is given to the reader.
    static int[] strip(int id,String[] lines,int top){
        long word=((long)id<<32)|checksum(id,lines,top-1);
        int[] banner=new int[384*8];
        for(int y=0;y<8;y++)for(int x=0;x<384;x++)
            banner[y*384+x]=((word>>>(x/8))&1)==1?0xffdddddd:0xff212121;
        return banner;
    }
    static long readStrip(int[] banner){
        long n=0;
        for(int i=0;i<48;i++){
            int energy=0;
            for(int y=2;y<6;y++)for(int x=2;x<6;x++)energy+=CodeRows.gray(banner[384*y+i*8+x]);
            if(energy>160*16)n|=1L<<i;
            else if(energy>80*16)return -1;
        }
        return n;
    }
    // A three-word mask proposes a glyph. Close calls go to full grayscale matching.
    // Even a confident mask must pass the entire page check, including spaces and file headers.
    static final class Decoder {
        int fallbacks;
        final CodeReadback.Reader slow;
        final long[] masks=new long[94*3];
        final int[] row=new int[W*H];
        final String[] output=new String[ROWS];
        Decoder(Fixture f){
            slow=new CodeReadback.Reader(f);
            check(f.dx==8 && f.h==H,"known 8 x 18 grid required");
            for(int i=0;i<94;i++){
                double[] t=slow.classifier.templates[i];
                double peak=0;
                for(double v:t)peak=Math.max(peak,v);
                for(int k=0;k<t.length;k++)if(t[k]>peak*.42)masks[i*3+k/64]|=1L<<(k%64);
            }
        }
        char match(int[] p,int start){
            long a=0,b=0,c=0;
            for(int y=0;y<H;y++){
                int bits=0;
                for(int x=0;x<8;x++)if((p[start+y*W+x]&255)>112)bits|=1<<x;
                if(y<8)a|=(long)bits<<(y*8);
                else if(y<16)b|=(long)bits<<((y-8)*8);
                else c|=(long)bits<<((y-16)*8);
            }
            if(((a|b|c)&0x3c3c3c3c3c3c3c3cL)==0 && slow.blank(p,start))return ' ';
            int best=150,next=150,index=-1;
            for(int k=0;k<masks.length;k+=3){
                int d=Long.bitCount(a^masks[k])+Long.bitCount(b^masks[k+1])+Long.bitCount(c^masks[k+2]);
                if(d<best){next=best;best=d;index=k/3;}
                else if(d<next)next=d;
            }
            if(next-best<3 || best>5)return slow.classifier.predict(p,start);
            return (char)(index+33);
        }
        boolean valid(int id,int[] header,int[] pixels){
            long word=readStrip(header);
            if((word>>>32)!=id)return false;
            for(int i=0;i<ROWS;i++){
                StringBuilder s=new StringBuilder();
                for(int x=100;x+8<=W-4;x+=8)s.append(match(pixels,i*W*H+x));
                while(s.length()>0 && s.charAt(s.length()-1)==' ')s.setLength(s.length()-1);
                output[i]=s.toString();
            }
            if(checksum(id,output,0)==(word&0xffffffffL))return true;
            fallbacks++;
            for(int i=0;i<ROWS;i++){
                System.arraycopy(pixels,i*W*H,row,0,row.length);
                output[i]=slow.decode(row);
            }
            return checksum(id,output,0)==(word&0xffffffffL);
        }
    }
    static void damage(int[] a,String fault){
        int row=25;
        while(row<45){
            int x=(row*H+9)*W+100;
            boolean ink=false;
            for(int k=0;k<240;k++)if((a[x+k]&255)>110)ink=true;
            if(ink)break;
            row++;
        }
        int y=row*H;
        if(fault.equals("fold")){
            System.arraycopy(a,(y+H)*W,a,y*W,H*W);return;
        }
        if(fault.equals("digit")){
            for(int j=0;j<H;j++)Arrays.fill(a,(y+j)*W+116,(y+j)*W+124,0xff212121);
        }else if(fault.equals("punctuation")){
            // Remove just the decimal point between a file ID and a line number.
            int dot=132;
            for(int j=0;j<H;j++)Arrays.fill(a,(y+j)*W+dot,(y+j)*W+dot+8,0xff212121);
        }else if(fault.equals("torn_row")){
            for(int j=0;j<H;j++)System.arraycopy(a,(y+H+j)*W+100,a,(y+j)*W+100,W-100);
        }else if(fault.equals("missing_body")){
            for(int j=0;j<H;j++)Arrays.fill(a,(y+j)*W+100,(y+j+1)*W,0xff212121);
        }
    }

    static final class Receiver {
        final Decoder decoder;
        final CodeRows rows;
        final CaptureBook book;
        final boolean marked,pairEvery;
        CodeRows.Page last,pending;
        int page=1;
        boolean retry;
        long lastStamp;
        final int base;
        long encoding;
        Receiver(Fixture calibration,int lines,File out,String mode,int base){
            this.base=base;
            marked=mode.equals("checked");pairEvery=mode.equals("dual");
            decoder=marked?new Decoder(calibration):null;
            rows=new CodeRows(W,ROWS,H,G,0,lines);
            book=new CaptureBook(out,W,H);
        }
        boolean reject(){pending=null;retry=true;return false;}
        boolean feed(int[] pixels,int[] tab,int[] header,long stamp,int serial)throws IOException{
            if(stamp<=lastStamp || !CaptureRun.sameTab(TAB,tab))return reject();
            lastStamp=stamp;
            CodeRows.Page current;
            try{current=rows.inspect(pixels,stamp,last==null);}
            catch(CodeRows.Reject bad){return reject();}
            int expected=Math.min(1+(page-1)*STRIDE,rows.expected-ROWS+1);
            if(current.first!=expected || current.count!=ROWS || current.top!=0)return reject();
            if(last!=null && !rows.agrees(last,current,current.first,last.last()))return reject();
            if(marked && !decoder.valid(base+page,header,pixels))return reject();
            boolean pair=pairEvery || page==1 || current.last()==rows.expected || page%12==0 ||
                current.quality<94 || retry || pending!=null;
            if(pair){
                if(pending==null){pending=current;return false;}
                if(!rows.agrees(pending,current,current.first,current.last()))return reject();
            }
            long start=System.nanoTime();
            book.append(current,serial);
            encoding=System.nanoTime()-start;
            last=current;pending=null;retry=false;page++;
            return true;
        }
    }
    static final class Stats {
        int lines,frames,pages,miss,alerts,fixes,slow,damaged,files;
        long prep,run,finish,encodeBytes,check,firstPrep;
    }
    static void trial(File root,List<String[]> files,String mode,int level,boolean inject,PrintWriter out,PrintWriter events)throws Exception{
        Stats stats=new Stats();
        String tag=mode+"-"+level+"-"+(inject?"fault":"clean");
        // Ten files per contiguous strip. Switch markers consume one row per file.
        for(int block=0;block<files.size();block+=10){
            long start=System.nanoTime();
            String[] source=program(files.subList(block,block+10));
            int n=source.length;
            Fixture surface=new Fixture(900,ROWS,"Consolas",true,n,"large",source);
            int np=1+(n-ROWS+STRIDE-1)/STRIDE;
            int[][] banners=new int[np][];
            for(int i=0;i<np;i++)banners[i]=strip(stats.pages+i+1,source,Math.min(1+i*STRIDE,n-ROWS+1));
            Receiver r=new Receiver(surface,n,new File(root,"work-"+block),mode,stats.pages);
            int[][] pool=new int[3][SIZE];
            int[] chosen=new int[np];
            int seed=block*100;
            long ready=System.nanoTime();
            stats.prep+=ready-start;
            if(block==0)stats.firstPrep=ready-start;
            int serial=0;
            for(int i=0;i<np;i++){
                int first=Math.min(1+i*STRIDE,n-ROWS+1);
                int position=++stats.pages;
                String faulty="";
                if(inject && position>=6 && (position-6)%21==0 && stats.damaged<FAULTS.length)
                    faulty=FAULTS[stats.damaged++];
                boolean badAccepted=false;
                int tries=0;
                long before=System.nanoTime();
                do{
                    if(++tries>6)throw new AssertionError("unresolved "+tag+" block="+block+" page="+i+" fault="+faulty);
                    int[] rgb=null;
                    for(int[] a:pool)if((r.last==null || r.last.pixels!=a) && (r.pending==null || r.pending.pixels!=a)){rgb=a;break;}
                    check(rgb!=null,"buffer");
                    long exposed=System.nanoTime();
                    String fault=tries==1?faulty:"";
                    int top=first;
                    if(fault.equals("wrong_page"))top=first==1?first+1:first-1;
                    int[] ref=fault.equals("tab")?BAD_TAB:TAB;
                    surface.expose(rgb,top,level,seed+(++serial));
                    if(!fault.isEmpty())damage(rgb,fault);
                    long stamp=fault.equals("stale")?serial-1:serial;
                    stats.frames++;
                    int slow=r.marked?r.decoder.fallbacks:0;
                    r.encoding=0;
                    long acquired=System.nanoTime();
                    boolean accepted=r.feed(rgb,ref,banners[i],stamp,serial);
                    long done=System.nanoTime();
                    profile.println(tag+","+block+","+position+","+first+","+tries+","+(acquired-exposed)+","+
                        (done-acquired-r.encoding)+","+r.encoding+","+(r.marked?r.decoder.fallbacks-slow:0)+","+accepted);
                    long remaining=timed?exposed+PERIOD-System.nanoTime():0;
                    while(remaining>0){
                        java.util.concurrent.locks.LockSupport.parkNanos(remaining);
                        remaining=exposed+PERIOD-System.nanoTime();
                    }
                    if(accepted){
                        badAccepted=!fault.isEmpty();
                        chosen[i]=serial;
                        break;
                    }
                }while(true);
                if(tries>1)stats.slow++;
                if(r.marked)for(int j=0;j<ROWS;j++)
                    check(source[first+j-1].equals(r.decoder.output[j]),"wrong delivered text");
                if(!faulty.isEmpty()){
                    if(badAccepted)stats.miss++;else stats.fixes++;
                }
                events.printf(Locale.ROOT,"%s,%d,%d,%d,%d,%s,%s,%.3f%n",tag,block/10+1,i+1,first,tries,faulty,badAccepted,
                    (System.nanoTime()-before)/1e6);
            }
            long tail=System.nanoTime();
            r.book.seal();
            long sealed=System.nanoTime();
            stats.run+=sealed-ready;stats.finish+=sealed-tail;stats.encodeBytes+=r.book.bytes;
            check(r.book.sealed==n && r.book.spans.size()==np,"coverage");
            // After the clock stops, reconstruct the *uncorrupted* exposure at the selected
            // timestamp, check all output pixels and validate the provenance of each line.
            int line=0,tileIndex=-1,part=0;
            BufferedImage tile=null;
            int[] buf=new int[W*H];
            for(CaptureBook.Span span:r.book.spans){
                int top=Math.min(1+part*STRIDE,n-ROWS+1);
                check(line+1==span.first && span.frame==chosen[part] && span.sourceTop==(span.first-top)*H,"order");
                surface.expose(pool[0],top,level,seed+span.frame);
                for(;line<span.last;line++){
                    if(tileIndex!=line/CaptureBook.TILE_LINES){
                        CaptureBook.Tile item=r.book.tiles.get(++tileIndex);
                        check(new CaptureBook.Tile(item.file,item.first,item.last).sha256.equals(item.sha256),"tile hash");
                        tile=ImageIO.read(item.file);
                    }
                    tile.getRGB(0,line%CaptureBook.TILE_LINES*H,W,H,buf,0,W);
                    int at=(line+1-top)*W*H;
                    for(int k=0;k<buf.length;k++)if(buf[k]!=pool[0][at+k]){stats.alerts++;break;}
                }
                part++;
            }
            check(line==source.length,"end");
            stats.lines+=n-10;stats.files+=10;stats.check+=System.nanoTime()-sealed;
        }
        if(inject)check(stats.damaged==FAULTS.length,"fault count");
        if(!mode.equals("risk"))check(stats.miss==0 && stats.alerts==0,"unsafe "+tag);
        out.printf(Locale.ROOT,"%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%.3f,%.3f,%.3f,%.3f,%.3f,%d%n",
            tag,stats.files,stats.lines,stats.pages,stats.frames,stats.slow,stats.damaged,stats.fixes,stats.miss,stats.alerts,level,
            stats.prep/1e6,stats.run/1e6,stats.finish/1e6,stats.check/1e6,stats.firstPrep/1e6,stats.encodeBytes);
        out.flush();events.flush();System.out.println("Finished "+tag+" with "+stats.miss+" accepted bad frames");
    }
    static void guardChecks(File root,List<String[]> files)throws Exception{
        String[] lines=program(files.subList(0,10));
        Fixture surface=new Fixture(900,ROWS,"Consolas",true,lines.length,"large",lines);
        int[] snapshot=new int[SIZE];
        surface.expose(snapshot,1,0,1);
        int[] good=strip(1,lines,1),bad=good.clone();
        int invert=(bad[0]&255)>128?0xff212121:0xffdddddd;
        for(int j=0;j<8;j++)Arrays.fill(bad,j*384,j*384+8,invert);
        Decoder reader=new Decoder(surface);
        check(reader.valid(1,good,snapshot) && !reader.valid(1,bad,snapshot) &&
                !reader.valid(1,strip(2,lines,1),snapshot),"damaged marker or wrong group");
        int[] changed=snapshot.clone();damage(changed,"punctuation");
        Receiver receiver=new Receiver(surface,lines.length,new File(root,"guards"),"checked",0);
        check(!receiver.feed(changed,TAB,good,1,1) && !receiver.feed(changed.clone(),TAB,good,2,2) &&
            receiver.book.covered==0,"repeated corrupt pair");
        check(!receiver.feed(snapshot,TAB,good,3,3) && receiver.feed(snapshot.clone(),TAB,good,4,4),
            "repeat clean after failed verification");
        receiver.book.seal();
        BufferedImage preview=new BufferedImage(1920,1080,BufferedImage.TYPE_INT_RGB);
        preview.setRGB(128,90,W,ROWS*H,snapshot,0,W);
        preview.setRGB(128,44,384,8,good,0,384);
        ImageIO.write(preview,"PNG",new File(root,"sample.png"));
        System.out.println("MARKER PASS wrong ordinal, damaged CRC, repeated corrupted pair, recovery");
    }
    public static void main(String[] args)throws Exception{
        ImageIO.setUseCache(false);
        File root=new File(args[0]);check(root.isDirectory() || root.mkdirs(),"output directory");
        List<String[]> files=new ArrayList<>();
        for(String s:Files.readAllLines(new File(args[1]).toPath(),StandardCharsets.UTF_8))
            if(s.startsWith("DENSITY bigDual60,"))files.add(s.substring(8).split(","));
        check(files.size()==50,"expected 50 synthetic file lengths");
        guardChecks(root,files);
        timed=args.length>2 && args[2].equals("pace");
        try(PrintWriter timing=new PrintWriter(new File(root,"timing.csv"),"UTF-8");
            PrintWriter out=new PrintWriter(new File(root,"stream.csv"),"UTF-8");
            PrintWriter events=new PrintWriter(new File(root,"exposures.csv"),"UTF-8")){
            profile=timing;
            timing.println("mode,block,page,first,attempt,render_ns,gate_ns,encode_ns,full_ocr,accepted");
            out.println("mode,files,lines,pages,exposures,multi,damaged,recovered,missed,bad_lines,noise,prep_ms,capture_ms,seal_ms,verify_ms,first_prep_ms,bytes");
            events.println("mode,group,page,first,exposures,fault,bad_commit,ms");
            if(args.length>2 && args[2].equals("repeat")){
                trial(root,files,"checked",0,true,out,events);
                trial(root,files,"checked",1,true,out,events);
                return;
            }
            trial(root,files,"dual",0,true,out,events);
            trial(root,files,"risk",0,true,out,events);
            trial(root,files,"checked",0,false,out,events);
            trial(root,files,"checked",0,true,out,events);
            trial(root,files,"checked",1,true,out,events);
        }
    }
}
