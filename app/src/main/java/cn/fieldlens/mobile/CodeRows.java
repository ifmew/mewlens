package cn.fieldlens.mobile;

import java.util.Arrays;

/** Fixed-pitch IDEA gutter. Learn the actual font from a confirmed 1..10 first page.
 * Coordinates below refer to the rectified editor, including its numbers, without toolbars. */
class CodeRows {
    static final class Page {
        final int[] pixels;
        final long stamp;
        final int first, count, top, quality,noiseFloor;
        Page(int[] p,long when,int line,int n,int y,int q,int noise){
            pixels=p;stamp=when;first=line;count=n;top=y;quality=q;noiseFloor=noise;
        }
        int last(){return first+count-1;}
    }
    static final class Reject extends Exception {
        private static final long serialVersionUID=1;
        Reject(String reason){super(reason);}
    }
    final int width, height, rows, gutter, line, expected;
    private final int requestedPitch;
    private final int[] ink, projection;
    private int pitch,right,noiseFloor;
    private int[][] digits;
    private final long[] digitPower=new long[10];
    private int[] profile;
    private double referenceSharpness;

    CodeRows(int width,int rows,int line,int gutter,int digitWidth,int expected){
        if(width<160 || width>1920 || rows<10 || rows>60 || line<12 || line>64 ||
                rows*line>1120 || gutter<12 || gutter>Math.min(240,width/3) ||
                digitWidth<0 || digitWidth>48 || expected<0 || expected>99999)
            throw new IllegalArgumentException("请检查编辑区、完整行数、行号栏宽度和末行");
        this.width=width;this.rows=rows;this.line=line;this.gutter=gutter;
        this.expected=expected;height=line*rows;requestedPitch=digitWidth;
        ink=new int[height*gutter];projection=new int[line];
    }
    static int gray(int color){
        return (77*(color>>16&255)+150*(color>>8&255)+29*(color&255))>>8;
    }
    // Keep JPEG templates out of the live calibration. Geometry alone can be shared.
    CodeRows untrained(){return new CodeRows(width,rows,line,gutter,requestedPitch,expected);}
    boolean matchesLabel(int[] a,int[] b){return CaptureRun.sameTab(a,b);}
    // Background is sampled on both empty margins, independently on each scanline.
    // Do not average glyphs into the delivered image. Only the matching plane is normalized.
    private double measure(int[] pixels) throws Reject {
        Arrays.fill(projection,0);
        // Blank gutter margins provide a per-exposure estimate of sensor noise. Above
        // the cap reject uncertain edges rather than erasing low-contrast punctuation.
        int noise=0;
        for(int p=0;p<pixels.length;p+=width){
            noise+=Math.abs(gray(pixels[p])-gray(pixels[p+1]));
            noise+=Math.abs(gray(pixels[p+gutter-1])-gray(pixels[p+gutter-2]));
        }
        noiseFloor=Math.max(18,Math.min(38,noise*7/(4*height)));
        long strength=0,edge=0;
        for(int y=0;y<height;y++){
            int p=y*width;
            int background=(gray(pixels[p])+gray(pixels[p+1])+gray(pixels[p+gutter-2])+gray(pixels[p+gutter-1]))/4;
            int prev=0;
            for(int x=0;x<gutter;x++){
                int value=Math.max(0,Math.abs(gray(pixels[p+x])-background)-noiseFloor/2);
                ink[y*gutter+x]=value;
                projection[y%line]+=value;
                strength+=value;
                edge+=Math.abs(value-prev);
                prev=value;
            }
        }
        if(strength<line*12L || edge*5<strength)throw new Reject("blurred_gutter");
        return (double)edge/strength;
    }
    private int left(int row){
        int x0=gutter;
        for(int y=row*line;y<(row+1)*line;y++)
            for(int x=0;x<x0;x++)if(ink[y*gutter+x]>18){x0=x;break;}
        return x0;
    }
    private int lastX(int row){
        int x1=-1;
        for(int y=row*line;y<(row+1)*line;y++)
            for(int x=gutter-1;x>x1;x--)if(ink[y*gutter+x]>18){x1=x;break;}
        return x1;
    }
    private int[] cell(int start,int top){
        int[] result=new int[pitch*line];
        for(int y=0;y<line;y++)System.arraycopy(ink,(top+y)*gutter+start,result,y*pitch,pitch);
        return result;
    }
    private void calibrate(double sharpness) throws Reject {
        int x=left(0),end=lastX(0);
        pitch=requestedPitch>0?requestedPitch:x-left(9);
        right=(x+end+1+pitch)/2;
        if(x>end || pitch<4 || pitch>line || right>gutter || right<2*pitch ||
                Math.abs(x-left(9)-pitch)>2)throw new Reject("check_first_line_and_digit_width");
        int[][] learned=new int[10][];
        for(int i=0;i<10;i++){
            learned[(i+1)%10]=cell(right-pitch,i*line);
            int d=(i+1)%10;
            digitPower[d]=power(learned[d]);
            if(digitPower[d]<line*300L)throw new Reject("unreadable_digits");
        }
        // A blank or repeated gutter must never train itself as a valid alphabet.
        for(int i=0;i<10;i++)for(int j=0;j<i;j++)
            if(cos(learned[i],learned[j])>.989)throw new Reject("ambiguous_digits");
        profile=projection.clone();referenceSharpness=sharpness;digits=learned;
    }
    private static long power(int[] a){
        long n=0;
        for(int v:a)n+=(long)v*v;
        return n;
    }
    private static double cos(int[] a,int[] b){
        return cos(a,b,power(a),power(b));
    }
    private static double cos(int[] a,int[] b,long aa,long bb){
        long dot=0;
        for(int i=0;i<a.length;i++)dot+=(long)a[i]*b[i];
        return dot/Math.sqrt(Math.max(1.0,(double)aa*bb));
    }
    boolean matchesFont(CodeRows other){
        if(digits==null || other.digits==null || line!=other.line || width!=other.width ||
                rows!=other.rows || gutter!=other.gutter || pitch!=other.pitch || right!=other.right)return false;
        for(int i=0;i<10;i++)if(cos(digits[i],other.digits[i])<.97)return false;
        return true;
    }
    // Fold the vertical projection at the measured line pitch to locate partial top rows.
    private int offset() throws Reject {
        double best=0;
        int start=0;
        for(int s=0;s<line;s++){
            long dot=0;
            for(int i=0;i<line;i++)dot+=(long)projection[(i+s)%line]*profile[i];
            if(dot>best){best=dot;start=s;}
        }
        if(best<.84*Math.sqrt((double)power(profile)*power(projection)))throw new Reject("gutter_phase");
        return start==line-1?0:start;
    }
    private double confidence;
    private int read(int y) throws Reject {
        int value=0,factor=1,stop=right;
        int peak=0;
        for(int i=y*gutter;i<(y+line)*gutter;i++)peak=Math.max(peak,ink[i]);
        if(peak<17)return 0;
        while(stop>=pitch){
            int x=stop-pitch;
            int[] sample=cell(x,y);
            long energy=power(sample);
            if(energy<Math.max(line*150L,(long)peak*peak*line/10))break;
            int digit=-1;
            double best=0,next=0;
            for(int d=0;d<10;d++){
                double score=cos(sample,digits[d],energy,digitPower[d]);
                if(score>best){next=best;best=score;digit=d;}
                else next=Math.max(next,score);
            }
            if(best<.76 || best-next<.012 || factor>10000)throw new Reject("ambiguous_number");
            confidence=Math.min(confidence,best);
            value+=digit*factor;factor*=10;stop=x;
        }
        // Detect an extra digit cut off by an undersized gutter or a leading zero.
        for(int j=y;j<y+line;j++)for(int i=0;i<stop-1;i++)
            if(ink[j*gutter+i]>Math.max(19,peak/3))throw new Reject("clipped_number");
        if(factor==1 || value<factor/10)throw new Reject("invalid_number");
        return value;
    }
    Page inspect(int[] pixels,long stamp,boolean firstPage) throws Reject {
        double sharpness=measure(pixels);
        if(expected>0 && expected<10){
            for(int i=0;i<rows;i++)if((left(i)<gutter)!=(i<expected))
                throw new Reject("check_short_file");
            return new Page(pixels,stamp,1,expected,0,0,noiseFloor);
        }
        boolean fresh=digits==null;
        if(fresh){
            if(!firstPage)throw new Reject("first_page_required");
            calibrate(sharpness);
        }
        try{
            if(sharpness<referenceSharpness*.68)throw new Reject("blurred_gutter");
            int top=offset(),first=0,n=0;
            confidence=1;
            boolean blank=false;
            for(int y=top;y+line<=height;y+=line){
                int number=read(y);
                if(number==0){blank=true;continue;}
                if(blank || n>0 && number!=first+n)throw new Reject("nonconsecutive_numbers");
                if(n==0)first=number;
                n++;
            }
            if(n==0 || firstPage && (first!=1 || top!=0))throw new Reject("wrong_first_line");
            if(expected>0 && (first+n-1>expected || blank && first+n-1!=expected))
                throw new Reject("end_mismatch");
            return new Page(pixels,stamp,first,n,top,(int)Math.round(confidence*100),noiseFloor);
        }catch(Reject e){
            if(fresh)digits=null;
            throw e;
        }
    }
    // Compare horizontal text edges in three independent body strips. Empty strips contribute
    // no evidence. Test each row separately so a torn row cannot hide in a good page average.
    boolean agrees(Page a,Page b,int from,int to){
        int threshold=Math.max(a.noiseFloor,b.noiseFloor);
        for(int row=from;row<=to;row++){
            int p=(a.top+(row-a.first)*line)*width,q=(b.top+(row-b.first)*line)*width;
            for(int band=0;band<3;band++){
                int l=gutter+1+(width-gutter-1)*band/3,r=gutter+1+(width-gutter-1)*(band+1)/3;
                long aa=0,bb=0,ab=0;
                for(int y=1;y<line-1;y++){
                    int i=p+y*width,j=q+y*width;
                    int prevA=gray(a.pixels[i+l-1]),prevB=gray(b.pixels[j+l-1]);
                    for(int x=l;x<r;x++){
                        int nextA=gray(a.pixels[i+x]),nextB=gray(b.pixels[j+x]);
                        // A removed dot or changed digit can disappear in a whole-band average.
                        if(Math.abs(nextA-nextB)>84)return false;
                        int u=nextA-prevA,v=nextB-prevB;
                        prevA=nextA;prevB=nextB;
                        if(Math.abs(u)<threshold)u=0;
                        if(Math.abs(v)<threshold)v=0;
                        aa+=u*u;bb+=v*v;ab+=u*v;
                    }
                }
                if(Math.max(aa,bb)>line*5000L && ab<.65*Math.sqrt((double)aa*bb+1))return false;
            }
        }
        return true;
    }
}
