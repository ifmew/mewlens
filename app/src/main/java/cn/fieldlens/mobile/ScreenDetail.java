package cn.fieldlens.mobile;

/** Screen-specific measurements on sensor pixels. No character recognition or synthesis. */
final class ScreenDetail {
    private ScreenDetail(){}
    static final int COLS=5, ROWS=5, BLOCK=64;

    // Start at the device's own AF result. Sample centres first for a bounded slow-device path.
    static float[] positions(float af,float limit,boolean afLocked){
        if(!(af>0 && af<=limit))return new float[0];
        float step=afLocked?Math.max(.12f,Math.min(.42f,.12f*af)):
            Math.max(.20f,Math.min(.55f,.20f*af));
        float[] values=new float[5];
        int count=0;
        for(int i:new int[]{0,-1,1,-2,2}){
            float value=af+i*step;
            if(value>=0 && value<=limit)values[count++]=value;
        }
        return java.util.Arrays.copyOf(values,count);
    }
    private static int luma(int argb){
        return (77*(argb>>16&255)+150*(argb>>8&255)+29*(argb&255)+128)>>8;
    }
    // Energy of two-pixel transitions, summed over the same patches in every frame.
    // Ignore flat regions. A blank white page must not choose the noisiest frame.
    static float measure(int[] argb,int w,int h){
        long fine=0;
        int edges=0;
        for(int y=2;y<h-2;y+=3){
            int i=y*w;
            int a=luma(argb[i]),b=luma(argb[i+1]),c=luma(argb[i+2]),d=luma(argb[i+3]);
            for(int x=4;x<w;x++){
                int e=luma(argb[i+x]);
                int high=Math.max(Math.max(a,b),Math.max(c,Math.max(d,e)));
                int low=Math.min(Math.min(a,b),Math.min(c,Math.min(d,e)));
                int idx=i+x-2;
                int dy=luma(argb[idx+w])-luma(argb[idx-w]);
                // Reject long straight panel boundaries. Retain both stroke
                // junctions and narrow strokes bounded on two sides.
                boolean stroke=c+12<=Math.min(a,e) || c-12>=Math.max(a,e);
                if(high-low>=12 && (Math.abs(dy)>=7 || stroke)){
                    int dx=d-b;
                    fine+=dx*dx+dy*dy;
                    edges++;
                }
                a=b;b=c;c=d;d=e;
            }
        }
        return edges<24?0:(float)fine/(w*h);
    }
    // Balance independent areas rather than counting the same central line twice.
    // Give a lone cursor or dust speck less weight than a patch of text.
    private static double[] losses(float[][] scores,int count){
        if(count<2)return null;
        double[] losses=new double[count];
        int usable=0;
        float strongestTile=0;
        for(int i=0;i<count;i++)for(float value:scores[i])strongestTile=Math.max(strongestTile,value);
        for(int j=0;j<scores[0].length;j++){
            float peak=0;
            int valid=0;
            for(int i=0;i<count;i++){
                peak=Math.max(peak,scores[i][j]);
                if(scores[i][j]>0)valid++;
            }
            if(valid<2 || peak<.5f)continue;
            usable++;
            float weight=Math.min(1f,4*peak/strongestTile);
            for(int i=0;i<count;i++){
                double drop=1-scores[i][j]/peak;
                losses[i]+=weight*drop*(1+drop);
            }
        }
        if(usable<4)return null;
        // Also compare total stroke energy, with only a small weight. This keeps
        // large text readable if the weakest corner contains little but noise.
        double[] energy=new double[count];
        double strongest=0;
        for(int i=0;i<count;i++){
            for(float value:scores[i])energy[i]+=value;
            strongest=Math.max(strongest,energy[i]);
        }
        for(int i=0;i<count;i++)losses[i]=losses[i]/usable+.15*(1-energy[i]/strongest);
        return losses;
    }
    private static int best(double[] loss){
        if(loss==null)return -1;
        int k=0;
        for(int i=1;i<loss.length;i++)if(loss[i]<loss[k])k=i;
        return loss[0]-loss[k]<.004?0:k;
    }
    // A broad peak can straddle two steps. Only interpolate within the immediate
    // neighbourhood of the measured winner, never across a separated second peak.
    static float balance(float[] positions,float[][] scores,int count){
        double[] loss=losses(scores,count);
        int k=best(loss);
        if(k<0)return -1;
        if(count<3)return positions[k];
        double sum=0,total=0;
        float step=Math.abs(positions[0]-positions[1]);
        for(int i=0;i<count;i++){
            if(Math.abs(positions[i]-positions[k])>step*1.01f)continue;
            double weight=Math.max(0,1-(loss[i]-loss[k])/.28);
            sum+=weight*positions[i];
            total+=weight;
        }
        return (float)(sum/total);
    }

