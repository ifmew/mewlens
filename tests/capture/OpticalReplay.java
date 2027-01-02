package cn.fieldlens.mobile;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.PrintWriter;
import java.util.Arrays;
import javax.imageio.ImageIO;

/** Desktop verification. The expected first and last numbers are used by
 * the assertions, never during recognition. No Android, network or HID access. */
public final class OpticalReplay {
    static final int[] QUAD={242,107,1740,114,1702,928,291,972};
    static final int[] LABEL={330,91,1010,107};
    static final int N=55;
    static double length(int i,int j){
        return Math.hypot(QUAD[i]-QUAD[j],QUAD[i+1]-QUAD[j+1]);
    }
    static final int W=(int)Math.round((length(0,2)+length(6,4))*.5);
    static final int H=(int)Math.round((length(0,6)+length(2,4))/(2.*N));
    static final class Photo {
        final int[] pixels,tag;
        final int number;
        Photo(File folder,int number) throws Exception {
            this(folder,number,QUAD,W,H);
        }
        Photo(File folder,int number,int[] quad,int width,int line) throws Exception {
            this.number=number;
            File[] images=folder.listFiles((f,name)->name.startsWith(number+"-") && name.endsWith(".jpg"));
            if(images==null || images.length!=1)throw new IllegalArgumentException("Missing frame "+number);
            BufferedImage raw=ImageIO.read(images[0]);
            if(raw.getWidth()!=1920 || raw.getHeight()!=1080)throw new IllegalArgumentException("1080p required");
            tag=raw.getRGB(LABEL[0],LABEL[1],LABEL[2]-LABEL[0],LABEL[3]-LABEL[1],null,0,LABEL[2]-LABEL[0]);
            pixels=warp(raw.getRGB(0,0,1920,1080,null,0,1920),quad,width,line*N);
        }
    }
    // Inverse four-corner map with the half-pixel convention used at raster edges.
    static int[] warp(int[] p,int[] q,int width,int height){
        double x1=q[2]-q[4],x2=q[6]-q[4],x3=q[0]-q[2]+q[4]-q[6];
        double y1=q[3]-q[5],y2=q[7]-q[5],y3=q[1]-q[3]+q[5]-q[7];
        double g=(x3*y2-x2*y3)/(x1*y2-x2*y1), h=(x1*y3-x3*y1)/(x1*y2-x2*y1);
        int[] out=new int[width*height];
        for(int row=0;row<height;row++) for(int col=0;col<width;col++){
            double u=(col+.5)/width,v=(row+.5)/height,d=1+g*u+h*v;
            double x=(q[0]*(1-u-v)+q[2]*(1+g)*u+q[6]*(1+h)*v)/d-.5;
            double y=(q[1]*(1-u-v)+q[3]*(1+g)*u+q[7]*(1+h)*v)/d-.5;
            int pos=(int)y*1920+(int)x, rgb=0xff000000;
            double dx=x-(int)x,dy=y-(int)y;
            for(int shift=0;shift<24;shift+=8){
                double t=(p[pos]>>shift&255)*(1-dx)+(p[pos+1]>>shift&255)*dx;
                double b=(p[pos+1920]>>shift&255)*(1-dx)+(p[pos+1921]>>shift&255)*dx;
                rgb|=((int)Math.round(t*(1-dy)+b*dy))<<shift;
            }
            out[row*width+col]=rgb;
        }
        return out;
    }
    static CodeRows reader(int total){
        return new OpticalRows(W,N,H,42,7,total,LABEL[2]-LABEL[0]);
    }
    static void check(boolean ok,String msg){if(!ok)throw new AssertionError(msg);}
    static void pages(File folder,int end,int[][] cases) throws Exception {
        CodeRows rows=reader(end);
        Photo start=null;
        for(int[] c:cases){
            Photo photo=new Photo(folder,c[0]);
            if(start==null)start=photo;
            check(rows.matchesLabel(start.tag,photo.tag),"same path "+c[0]);
            CodeRows.Page page=rows.inspect(photo.pixels,photo.number,c[1]==1);
            check(page.first==c[1] && page.last()==Math.min(c[1]+N-1,end),"wrong range "+c[0]);
        }
        System.out.println("Verified "+cases.length+" recorded pages with endpoint "+end);
    }
    static void faults(File folder,File root) throws Exception {
        Photo a=new Photo(folder,199),b=new Photo(folder,200),other=new Photo(folder,215);
        CodeRows rows=reader(112);
        check(!rows.matchesLabel(a.tag,other.tag),"switched project");
        check(!rows.matchesLabel(a.tag,new int[a.tag.length]),"covered path");
        int[] changed=a.tag.clone();
        for(int y=2;y<14;y++)Arrays.fill(changed,y*680+301,y*680+322,0xff1c1c1c);
        check(!rows.matchesLabel(a.tag,changed),"partially covered path");
        CaptureRun run=new CaptureRun(rows,new CaptureBook(new File(root,"fault"),W,H),6,2,10);
        check(run.reference(a.tag),"reference");
        check(run.sample(a.pixels.clone(),a.tag,10)==0 && run.book.covered==0,"one frame");
        check(run.sample(b.pixels.clone(),b.tag,10)==0 && run.book.covered==0,"stale");
        check(run.sample(b.pixels.clone(),other.tag,11)==0 && "tab_changed".equals(run.reason)
              && run.scrolls==0 && run.book.covered==0,"switch must stop");
        CodeRows.Page page=rows.inspect(a.pixels.clone(),1,true);
        for(int[] change:new int[][]{{13,14},{25,26},{28,38},{32,31},{49,22}}){
            int[] bad=a.pixels.clone();
            int start=(change[0]-1)*H,src=(change[1]-1)*H;
            for(int y=0;y<H;y++)System.arraycopy(a.pixels,(src+y)*W,bad,(start+y)*W,42);
            try{
                rows.inspect(bad,2,false);
                throw new AssertionError("accepted wrong number "+Arrays.toString(change));
            }catch(CodeRows.Reject expected){ /* fail closed */ }
        }
        CodeRows.Page changedBody=rows.inspect(b.pixels.clone(),2,true);
        for(int y=4*H;y<5*H;y++)Arrays.fill(changedBody.pixels,y*W+46,y*W+600,0xff191919);
        check(!rows.agrees(page,changedBody,1,55),"erased body");
        check(!rows.agrees(page,page,27,27),"blank-only overlap");
        System.out.println("Wrong paths, stale frames, row substitutions, erased and blank overlap rejected");
        for(Photo source:new Photo[]{a,other}){
            CodeRows probe=reader(140);
            probe.inspect(source.pixels.clone(),1,true);
            for(int row=2;row<54;row++)for(int delta:new int[]{-1,1}){
                int[] bad=source.pixels.clone();
                int top=(int)Math.round(row*(H-.07));
                for(int y=top;y<top+H;y++)System.arraycopy(source.pixels,(y+delta*H)*W,bad,y*W,42);
                try{
                    probe.inspect(bad,2,false);
                    throw new AssertionError("Accepted duplicate at "+row+" offset "+delta);
                }catch(CodeRows.Reject expected){ /* reject any invalid page */ }
            }
        }
        System.out.println("208 adjacent-number substitutions rejected");
    }
    static void run(File input,File output,int end,int[] photos,int[] coverage,int[] steps) throws Exception {
        CodeRows rows=reader(end);
        CaptureRun job=new CaptureRun(rows,new CaptureBook(output,W,H),6,2,10);
        int cursor=0;
        for(int i=0;i<photos.length;i++){
            Photo photo=new Photo(input,photos[i]);
            if(i==0)check(job.reference(photo.tag),"no reference");
            int step=job.sample(photo.pixels,photo.tag,photo.number);
            if(i%2==0)check(step==0 && cursor==job.book.covered,"unconfirmed "+photos[i]);
            else {
                cursor=coverage[i/2];
                check(job.book.covered==cursor && step==steps[i/2],
                      photos[i]+" coverage="+job.book.covered+" step="+step+" "+job.reason+" "+job.lastReject);
            }
        }
        check("complete".equals(job.phase) && job.book.sealed==end && job.book.tiles.size()==1,"incomplete");
        CaptureBook.Tile tile=job.book.tiles.get(0);
        BufferedImage image=ImageIO.read(tile.file);
        check(image.getWidth()==W && image.getHeight()==end*H,"PNG size");
        try(PrintWriter index=new PrintWriter(new File(output,"index.csv"),"UTF-8")){
            index.println("line,photo,normalized_editor_y,tile_y");
            int next=1;
            for(CaptureBook.Span span:job.book.spans){
                check(span.first==next,"nonconsecutive output");
                for(;next<=span.last;next++)
                    index.println(next+","+span.time+","+(span.sourceTop+(next-span.first)*H)+","+(next-1)*H);
            }
            check(!index.checkError() && next==end+1,"bad index");
        }
        System.out.println(end+" lines, "+job.frames+" exposures, "+job.scrolls+" wheel requests, SHA256 "+tile.sha256);
    }
    // Additional local recordings after the mount moved. Include two pairs
    // where a bright spot stayed fixed while the text scrolled past it.
    static void remounted(File folder,int[] quad,int width,int[][] cases) throws Exception {
        for(int[] c:cases){
            OpticalRows reader=new OpticalRows(width,N,15,42,7,c[4],680);
            Photo a=new Photo(folder,c[0],quad,width,15),b=new Photo(folder,c[1],quad,width,15);
            CodeRows.Page first=reader.inspect(a.pixels,1,true),next=reader.inspect(b.pixels,2,false);
            check(first.first==1 && first.last()==55 && next.first==c[2] && next.last()==c[3],
                "remounted "+c[0]+" -> "+c[1]);
            if(next.first<=first.last()){
                check(reader.agrees(first,next,next.first,first.last()),"fixed spot "+c[1]+" row "+reader.bodyRow);
                int x=width-90,mid=(next.top+(Math.max(27,next.first+2)-next.first)*15+7)*width+x;
                next.pixels[mid]=next.pixels[mid+width]=0xffacacac;
                check(!reader.agrees(first,next,next.first,first.last()),"new punctuation "+c[1]);
            }
        }
        System.out.println("Verified "+cases.length+" remounted photo pairs with endpoints and overlap checks");
    }
    // Body contrast must survive lateral glare on either a light or a dark
    // theme. A blank line is not useful evidence, and punctuation still is.
    static void unevenBackground() {
        int w=640,h=18;
        for(int theme:new int[]{0,255}){
            OpticalRows rows=new OpticalRows(w,20,h,40,8,140,200);
            int[] a=new int[2*w*h],b=new int[2*w*h];
            for(int y=0;y<2*h;y++)for(int x=0;x<w;x++){
                int bg=20+Math.max(0,75-x/4);
                a[y*w+x]=0xff000000|((bg^theme)*0x10101);
                b[y*w+x]=0xff000000|((29^theme)*0x10101);
                if(y>=h+4 && y<h+14 && x>140 && x<514 && x%9<4)
                    a[y*w+x]=b[y*w+x]=0xff000000|((225^theme)*0x10101);
            }
            CodeRows.Page first=new CodeRows.Page(a,1,5,2,0,96,18);
            CodeRows.Page second=new CodeRows.Page(b,2,5,2,0,96,18);
            check(!rows.agrees(first,second,5,5),"blank gradient cannot prove identity");
            check(rows.agrees(first,second,5,6),"glare over an unchanged blank and text");
            for(int y=h+10;y<h+13;y++)b[y*w+558]=0xff000000|((206^theme)*0x10101);
            check(!rows.agrees(first,second,5,6),"punctuation in glare");
            check(!rows.agrees(second,first,5,6),"removed punctuation in glare");
        }
    }
    // Runs in every offline build. It has no dependency on private recordings.
    static void indentGuides() {
        int w=640,h=15;
        for(int theme:new int[]{0,255}){
            OpticalRows rows=new OpticalRows(w,20,h,40,7,140,200);
            int[] a=new int[3*w*h],b=new int[2*w*h];
            int bg=0xff000000|((63^theme)*0x10101);
            int ink=0xff000000|((231^theme)*0x10101);
            Arrays.fill(a,bg);
            Arrays.fill(b,bg);
            for(int y=0;y<h;y++){
                for(int x:new int[]{56,80,105}){
                    a[(h+y)*w+x]=0xff000000|((145^theme)*0x10101);
                    b[y*w+x-1]=0xff000000|((119^theme)*0x10101);
                }
                if(y>=3 && y<h-3)for(int x=132;x<174;x+=3)
                    a[(2*h+y)*w+x]=b[(h+y)*w+x]=ink;
            }
            CodeRows.Page first=new CodeRows.Page(a,1,4,3,0,96,18);
            CodeRows.Page next=new CodeRows.Page(b,2,5,2,0,96,18);
            check(!rows.agrees(first,next,5,5),"guides cannot prove identity");
            check(rows.agrees(first,next,5,6),"unchanged guides at different exposures");
            check(rows.agrees(next,first,5,6),"reversed guide exposure");
            for(int x:new int[]{104,105,285}){
                int pos=10*w+x,old=b[pos];
                b[pos]=ink;
                check(!rows.agrees(first,next,5,6),"new punctuation beside guide");
                check(!rows.agrees(next,first,5,6),"removed punctuation beside guide");
                b[pos]=old;
            }
            int[] copy=b.clone();
            for(int y=0;y<h;y++)b[y*w+104]=bg;
            check(!rows.agrees(first,next,5,6),"unmatched guide");
            System.arraycopy(copy,0,b,0,b.length);
            b[104]=bg;
            check(!rows.agrees(first,next,5,6),"stroke does not span whole line");
        }
    }
    static void smoke() throws Exception {
        unevenBackground();
        indentGuides();
        int w=640,n=30,h=30;
        BufferedImage image=new BufferedImage(w,h*n,BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g=image.createGraphics();
        g.setFont(new java.awt.Font("Monospaced",java.awt.Font.PLAIN,20));
        int pitch=g.getFontMetrics().charWidth('1');
        g.setColor(java.awt.Color.WHITE);
        for(int i=0;i<n;i++){
            String s=Integer.toString(i+1);
            g.drawString(s,68-pitch*s.length()+i/12,h*i+22);
            g.drawString("sample "+s,98,h*i+22);
        }
        g.dispose();
        int[] data=image.getRGB(0,0,w,n*h,null,0,w);
        CodeRows rows=new OpticalRows(w,n,h,80,pitch,100,w);
        CodeRows.Page a=rows.inspect(data.clone(),1,true), b=rows.inspect(data.clone(),2,true);
        check(a.first==1 && a.last()==n && rows.agrees(a,b,1,n),"calibrated first page");
        check(rows.matchesLabel(data,data.clone()) && !rows.matchesLabel(data,new int[data.length]),"identity");
        int[] tag=new int[16*w];
        for(int i=0;i<tag.length;i++)tag[i]=(i%11<4)?0xff191919:0xffececec;
        int[] changed=tag.clone();
        for(int y=0;y<16;y++)Arrays.fill(changed,y*w+208,y*w+235,0xff191919);
        CaptureRun run=new CaptureRun(rows,new CaptureBook(new File("unused"),w,h),6,2,10);
        check(run.reference(tag) && run.sample(data,changed,1)==0 && run.labelFocusNeeded()
            && "tab_changed".equals(run.reason) && run.book.covered==0,"local mismatch stops before refocusing");
        run.resume(1);
        check(run.sample(data,changed,2)==0 && !run.labelFocusNeeded(),"no focus loop when resuming");
        run=new CaptureRun(rows,new CaptureBook(new File("unused"),w,h),6,2,10);
        check(run.reference(tag) && run.sample(data,new int[tag.length],1)==0 &&
            "tab_changed".equals(run.reason) && !run.labelFocusNeeded(),"covered label must stop without refocusing");
        Arrays.fill(data,12*h*w,13*h*w,0xff000000);
        try{rows.inspect(data,3,false);throw new AssertionError("missing row");}
        catch(CodeRows.Reject expected){ /* no virtual row insertion */ }
        System.out.println("Optical calibration, frame agreement, identity and missing row checks passed");
    }
    public static void main(String[] args) throws Exception {
        ImageIO.setUseCache(false);
        if(args.length==0){smoke();return;}
        File dir=new File(args[0]);
        File out=new File(dir.getParentFile(),dir.getName()+"-optical");
        System.out.println(W+"x"+H*N+" stride="+H);
        pages(dir,112,new int[][]{{134,1},{136,33},{138,58},{53,1},{55,1},{65,1},{71,1},{69,36},{70,68},{158,1},{161,1},{164,1}});
        pages(dir,140,new int[][]{{92,1},{91,45},{90,86},{88,1},{94,1},{97,1},{130,42},{132,86}});
        faults(dir,out);
        // A was photographed before the EOF cap was introduced. Its larger
        // final movement tests that we still validate a clamped/oversized step.
        run(dir,new File(out,"a"),112,new int[]{199,200,202,203,206,207,209,210},
            new int[]{55,58,96,112},new int[]{-1,-12,-5,0});
        run(dir,new File(out,"b"),140,new int[]{215,216,218,219,221,222,224,225,227,228},
            new int[]{55,58,96,137,140},new int[]{-1,-12,-13,-1,0});
        if(args.length>1)remounted(new File(args[1]),new int[]{127,109,1618,124,1601,911,185,1000},1455,
            new int[][]{{30,33,5,58,112},{30,39,42,96,112}});
        if(args.length>2)remounted(new File(args[2]),new int[]{265,113,1727,130,1699,922,308,977},1427,
            new int[][]{{33,37,87,140,140},{17,21,61,112,112},{39,42,5,58,140},
                      {39,37,87,140,140},{39,48,87,140,140},{44,48,87,140,140},{44,37,87,140,140}});
    }
}
