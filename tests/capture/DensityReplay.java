package cn.fieldlens.mobile;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.*;
import java.util.*;
import javax.imageio.ImageIO;

/** Density sweep in a fixed 1080p frame. The optional character probe knows the cell
 * boundaries and the font, but is never given the expected character for a prediction. */
public final class DensityReplay {
    static final int W=1664,G=84;
    static final String LITERAL="id_0O1Il8B!=09.07&&qty=='x';",EDGE="_,.:;'\"!=",HAN="核对金额编号";
    static final String ALPHABET="0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ_.,:;'\"!=&|?+-*/()[]{}<>";
    static final int[] TAB=CaptureReplay.TAB;
    static void check(boolean ok,String why){CaptureReplay.check(ok,why);}

    static final class Fixture {
        final int rows,h,size,dx,cw,ink,bg,n,baseline,padding,seedBase;
        final String layout;
        final String face;
        final boolean dark;
        final Font font,han;
        final int[] gray;
        final String[] body;
        final Probe latin,chinese;
        int errors,checked,weak;
        String mismatch="";
        Fixture(int usable,int rows,String face,boolean dark,int count,String layout){
            this(usable,rows,face,dark,count,layout,null);
        }
        Fixture(int usable,int rows,String face,boolean dark,int count,String layout,String[] program){
            this.rows=rows;this.face=face;this.dark=dark;
            this.layout=layout;
            seedBase=program!=null?46881:count==1000?15301:715;
            n=count;h=usable/rows;
            size=Math.round(h*(layout.equals("std")?12:layout.equals("large")?14:15)/18f);
            baseline=Math.round(h*.71f);
            bg=dark?33:246;ink=dark?224:35;
            font=new Font(face,Font.PLAIN,size);
            han=new Font("Microsoft YaHei",Font.PLAIN,Math.round(size*.9f));
            check(font.getFamily(Locale.ENGLISH).equals(face) && han.canDisplayUpTo(HAN)<0,"fonts "+face);
            BufferedImage source=new BufferedImage(W,n*h,BufferedImage.TYPE_INT_RGB);
            Graphics2D g=graphics(source);
            Rectangle bounds=font.createGlyphVector(g.getFontRenderContext(),ALPHABET)
                .getPixelBounds(g.getFontRenderContext(),0,baseline);
            bounds.add(han.createGlyphVector(g.getFontRenderContext(),HAN)
                .getPixelBounds(g.getFontRenderContext(),0,baseline));
            padding=Math.min(bounds.y,h-bounds.y-bounds.height);
            g.setFont(font);dx=g.getFontMetrics().charWidth('1');
            cw=han.getSize()+2;
            body=new String[n];
            for(int i=0;i<n;i++){
                String label=""+(1+i);
                int y=h*i+baseline;
                g.setColor(new Color(dark?0xa2aab7:0x606978));
                chars(g,font,label,G-9-label.length()*dx,y,dx);
                g.setColor(color(ink));
                if(program!=null){
                    check(program[i].length()*dx<=W-104,"line too long");
                    chars(g,font,program[i],100,y,dx);
                    continue;
                }
                body[i]=i%2==0?"if(item_"+(i+1)+"!=0&&qty==8){sum+=0.07;}":LITERAL+(i+1);
                chars(g,font,body[i],100,y,dx);
                chars(g,han,HAN,840,y,cw);
                chars(g,font,EDGE,W-8-EDGE.length()*dx,y,dx);
            }
            g.dispose();
            gray=((DataBufferInt)source.getRaster().getDataBuffer()).getData();
            for(int i=0;i<gray.length;i++)gray[i]=CodeRows.gray(gray[i]);
            latin=new Probe(font,ALPHABET,dx);chinese=new Probe(han,HAN,cw);
        }
        Color color(int light){return new Color(light,light,light);}
        Graphics2D graphics(BufferedImage b){
            Graphics2D g=b.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(color(bg));g.fillRect(0,0,b.getWidth(),b.getHeight());g.setColor(color(ink));return g;
        }
        void chars(Graphics2D g,Font f,String s,int x,int y,int pitch){
            g.setFont(f);
            for(int j=0;j<s.length();j++)g.drawString(s.substring(j,j+1),x+j*pitch,y);
        }
        final class Probe {
            final String symbols;
            final int pitch;
            final double[][] templates;
            final double[] sample;
            Probe(Font f,String symbols,int pitch){
                this.symbols=symbols;this.pitch=pitch;
                templates=new double[symbols.length()][pitch*h];sample=new double[pitch*h];
                for(int i=0;i<symbols.length();i++){
                    BufferedImage tile=new BufferedImage(pitch,h,BufferedImage.TYPE_INT_RGB);
                    Graphics2D g=graphics(tile);g.setFont(f);g.drawString(symbols.substring(i,i+1),0,baseline);g.dispose();
                    extract(templates[i],tile.getRGB(0,0,pitch,h,null,0,pitch),0,pitch);
                }
            }
            void extract(double[] dst,int[] src,int pos,int stride){
                double sum=0;
                for(int y=0,k=0;y<h;y++)for(int x=0;x<pitch;x++){
                    double delta=(CodeRows.gray(src[pos+y*stride+x])-bg)*(dark?1:-1);
                    double v=Math.max(0,delta-12);
                    dst[k++]=v;sum+=v*v;
                }
                double scale=1/Math.sqrt(Math.max(1,sum));
                for(int i=0;i<dst.length;i++)dst[i]*=scale;
            }
            char predict(int[] rgb,int start){
                extract(sample,rgb,start,W);
                double best=-1,runner=-1;
                int chosen=-1;
                for(int j=0;j<templates.length;j++){
                    double[] tpl=templates[j];
                    double dot=0;
                    for(int k=0;k<sample.length;k++)dot+=tpl[k]*sample[k];
                    if(dot>best){runner=best;best=dot;chosen=j;}
                    else if(dot>runner)runner=dot;
                }
                checked++;
                if(best<.75 || best-runner<.01)weak++;
                return symbols.charAt(chosen);
            }
            void inspect(int[] rgb,int start,String s){
                for(int c=0;c<s.length();c++){
                    char got=predict(rgb,start+c*pitch);
                    if(got!=s.charAt(c)){
                        if(errors==0)mismatch=s.charAt(c)+"->"+got;
                        errors++;
                    }
                }
            }
        }
        void read(int[] pixels,int row){
            latin.inspect(pixels,100,body[row-1]);
            chinese.inspect(pixels,840,HAN);
            latin.inspect(pixels,W-8-EDGE.length()*dx,EDGE);
        }
        // The same spatial kernel and noise in sensor pixels at every density.
        void expose(int[] dst,int top,int level,int serial){
            int seed=serial+seedBase;
            int noise=level==1?5:10;
            int shift=serial%2;
            for(int y=0,k=0;y<h*rows;y++){
                int band=(int)Math.round(5*Math.sin((y+serial*11)*.095));
                int py=(top-1)*h+y;
                int above=py>0?W:0,below=py+1<n*h?W:0;
                for(int x=0;x<W;x++,k++){
                    int p=py*W+x,v=gray[p];
                    if(level!=0){
                        int l=p-(x>0?1:0),r=p+(x<W-1?1:0);
                        int sum=4*v+(1+shift)*gray[l]+(1-shift)*gray[r]+gray[p-above]+gray[p+below];
                        if(level==1)v=sum/8;
                        else {
                            int ll=x>1?p-2:l,rr=x<W-2?p+2:r;
                            v=(sum+gray[l]+gray[r]+gray[p-above]+gray[p+below]+
                                    gray[l-above]+gray[l+below]+gray[r-above]+gray[r+below]+
                                    gray[ll]+gray[rr]+gray[py>1?p-2*W:p]+gray[py+2<n*h?p+2*W:p])/20;
                        }
                        seed=seed*1664525+1013904223;
                        v=Math.min(255,Math.max(0,v+band+((seed>>>16)%(2*noise+1))-noise));
                    }
                    dst[k]=0xff000000|v*0x10101;
                }
            }
        }
    }
    static void run(Fixture f,int usable,int level,File root,PrintWriter out)throws Exception{
        int rows=f.rows,h=f.h;
        f.errors=f.checked=f.weak=0;f.mismatch="";
        int overlap=(rows+7)/8,top=1;
        CaptureRun job=new CaptureRun(new CodeRows(W,rows,h,G,0,f.n),new CaptureBook(new File(root,"scratch"),W,h),overlap,2,20);
        check(job.reference(TAB),"tab");
        ArrayList<Integer> origins=new ArrayList<>();
        int stale=0;
        for(int seq=1;!job.terminal;seq++){
            int[] frame=job.buffer();
            f.expose(frame,top,level,seq);
            if(f.n==109 && seq==1 && f.dark && f.face.equals("Consolas") && usable==900){
                BufferedImage sample=new BufferedImage(W,h*4,BufferedImage.TYPE_INT_RGB);
                sample.setRGB(0,0,W,h*4,frame,0,W);
                ImageIO.write(sample,"png",new File(root,"strip-"+rows+"-"+f.layout+"-"+level+".png"));
            }
            int ticks=job.sample(frame,TAB,seq);
            origins.add(top);
            if(ticks!=0){
                top=Math.max(1,Math.min(f.n-rows+1,top-ticks*3));stale=0;
            }else if(++stale>=8 && !job.terminal)job.stop("partial",job.lastReject);
        }
        int count=0,previous=-1;
        BufferedImage tile=null;
        int[] observed=new int[W*h],expected=new int[W*h*rows];
        for(CaptureBook.Span span:job.book.spans){
            int seq=(int)span.time,origin=origins.get(seq-1);
            check(seq==span.frame && span.first==count+1 && span.sourceTop==(span.first-origin)*h,"source index");
            f.expose(expected,origin,level,seq);
            for(int row=span.first;row<=span.last;row++){
                int part=(row-1)/CaptureBook.TILE_LINES;
                if(part!=previous){
                    tile=ImageIO.read(job.book.tiles.get(part).file);previous=part;
                }
                tile.getRGB(0,(row-1)%CaptureBook.TILE_LINES*h,W,h,observed,0,W);
                int from=(row-origin)*W*h;
                for(int x=0;x<observed.length;x++)if(expected[from+x]!=observed[x])throw new AssertionError("pixel "+x+" row "+row);
                f.read(observed,row);count++;
            }
        }
        check(count==job.book.sealed,"coverage");
        if(f.n==109 && count>=12 && f.dark && f.face.equals("Consolas") && usable==900){
            // Independent OCR reads an actual delivered crop, not the source renderer.
            BufferedImage firstTile=ImageIO.read(job.book.tiles.get(0).file);
            String stem="ocr-"+rows+"-"+f.layout+"-"+level;
            ImageIO.write(firstTile.getSubimage(92,0,610,12*h),"png",new File(root,stem+".png"));
            try(PrintWriter text=new PrintWriter(new File(root,stem+".txt"),"UTF-8")){
                for(int i=0;i<12;i++)text.println(f.body[i]);
            }
        }
        boolean ok=count==f.n && job.phase.equals("complete") && f.errors==0 && f.checked>0 &&
                f.padding>=1 && f.weak==0 && job.repairs*20<=job.book.spans.size();
        out.print(f.layout+","+f.padding+",");
        out.printf(Locale.ROOT,"%d,%d,%d,%d,%d,%d,%s,%s,%d,%d,%d,%d,%d,%s,%s,%d,%d,%d,\"%s\",%s%n",
            usable,rows,h,f.size,f.dx,(W-104)/f.dx,f.face,f.dark?"dark":"light",level,f.n,count,job.book.spans.size(),
            job.repairs,job.phase,job.reason,f.checked,f.errors,f.weak,f.mismatch.replace("\"","\"\""),ok?"pass":"review");
        out.flush();
    }
    public static void main(String[] args)throws Exception{
        ImageIO.setUseCache(false);
        File root=new File(args[0]);check(root.isDirectory() || root.mkdirs(),"directory");
        boolean holdout=args.length>1 && "holdout".equals(args[1]);
        try(PrintWriter out=new PrintWriter(new File(root,holdout?"holdout.csv":"quality.csv"),"UTF-8")){
            out.println("layout,padding,usable,rows,pitch,font_px,advance,columns,font,theme,level,lines,covered,pages,repairs,phase,reason,probes,errors,uncertain,example,result");
            for(int usable:holdout?new int[]{900}:new int[]{900,720,1000})
                for(int rows:holdout?new int[]{48}:new int[]{30,36,40,48})
                    for(String font:new String[]{"Consolas","Courier New"})
                        for(boolean dark:new boolean[]{true,false})
                            for(String layout:holdout?new String[]{"large"}:rows==48?new String[]{"std","large","tight"}:new String[]{"std"}){
                                Fixture f=new Fixture(usable,rows,font,dark,holdout?1000:109,layout);
                                if(holdout)run(f,usable,1,root,out);
                                else for(int level=0;level<3;level++)run(f,usable,level,root,out);
                            }
        }
        System.out.println("Compared all committed pixels and probed fixed cells in "+root);
    }
}
