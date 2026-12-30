package cn.fieldlens.mobile;

import java.util.Arrays;

/** Four long transitions from a dark bezel into a display, in upright finder coordinates. */
final class ScreenTracker {
    static final int WIDTH=480, HEIGHT=270;
    private static final int BEZEL=3;

    // Tracker points include the bezel stroke. Undo its offset before mapping into the JPEG.
    static int[] imageCorners(float[] points, int width, int height){
        if(points==null)return null;
        int[] xy=new int[8];
        for(int i=0;i<8;i+=2){
            xy[i]=Math.round((points[i]+(i==0 || i==6?BEZEL:-BEZEL))*width/WIDTH);
            xy[i+1]=Math.round((points[i+1]+(i<4?BEZEL:-BEZEL))*height/HEIGHT);
        }
        return xy;
    }
    private static final int SLOPES=32;
    private final int[] grey=new int[WIDTH*HEIGHT];
    private final int[] votes=new int[WIDTH*(2*SLOPES+1)];
    private float[] candidate, held;
    private long since, lastSeen;

    private static final class Edge {
        final float slope, middle;
        Edge(float slope,float middle){this.slope=slope;this.middle=middle;}
        float at(float t){return middle+t*slope;}
    }

    // Vote by intercept at the frame centre, so both ends contribute even when tilted.
    private Edge edge(boolean vertical, boolean start){
        int across=vertical?WIDTH:HEIGHT, along=vertical?HEIGHT:WIDTH;
        int step=vertical?1:WIDTH, line=vertical?WIDTH:1;
        int sign=start?step:-step;
        int from=start?3:across*3/5, to=start?across*2/5:across-3;
        Arrays.fill(votes,0);
        for(int t=along/6;t<along*5/6;t+=2){
            int offset=t-along/2;
            for(int p=from;p<to;p++){
                int i=t*line+p*step;
                // A dark window may leave just one bright pixel between it and the bezel.
                int outside=grey[i-sign], inside=Math.max(grey[i],grey[i+sign]);
                if(outside>90 || inside-outside<26 || grey[i-2*sign]>100)continue;
                // Count a transition once per scan line, even on blurred edges.
                if(grey[i]<(outside+inside)/2)continue;
                int weight=inside-outside>=55?2:1;
                for(int k=-SLOPES;k<=SLOPES;k++){
                    int mid=p-Math.round(offset*k/100f);
                    if(mid>=from && mid<to)votes[(k+SLOPES)*across+mid]+=weight;
                }
            }
        }
        int best=0,center=0,tilt=0;
        for(int k=-SLOPES;k<=SLOPES;k++){
            for(int p=from+1;p<to-1;p++){
                int i=(k+SLOPES)*across+p;
                int score=2*votes[i]+votes[i-1]+votes[i+1];
                if(score>best){best=score;center=p;tilt=k;}
            }
        }
        if(best<along/4)return null;
        return new Edge(tilt/100f,center);
    }

    private static void intersect(float[] points,int index,Edge x,Edge y){
        float px=(x.at(y.middle-HEIGHT/2f)-x.slope*y.slope*WIDTH/2f)/(1-x.slope*y.slope);
        points[index]=px;
        points[index+1]=y.at(px-WIDTH/2f);
    }

    // Check the entire perimeter, including the two ends outside the central voting band.
    private boolean supported(float[] points,int side){
        int next=(side+2)%8;
        int step=side==0?WIDTH:side==2?-1:side==4?-WIDTH:1;
        int hits=0;
        for(int n=1;n<40;n++){
            float f=n/40f;
            int x=Math.round(points[side]*(1-f)+points[next]*f);
            int y=Math.round(points[side+1]*(1-f)+points[next+1]*f);
            int i=y*WIDTH+x;
            for(int j=-2;j<=2;j++){
                int p=i+j*step;
                if(grey[p-step]<96 && Math.max(grey[p],grey[p+step])-grey[p-step]>=22){hits++;break;}
            }
        }
        return hits>=23;
    }

    float[] detect(int[] pixels){
        for(int i=0;i<grey.length;i++){
            int rgb=pixels[i];
            grey[i]=((rgb>>16&255)+2*(rgb>>8&255)+(rgb&255))/4;
        }
        Edge left=edge(true,true),right=edge(true,false);
        if(left==null || right==null)return null;
        Edge top=edge(false,true),bottom=edge(false,false);
        if(top==null || bottom==null)return null;
        float[] points=new float[8];
        intersect(points,0,left,top);
        intersect(points,2,right,top);
        intersect(points,4,right,bottom);
        intersect(points,6,left,bottom);
        for(int i=0;i<8;i+=2){
            if(points[i]<4 || points[i]>WIDTH-5 || points[i+1]<4 || points[i+1]>HEIGHT-5)return null;
        }
        float width=right.middle-left.middle, height=bottom.middle-top.middle;
        if(width<WIDTH*.42f || height<HEIGHT*.42f || width/height<1.05f || width/height>2.6f)return null;
        for(int i=0;i<8;i+=2)if(!supported(points,i))return null;
        // Keep the stroke on the bezel, outside the first and last display pixels.
        for(int i=0;i<8;i+=2){
            points[i]+=i==0 || i==6?-BEZEL:BEZEL;
            points[i+1]+=i<4?-BEZEL:BEZEL;
        }
        return points;
    }

    private static boolean near(float[] a,float[] b,float tolerance){
        for(int i=0;i<8;i++)if(Math.abs(a[i]-b[i])>tolerance)return false;
        return true;
    }

    // Keep the same immutable corners through small focus changes or a brief reflection.
    float[] track(float[] found,long now){
        if(found==null){
            candidate=null;
            if(now-lastSeen>650)held=null;
            return held;
        }
        if(now-lastSeen>650)candidate=null;
        lastSeen=now;
        if(held!=null && near(held,found,5))return held;
        held=null;
        if(candidate==null || !near(candidate,found,3)){
            candidate=found;
            since=now;
        }else if(now-since>=800){
            held=candidate;
        }
        return held;
    }
}
