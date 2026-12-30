package cn.fieldlens.mobile;

import java.io.IOException;
import java.util.Arrays;

/** Optical format of FieldLens-Lab.html. No answer or text is decoded here. */
final class LabBoard {
    static final int W=1920,H=1080;
    static final int OPEN=0, PASS=4, WRONG=5;
    final int run, round, stage;
    private final boolean[] ink;
    private LabBoard(int run,int round,int stage,boolean[] ink){
        this.run=run;this.round=round;this.stage=stage;this.ink=ink;
    }
    private static void require(boolean ok) throws IOException {
        require(ok,"ALIGN");
    }
    // Keep BOARD for the existing USB protocol. The LAN client can show the precise check.
    static final class Unreadable extends IOException {
        private static final long serialVersionUID=1L;
        final String check;
        final int missing;
        Unreadable(String check){this(check,0);}
        Unreadable(String check,int missing){super("BOARD");this.check=check;this.missing=missing;}
        String instructions(){
            if(missing==0 || Integer.bitCount(missing)==1)return hint(check);
            if(missing==15)return "未找到四个角标，请确认本本已开始实验，屏幕没有过曝";
            String[] positions={"左上","右上","左下","右下"};
            StringBuilder areas=new StringBuilder();
            for(int i=0;i<4;i++)if((missing&(1<<i))!=0)areas.append(positions[i]).append(" ");
            return "未识别角标 "+areas.toString().trim();
        }
    }
    private static void require(boolean ok,String check) throws IOException {
        if(!ok)throw new Unreadable(check);
    }
    static String hint(String check){
        switch(check){
            case "TOPLEFT":return "未识别左上粉色方块，请留出边距并避开反光";
            case "TOPRIGHT":return "未识别右上粉色方块，请留出边距并避开反光";
            case "BOTTOMLEFT":return "未识别左下粉色方块，请留出边距并避开反光";
            case "BOTTOMRIGHT":return "未识别右下粉色方块，请留出边距并避开反光";
            case "STRIPE":return "顶部色条不清楚，检查测试页焦点、鼠标位置和屏幕反光";
            case "BUTTON":return "确认按钮不清楚，请将鼠标停在按钮上，避免遮挡两侧";
            case "BORDER":return "未识别选项高亮边框，请检查反光和焦点";
            case "DIGITS":return "数字不清楚，请对焦并调整屏幕亮度";
            default:return "请正对屏幕，让测试页占画面宽度约八成";
        }
    }
    private static final String[] CORNERS={"TOPLEFT","TOPRIGHT","BOTTOMLEFT","BOTTOMRIGHT"};

    // Search each outer quadrant for a filled pink square. Work on a 1/3-size mask.
    private static double[] corner(int[] src,int i,boolean lowContrast) {
        int w=240,h=136,x0=(i&1)==0?0:W-w*3,y0=i<2?0:H-h*3;
        boolean[] mask=new boolean[w*h];
        int[] todo=new int[w*h];
        for(int y=0;y<h;y++)for(int x=0;x<w;x++){
            int p=src[(y0+y*3)*W+x0+x*3],r=p>>16&255,g=p>>8&255,b=p&255;
            // A photographed panel can have much less chroma than a rendered one.
            // Recheck only missing squares. Shape, board geometry and all page checks still apply.
            mask[y*w+x]=lowContrast
                ? r>78 && b>68 && r-g>20 && b-g>16 && r*2>b && b*2>r
                : r>105 && b>86 && r-g>39 && b-g>26 && r*2>b;
        }
        int best=0;
        double cx=0,cy=0;
        for(int t=0;t<mask.length;t++){
            if(!mask[t])continue;
            int n=1,sx=0,sy=0,l=w,r=0,top=h,bottom=0;
            todo[0]=t;mask[t]=false;
            for(int a=0;a<n;a++){
                int k=todo[a],x=k%w,y=k/w;
                sx+=x;sy+=y;
                l=Math.min(l,x);r=Math.max(r,x);top=Math.min(top,y);bottom=Math.max(bottom,y);
                if(x>0 && mask[k-1]){mask[k-1]=false;todo[n++]=k-1;}
                if(x<w-1 && mask[k+1]){mask[k+1]=false;todo[n++]=k+1;}
                if(y>0 && mask[k-w]){mask[k-w]=false;todo[n++]=k-w;}
                if(y<h-1 && mask[k+w]){mask[k+w]=false;todo[n++]=k+w;}
            }
            int dx=r-l+1,dy=bottom-top+1;
            if(n>best && n>=50 && n<1150 && dx*5>dy*3 && dy*5>dx*3 &&
                    n>dx*dy*.6 && l>0 && top>0 && r<w-1 && bottom<h-1){
                best=n;cx=x0+3.0*sx/n;cy=y0+3.0*sy/n;
            }
        }
        return best==0?null:new double[]{cx,cy,best};
    }

