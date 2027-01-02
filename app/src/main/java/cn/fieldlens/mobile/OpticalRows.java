package cn.fieldlens.mobile;

import java.util.Arrays;

/** Perspective-corrected camera frame. Locate the actual glyphs after the
 * four-corner warp. Never infer a missing number from the previous page. */
final class OpticalRows extends CodeRows {
    private final int pitch,tagWidth;
    private final int[] mask,amount;
    private final Band[] bands;
    private double[][] font;
    private int[] scratch;
    private final int[] stripA,stripB;
    int rejectRow,bodyRow,labelScore;
    private final double[] sample=new double[77];
    private static final class Band {
        int left,right,top,bottom,count;
        double cy(){return .5*(top+bottom);}
        double cx(){return .5*(left+right);}
    }
    OpticalRows(int width,int rows,int line,int gutter,int digitWidth,int expected,int tagWidth){
        super(width,rows,line,gutter,digitWidth,expected);
        if(digitWidth<5 || digitWidth>line || gutter<2*digitWidth+4 || tagWidth<160)
            throw new IllegalArgumentException("拍屏模式需要数字宽度和完整路径区域");
        pitch=digitWidth;this.tagWidth=tagWidth;
        mask=new int[height*gutter];amount=new int[height];
        stripA=new int[width];stripB=new int[width];
        bands=new Band[rows];
        for(int i=0;i<rows;i++)bands[i]=new Band();
    }
    @Override CodeRows untrained(){return new OpticalRows(width,rows,line,gutter,pitch,expected,tagWidth);}
    @Override boolean matchesFont(CodeRows other){
        if(!(other instanceof OpticalRows))return false;
        OpticalRows old=(OpticalRows)other;
        if(font==null || old.font==null || pitch!=old.pitch || width!=old.width ||
            gutter!=old.gutter || rows!=old.rows || line!=old.line)return false;
        for(int i=0;i<10;i++)if(dot(font[i],old.font[i])<.97)return false;
        return true;
    }

    private int locate(int[] p) throws Reject {
        int peak=0;
        Arrays.fill(amount,0);
        for(int y=0;y<height;y++){
            int pos=y*width;
            int bg=(gray(p[pos])+gray(p[pos+1])+gray(p[pos+gutter-1])+gray(p[pos+gutter-2]))/4;
            for(int x=0;x<gutter;x++){
                int value=Math.max(0,Math.abs(gray(p[pos+x])-bg)-14);
                mask[y*gutter+x]=value;
                amount[y]=Math.max(amount[y],value);
            }
            peak=Math.max(peak,amount[y]);
        }
        if(peak<50)throw new Reject("blurred_gutter");
        int cut=Math.max(22,peak/4);
        int n=0;
        for(int y=0;y<height;){
            if(amount[y]<cut){y++;continue;}
            int start=y,left=gutter,right=-1;
            while(y<height && amount[y]>=cut){
                for(int x=0;x<gutter;x++)if(mask[y*gutter+x]>=cut){
                    left=Math.min(left,x);right=Math.max(right,x);
                }
                y++;
            }
            if(((start==0 || y==height) && y-start<line*.45) || start+y-1<line*.8 ||
                    2*height-start-y<line*.8)continue;
            rejectRow=n+1;
            if(y-start<line*.32 || y-start>line*.83 || n>=rows || left<1 || right>=gutter-1)
                throw new Reject("gutter_shape");
            Band b=bands[n];
            b.left=left;b.right=right;b.top=start;b.bottom=y-1;
            // Side bearings occupy a fraction of one cell, even for 3+ digits.
            b.count=(int)Math.round((right-left+1.0)/pitch+.18);
            if(b.count<1 || b.count>5)throw new Reject("clipped_number");
            if(n>0){
                double gap=b.cy()-bands[n-1].cy();
                if(Math.abs(gap-line)>Math.max(2.25,line*.13))throw new Reject("nonconsecutive_numbers");
            }
            n++;
        }
        rejectRow=0;
        if(n<10 || bands[0].cy()>line*1.48)throw new Reject("incomplete_gutter");
        return n;
    }