    // A 2-scale, noise-gated luminance filter. Read original pixels in overlapping
    // strips, then write only the central rows. Integral sums are strip-local.
    static final int RADIUS=6;
    private static int mean(int[] table,int i,int stride,int r){
        int side=2*r+1, tl=i-r*(stride+1), bl=tl+side*stride;
        return (table[bl+side]-table[bl]-table[tl+side]+table[tl]+side*side/2)/(side*side);
    }
    private static int clip(int v){return Math.min(255,Math.max(0,v));}
    static void enhance(int[] pixels,int[] table,int w,int h,int scale){
        int stride=w+1, small=scale==2?2:1, large=scale==2?RADIUS:3;
        for(int y=0;y<h;y++){
            int sum=0,base=y*stride;
            for(int x=0;x<w;x++){
                sum+=luma(pixels[y*w+x]);
                table[base+stride+x+1]=table[base+x+1]+sum;
            }
        }
        for(int y=large;y<h-large;y++)for(int x=large;x<w-large;x++){
            int idx=y*w+x, rgb=pixels[idx], v=luma(rgb), i=y*stride+x;
            int near=mean(table,i,stride,small);
            int paper=mean(table,i,stride,large);
            int detail=v-near,band=v-paper;
            // A smooth background and weak JPEG residuals should be left alone.
            if(Math.abs(detail)<3 && Math.abs(band)<7)continue;
            int fine=v-mean(table,i,stride,1);
            int structure=Math.max(Math.abs(band-fine),Math.abs(detail));
            if(structure<4)continue;
            int boost=(scale==2?fine*2+detail:detail*2)+band/5;
            // On dark themes, a light stroke can be wider than its dark gap.
            // Blend towards the broader stroke response as background luminance falls.
            int dark=Math.min(64,Math.max(0,144-paper));
            boost=(boost*(64-dark)+(detail*2+band/2)*dark)/64;
            int mag=Math.abs(boost);
            if(mag<=7)continue;
            int change=Math.min(60,(mag-7)*75/(mag+35))*Math.min(12,structure-3)/12;
            // Estimate the background on all four sides of a stroke. Sharpen gaps
            // inside small characters without painting a bright ridge around them.
            int r=scale==2?4:2;
            int x1=mean(table,i-r,stride,1),x2=mean(table,i+r,stride,1);
            int y1=mean(table,i-r*stride,stride,1),y2=mean(table,i+r*stride,stride,1);
            int lo=Math.min(Math.min(x1,x2),Math.min(y1,y2));
            int hi=Math.max(Math.max(x1,x2),Math.max(y1,y2));
            if(boost<0 && v>100 && band< -5 && hi-lo<48)
                change+=Math.min(42,(-band-5)*2)*Math.min(80,v-100)/80;
            if(boost>0 && v>145 && paper>120)change=Math.min(change,5+Math.max(0,hi-v));
            if(boost<0 && v<45)change=Math.min(change,12+Math.max(0,v-lo));
            int room=boost>0?255-v:v;
            change=change*Math.min(115,room)/115;
            if(boost<0)change=-change;
            pixels[idx]=0xff000000 | (clip((rgb>>16&255)+change)<<16) |
                (clip((rgb>>8&255)+change)<<8) | clip((rgb&255)+change);
        }
    }
}