    // Map the four marker centres to a rectangle. Reuse the input array for the result.
    static LabBoard read(int[] pixels) throws IOException {
        require(pixels.length==W*H);
        double[][] markers=new double[4][];
        int missing=0;
        for(int n=0;n<4;n++){
            markers[n]=corner(pixels,n,false);
            if(markers[n]==null)markers[n]=corner(pixels,n,true);
            if(markers[n]==null)missing|=1<<n;
        }
        if(missing!=0)throw new Unreadable(CORNERS[Integer.numberOfTrailingZeros(missing)],missing);
        double[] a=markers[0],b=markers[1],c=markers[2],d=markers[3];
        double dx=b[0]-a[0],dy=c[1]-a[1];
        require(dx>850 && dy>450 && dx/dy>1.45 && dx/dy<2.35);
        require(Math.abs(b[1]-a[1])<135 && Math.abs(d[1]-c[1])<135 &&
                Math.abs(c[0]-a[0])<140 && Math.abs(d[0]-b[0])<140);
        for(double[] p:new double[][]{a,b,c,d})
            require(p[2]>.35*a[2] && p[2]<2.85*a[2]);
        double i=b[0]-d[0],j=c[0]-d[0],k=b[1]-d[1],l=c[1]-d[1];
        double ex=a[0]-b[0]-c[0]+d[0],ey=a[1]-b[1]-c[1]+d[1];
        double det=i*l-j*k;
        require(Math.abs(det)>230000);
        double g=(ex*l-j*ey)/det, h=(i*ey-ex*k)/det;
        require(Math.abs(g)<.32 && Math.abs(h)<.32);
        double ax=dx+g*b[0],bx=c[0]-a[0]+h*c[0],ay=b[1]-a[1]+g*b[1],by=dy+h*c[1];
        int[] aligned=new int[W*H];
        Arrays.fill(aligned,0xff0c1622);
        for(int y=76;y<1024;y++){
            double v=(y-76)/928.0, x1=bx*v+a[0],y1=by*v+a[1],z=1+h*v;
            for(int x=122;x<1798;x++){
                double u=(x-76)/1768.0,scale=1/(z+g*u);
                int px=(int)((x1+ax*u)*scale+.5),py=(int)((y1+ay*u)*scale+.5);
                require(px>=0 && px<W && py>=0 && py<H);
                aligned[y*W+x]=pixels[py*W+px];
            }
        }
        LabBoard board=decode(aligned);
        // Return only the inner board. Discard room, corner markers and telemetry.
        Arrays.fill(aligned,0,140*W,0xff0c1622);
        System.arraycopy(aligned,0,pixels,0,aligned.length);
        return board;
    }

    private static LabBoard decode(int[] p) throws IOException {
        int data=0,checksum=17,tail=0;
        for(int n=0;n<36;n++){
            int blue=0,gold=0;
            for(int y=88;y<=100;y+=3)for(int x=254+n*40;x<=266+n*40;x+=3){
                int rgb=p[W*y+x],r=rgb>>16&255,g=rgb>>8&255,b=rgb&255;
                if(b>102 && b-r>42 && g-r>24)blue++;
                if(r>102 && r-b>42 && g-b>24)gold++;
            }
            require(blue>=20 || gold>=20,"STRIPE");
            int bit=blue>gold?1:0;
            if(n<29){data=data*2+bit;checksum=(checksum*3+bit)%127;}
            else tail=tail*2+bit;
        }
        int run=data>>5&65535,round=data>>3&3,stage=data&7;
        require(data>>21==0xb4 && checksum==tail && run!=0 && round!=0 && stage<=WRONG,"STRIPE");
        require(stage!=PASS || round==3,"STRIPE");
        // Check the visible button itself and, before clicking, the matching card outline.
        for(int sign:new int[]{-1,1}){
            int button=0;
            for(int y=842;y<=912;y+=5)for(int x=950;x<=970;x+=5)
                if(mint(p[y*W+x+sign*221],stage==OPEN?39:90))button++;
            require(button>=39,"BUTTON");
            if(stage>=1 && stage<=3){
                int border=0,mid=416+544*(stage-1)+sign*130;
                for(int y=455;y<=485;y++)for(int x=mid-8;x<=mid+8;x+=4)
                    if(mint(p[y*W+x],92))border++;
                require(border>=8,"BORDER");
            }
        }
        // A covered target or option must not be accepted even if the edges are visible.
        boolean[] ink=new boolean[16*10*14];
        int pos=0;
        for(int group=0;group<4;group++)for(int digit=0;digit<4;digit++){
            int cx=(group==0?960:416+544*(group-1))-147+digit*98,cy=group==0?345:655;
            int bright=0,dim=0;
            for(int y=cy-65;y<cy+70;y+=10)for(int x=cx-45;x<=cx+45;x+=10){
                int white=0;
                for(int sy=y-4;sy<=y+4;sy+=2)for(int sx=x-4;sx<=x+4;sx+=2){
                    int rgb=p[sy*W+sx],r=rgb>>16&255,g=rgb>>8&255,b=rgb&255;
                    if(r+2*g+b>540 && Math.min(r,b)>84){white++;bright++;}
                    if(r+2*g+b<390)dim++;
                }
                ink[pos++]=white>=12;
            }
            require(bright>=155 && dim>=1300,"DIGITS");
        }
        return new LabBoard(run,round,stage,ink);
    }

    private static boolean mint(int rgb,int minimum){
        int r=rgb>>16&255,g=rgb>>8&255,b=rgb&255;
        return g>minimum && g-r>16 && g+16>b;
    }

    boolean sameQuestion(LabBoard other){
        if(run!=other.run || round!=other.round)return false;
        for(int slot=0;slot<16;slot++){
            int changed=0;
            for(int i=slot*140;i<(slot+1)*140;i++)if(ink[i]!=other.ink[i])changed++;
            if(changed>34)return false;
        }
        return true;
    }
}