    private double at(double x,double y){
        if(x<0 || y<0 || x>=gutter-1 || y>=height-1)return 0;
        int i=(int)y*gutter+(int)x;
        x-=(int)x;y-=(int)y;
        return (mask[i]*(1-x)+mask[i+1]*x)*(1-y)+(mask[i+gutter]*(1-x)+mask[i+gutter+1]*x)*y;
    }
    private void glyph(double[] out,double x,double y) throws Reject {
        double power=0;
        int i=0;
        for(int j=-5;j<=5;j++)for(int k=-3;k<=3;k++){
            double z=at(x+k*pitch/9.5,y+j*line/15.0);
            out[i++]=z;power+=z*z;
        }
        if(power<8000)throw new Reject("unreadable_digits");
        double mean=0;
        for(double z:out)mean+=z;
        mean/=out.length;power=0;
        for(i=0;i<out.length;i++){out[i]-=mean;power+=out[i]*out[i];}
        if(power<4000)throw new Reject("blurred_gutter");
        double norm=1/Math.sqrt(power);
        for(i=0;i<out.length;i++)out[i]*=norm;
    }
    private static double dot(double[] a,double[] b){
        double sum=0;
        for(int i=0;i<a.length;i++)sum+=a[i]*b[i];
        return sum;
    }
    private double[][] learn(int n) throws Reject {
        if(n<10)throw new Reject("first_page_required");
        double[][] result=new double[10][sample.length];
        for(int i=0;i<10;i++){
            Band b=bands[i];
            if(b.count!=(i==9?2:1))throw new Reject("check_first_line_and_digit_width");
            glyph(result[(i+1)%10],b.cx()+(b.count-1)*pitch*.45,b.cy());
        }
        for(int i=1;i<10;i++)for(int j=0;j<i;j++)
            if(dot(result[i],result[j])>.989)throw new Reject("ambiguous_digits");
        return result;
    }

    private final double[][] evidence=new double[60*5][10];
    private final int[] estimates=new int[60];
    private double quality;
    private int read(int row,double[][] templates) throws Reject {
        Band b=bands[row];
        int value=0;
        for(int pos=0;pos<b.count;pos++){
            double[] scores=evidence[row*5+b.count-1-pos];
            double origin=b.cx()+(pos-.5*(b.count-1))*pitch*.96;
            Arrays.fill(scores,0);
            for(int dy=-2;dy<=2;dy++)for(int dx=-4;dx<=4;dx++){
                glyph(sample,origin+.36*dx,b.cy()+.4*dy);
                for(int d=0;d<10;d++)scores[d]=Math.max(scores[d],dot(templates[d],sample));
            }
            int digit=0;
            for(int d=1;d<10;d++)if(scores[d]>scores[digit])digit=d;
            value=10*value+digit;
        }
        return value;
    }
    @Override Page inspect(int[] p,long stamp,boolean firstPage) throws Reject {
        rejectRow=0;
        if(font==null && !firstPage)throw new Reject("first_page_required");
        int n=locate(p);
        double[][] templates=font==null?learn(n):font;
        quality=1;
        // Find the starting number from the glyphs alone. Even a strong vote
        // cannot fill a hole: every digit must support the same sequence.
        int first=0,votes=0;
        for(int i=0;i<n;i++){
            rejectRow=i+1;
            estimates[i]=read(i,templates)-i;
            if(votes==0)first=estimates[i];
            votes+=first==estimates[i]?1:-1;
        }
        rejectRow=0;votes=0;
        for(int i=0;i<n;i++)if(estimates[i]==first)votes++;
        if(first<1 || votes*3<n*2)throw new Reject("nonconsecutive_numbers");
        for(int i=0;i<n;i++){
            rejectRow=i+1;
            int number=first+i;
            for(int col=0;col<bands[i].count;col++){
                if(number==0)throw new Reject("invalid_number");
                double[] scores=evidence[i*5+col];
                double score=scores[number%10],other=0;
                for(int d=0;d<10;d++)if(d!=number%10)other=Math.max(other,scores[d]);
                if(score<.85 || other-score>.025)throw new Reject("ambiguous_number");
                quality=Math.min(quality,score);
                number/=10;
            }
            if(number!=0)throw new Reject("clipped_number");
        }
        rejectRow=0;
        if(firstPage && first!=1)throw new Reject("wrong_first_line");
        if(expected>0 && first+n-1>expected)throw new Reject("end_mismatch");
        if(n<rows-1 && first+n-1!=expected)throw new Reject("incomplete_gutter");
        // Zero is the only template originally learned beside another digit.
        // Average independently supported zeros at different raster phases,
        // only after validating every number of the first page. Do not adapt
        // the model to later screens or teach it a predicted number.
        if(font==null && n>=30)refineZero(templates,n);
        font=templates;
        int top=n==rows?0:Math.max(1,Math.min(line,(int)Math.round(bands[0].cy()-line*.5)));
        centerRows(p,n,top);
        return new Page(p,stamp,first,n,top,(int)Math.round(100*quality),18);
    }
    private void refineZero(double[][] templates,int n) throws Reject {
        double[] sum=templates[0].clone();
        int examples=1;
        for(int i=19;i<n;i+=10){
            if(estimates[i]!=1)continue;
            Band b=bands[i];
            glyph(sample,b.cx()+pitch*.48,b.cy());
            if(dot(templates[0],sample)<.90)continue;
            for(int j=0;j<sample.length;j++)sum[j]+=sample[j];
            examples++;
        }
        if(examples<3)return;
        double norm=Math.sqrt(dot(sum,sum));
        for(int j=0;j<sum.length;j++)sum[j]/=norm;
        templates[0]=sum;
    }

