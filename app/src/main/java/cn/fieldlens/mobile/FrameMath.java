package cn.fieldlens.mobile;

/** Coordinate math shared by the viewfinder and the saved, upright 16:9 frame. */
final class FrameMath {
    static final int WIDTH=1920, HEIGHT=1080;
    private FrameMath() {}
    // AF coordinates are always in the upright 1920x1080 view, independent of JPEG detail.
    static boolean validFocus(int x,int y){return x>=0 && x<WIDTH && y>=0 && y<HEIGHT;}
    static boolean validRoi(int[] r){
        return r!=null && r.length==4 && validFocus(r[0],r[1]) &&
            r[0]<r[2] && r[1]<r[3] && r[2]<=WIDTH && r[3]<=HEIGHT;
    }
    static int[] scaleRoi(int[] r,int scale){
        if(!validRoi(r) || (scale!=1 && scale!=2))throw new IllegalArgumentException("裁剪区域超出画面");
        return new int[]{r[0]*scale,r[1]*scale,r[2]*scale,r[3]*scale};
    }
    // Bound the centered capture crop by the furthest horizontal and vertical screen edges.
    static float fitZoom(int[] xy,float current,float max){
        if(xy==null)return current;
        float ratio=max/current;
        for(int i=0;i<xy.length;i++){
            float half=i%2==0?WIDTH*.5f:HEIGHT*.5f;
            float distance=Math.abs(xy[i]-half);
            if(distance>0)ratio=Math.min(ratio,.96f*half/distance);
        }
        return Math.max(1f,Math.min(max,(float)Math.floor(current*ratio*100)/100));
    }
    static int[] zoomedCorners(int[] xy,int width,int height,float ratio){
        if(xy==null || ratio==1f)return xy;
        int[] result=new int[xy.length];
        for(int i=0;i<xy.length;i++){
            int dim=i%2==0?width:height;
            float half=dim*.5f;
            result[i]=Math.round(half+(xy[i]-half)*ratio);
            if(result[i]<0 || result[i]>=dim)return null;
        }
        return result;
    }
    static int photoScale(boolean hd,int width,int height,int rotation){
        int w=rotation%180==0?width:height, h=rotation%180==0?height:width;
        return hd && w>=WIDTH*2 && h>=HEIGHT*2?2:1;
    }
    static int rotation(int sensor,int display) {
        return rotation(sensor,display,false);
    }
    static int rotation(int sensor,int display,boolean front) {
        return (sensor+(front?display:-display)+360)%360;
    }
    static float scale(int w,int h,int degrees,int outW,int outH) {
        if(w<=0 || h<=0 || outW<=0 || outH<=0) throw new IllegalArgumentException();
        return Math.max((float)outW/(degrees%180==0?w:h),(float)outH/(degrees%180==0?h:w));
    }
    // Prefer native UHD and then the smallest bounded stream covering it.
    // Keep the largest usable sensor crop on cameras without a UHD JPEG stream.
    static long stillScore(int width,int height) {
        if(width<=0 || height<=0) return Long.MAX_VALUE;
        long area=(long)width*height;
        if(area<=15000000 && Math.max(width,height)>=2*WIDTH && Math.min(width,height)>=2*HEIGHT)
            return area-4L*WIDTH*HEIGHT;
        if(area<=15000000){
            long usable=Math.min(9L*Math.max(width,height),16L*Math.min(width,height));
            return 100000000L-usable*1000L+Math.abs(9L*width-16L*height);
        }
        return 50000000000L+area;
    }
    static long compatibilityScore(int width,int height){
        if(width<=0 || height<=0)return Long.MAX_VALUE;
        long area=(long)width*height;
        long undersize=Math.max(0,1920-Math.min(width,height));
        long aspect=Math.abs(3L*width-4L*height);
        return (area>5000000 ? 5000000000L:0) + undersize*1000000L + aspect*1000L + Math.abs(area-4915200L);
    }
    static int bound(int n,int min,int max) {return Math.min(max,Math.max(min,n));}
}