    // Only the source frame contributes pixels. Remove residual vertical drift
    // between measured centers so a whole number of rows fits each book span.
    private void centerRows(int[] p,int n,int top){
        if(scratch==null)scratch=new int[height*width];
        for(int y=0;y<n*line;y++){
            double row=(y+.5)/line-.5;
            int k=Math.max(0,Math.min(n-2,(int)Math.floor(row)));
            double sy=bands[k].cy()+(row-k)*(bands[k+1].cy()-bands[k].cy());
            int from=Math.min(height-1,Math.max(0,(int)Math.round(sy)));
            System.arraycopy(p,from*width,scratch,y*width,width);
        }
        System.arraycopy(scratch,0,p,top*width,n*line*width);
    }

    // Compare an active path rather than a tab that can remain visible when
    // deselected. Fit one translation for the whole strip. A bad word cannot
    // shift independently to fit a nearby word.
    private static double correlation(int[] a,int[] b,int shift,int left,int right,int stride,int tagWidth){
        int n=0;
        long x=0,y=0,xx=0,yy=0,xy=0;
        for(int row=2;row<a.length/tagWidth-2;row++)
            for(int i=row*tagWidth+left;i<row*tagWidth+right;i+=stride){
                int u=gray(a[i]),v=gray(b[i+shift]);
                x+=u;y+=v;xx+=u*u;yy+=v*v;xy+=u*v;n++;
            }
        if(n==0 || Math.abs(x-y)>24L*n)return -1;
        double va=xx-(double)x*x/n,vb=yy-(double)y*y/n;
        if(Math.max(va,vb)<80L*n)return stride==1?1:-1;
        if(Math.min(va,vb)<.4*Math.max(va,vb))return -1;
        return (xy-(double)x*y/n)/Math.sqrt(va*vb);
    }
    @Override boolean matchesLabel(int[] a,int[] b){
        return matchesLabel(a,b,tagWidth,score->labelScore=score);
    }
    static boolean matchesLabel(int[] a,int[] b,int tagWidth,java.util.function.IntConsumer report){
        report.accept(0);
        if(tagWidth<30 || a.length!=b.length || a.length%tagWidth!=0 || a.length/tagWidth<12)return false;
        double best=-1;
        int shift=0;
        for(int dy=-2;dy<=2;dy++)for(int dx=-3;dx<=3;dx++){
            int delta=dy*tagWidth+dx;
            double r=correlation(a,b,delta,3,tagWidth-3,3,tagWidth);
            if(r>best){best=r;shift=delta;}
        }
        double full=correlation(a,b,shift,3,tagWidth-3,1,tagWidth);
        report.accept((int)Math.round(full*100));
        if(best<.88 || full<.88)return false;
        for(int x=3;x<tagWidth-3;x+=12){
            int right=Math.min(tagWidth-3,x+24);
            if(correlation(a,b,shift,right-24,right,1,tagWidth)<.72)return false;
            if(right==tagWidth-3)break;
        }
        return true;
    }

    // A reflection can leave the gutter much brighter than the opposite edge.
    // Sample both margins outside the strokes. Use the more background-like
    // margin for this theme, then the median so a descender cannot set the level.
    private final int[] margins=new int[9];
    private int background(int[] pixels,int offset,int left,int right,int gutterLevel){
        for(int j=0;j<margins.length;j++){
            int x=left+(2*j+1)*(right-left)/(2*margins.length);
            int a=gray(pixels[offset+x]),b=gray(pixels[offset+(line-1)*width+x]);
            margins[j]=gutterLevel<128?Math.min(a,b):Math.max(a,b);
        }
        Arrays.sort(margins);
        int local=margins[margins.length/2];
        // Preserve the uniform-panel comparison. Never reinterpret a bright
        // selection or an opaque overlay as background.
        int delta=Math.abs(local-gutterLevel);
        return delta>20 && delta<=84 && (local<128)==(gutterLevel<128)?local:gutterLevel;
    }
    private static final int BLOCK=48;
    private long strip(Page page,int row,int[] out){
        int offset=(page.top+(row-page.first)*line)*width;
        int border=Math.max(2,line/8);
        int base=gray(page.pixels[offset+line/2*width]),bg=base;
        long sum=0;
        for(int x=gutter+1;x<width;x++){
            if((x-gutter-1)%BLOCK==0)bg=background(page.pixels,offset,x,Math.min(width,x+BLOCK),base);
            int lo=255,hi=0;
            for(int y=border;y<line-border;y++){
                int v=gray(page.pixels[offset+y*width+x]);
                lo=Math.min(lo,v);hi=Math.max(hi,v);
            }
            int s=Math.max(0,Math.max(hi-bg,bg-lo)-42);
            out[x]=s;
            sum+=s*s;
        }
        return sum;
    }
    @Override boolean agrees(Page a,Page b,int from,int to){
        bodyRow=0;
        if(from>to || from<a.first || from<b.first || to>a.last() || to>b.last())return false;
        int informative=0;
        for(int row=from;row<=to;row++){
            bodyRow=row;
            long aa=strip(a,row,stripA),bb=strip(b,row,stripB);
            if(Math.max(aa,bb)<2500)continue;
            // Full-height indentation guides can change brightness after a
            // scroll. They cannot establish a match. Require support in both
            // directions so a missing stroke still stops the capture.
            if(Math.max(aa,bb)<36000 && onlyGuides(a,b,row,stripA) && onlyGuides(b,a,row,stripB))continue;
            if(Math.min(aa,bb)<.22*Math.max(aa,bb)){
                if(a.first!=b.first && Math.max(aa,bb)<36000 && Math.min(aa,bb)<2500 &&
                    (aa>bb?stationary(a,b,row,stripA):stationary(b,a,row,stripB)))continue;
                return false;
            }
            long best=-1;
            int shift=0;
            for(int dx=-5;dx<=5;dx++){
                long ab=0;
                for(int x=gutter+1;x<width;x++)
                    if(x+dx>=0 && x+dx<width)ab+=stripA[x]*stripB[x+dx];
                if(ab>best){best=ab;shift=dx;}
            }
            if(best<.72*Math.sqrt((double)aa*bb))return false;
            // A high whole-line score must not hide added or missing strokes.
            for(int x=gutter+1;x<width;x++){
                if(stripA[x]>88 && !near(stripB,x+shift) && !isolated(a,b,row,stripA,x) ||
                   stripB[x]>88 && !near(stripA,x-shift) && !isolated(b,a,row,stripB,x))return false;
            }
            informative++;
        }
        bodyRow=0;
        return informative>0;
    }
    private boolean onlyGuides(Page src,Page other,int row,int[] strip){
        boolean found=false;
        for(int x=gutter+1;x<width;x++){
            if(strip[x]<=10)continue;
            int sign=guide(src,row,x);
            if(sign==0 || (guide(other,row,x)!=sign && guide(other,row,x-1)!=sign &&
                           guide(other,row,x+1)!=sign))return false;
            found=true;
        }
        return found;
    }
    private int guide(Page page,int row,int x){
        if(x<gutter+4 || x+3>=width)return 0;
        int pos=(page.top+(row-page.first)*line)*width+x;
        int low=255,high=0,sign=0;
        for(int y=0;y<line;y++,pos+=width){
            int v=gray(page.pixels[pos]);
            int left=v-gray(page.pixels[pos-3]),right=v-gray(page.pixels[pos+3]);
            if(y==0)sign=left>0?1:-1;
            if(sign*left<24 || sign*right<24)return 0;
            low=Math.min(low,v);
            high=Math.max(high,v);
            if(high-low>32)return 0;
        }
        return sign;
    }
    private static boolean near(int[] strip,int x){
        for(int i=Math.max(0,x-3);i<=Math.min(strip.length-1,x+3);i++)if(strip[i]>20)return true;
        return false;
    }
    // Evidence of a compact speck fixed to the panel. Never edit a pixel or
    // count the speck as a match. Real punctuation moves with the text.
    private boolean isolated(Page src,Page other,int row,int[] strip,int x){
        if(src.first==other.first || x<gutter+6 || x+5>=width)return false;
        int left=x,right=x;
        while(left>x-5 && strip[left-1]>10)left--;
        while(right<x+5 && strip[right+1]>10)right++;
        if(right-left>2 || strip[left-2]>10 || strip[right+2]>10)return false;
        for(int i=left;i<=right;i++)if(strip[i]>strip[x])x=i;
        return stationaryAt(src,other,row,strip[x],x);
    }
    private boolean stationary(Page src,Page other,int row,int[] strip){
        int left=width,right=-1,peak=0,x=0;
        for(int i=gutter+1;i<width;i++)if(strip[i]>10){
            left=Math.min(left,i);right=i;
            if(strip[i]>peak){peak=strip[i];x=i;}
        }
        return right>=left && right-left<=2 && stationaryAt(src,other,row,peak,x);
    }
    private boolean stationaryAt(Page src,Page other,int row,int peak,int x){
        if(peak>147 || x<3 || x+3>=width)return false;
        int y0=src.top+(row-src.first)*line;
        int mid=y0+line/2;
        int bg=gray(src.pixels[mid*width]),start=-1,end=-1;
        for(int y=y0+1;y<y0+line-1;y++){
            if(gray(src.pixels[y*width+x])-bg<62)continue;
            if(start<0)start=y;
            end=y;
        }
        if(start<0 || end-start>3)return false;
        // The same panel pixel can land on either side of a resampling
        // boundary. Require support in two rows for a lateral offset.
        for(int dy=-2;dy<=2;dy++)for(int dx=-1;dx<=1;dx++){
            if(start+dy<other.top || end+dy>=other.top+other.count*line)continue;
            if(x+dx<3 || x+dx+3>=width)continue;
            int matches=0,error=0;
            for(int y=start;y<=end;y++){
                int p=(y+dy)*width+x+dx,v=gray(other.pixels[p]);
                int delta=Math.abs(v-gray(src.pixels[y*width+x]));
                if(delta<=(peak>62?48:26) &&
                    v-gray(other.pixels[p-3])>=45 && v-gray(other.pixels[p+3])>=45){
                    matches++;error+=delta;
                }
            }
            if(matches>=(peak>62 || dx!=0?2:1) && error<=30*matches)return true;
        }
        return false;
    }
}
