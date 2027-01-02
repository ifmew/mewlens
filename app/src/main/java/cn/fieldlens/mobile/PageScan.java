package cn.fieldlens.mobile;

import java.io.IOException;
import java.util.concurrent.*;

/** Whole views in input order. Page numbers refer only to images, never to source lines. */
final class PageScan extends CaptureRun {
    static final int HOME=1,NEXT=2;
    private final int limit,tagWidth;
    private int[] identity,pixels;
    private short[] candidate,previous,beforeHome;
    private long stamp,keyTime;
    private int kept,previousThumb=-1,thumb=-1,thumbSize,track;
    private boolean thumbMoved;
    int same,labelScore,similarity,unchangedFrames;
    boolean endHint;
    private ExecutorService writer;
    private Future<int[]> pending;
    PageScan(java.io.File dir,int width,int height,int limit,int tagWidth){
        super(new CaptureBook(dir,width,height,true));
        this.limit=limit;this.tagWidth=tagWidth;
    }
    @Override int[] buffer(){
        if(pixels==null)pixels=new int[book.width*book.line];
        return pixels;
    }
    // One encoder, at most one pending view. The camera must never reuse its
    // pixels until the writer has sealed that view, including on cancellation.
    void pipeline(){writer=Executors.newSingleThreadExecutor();}
    private int[] drain() throws IOException {
        if(pending==null)return null;
        boolean interrupted=false;
        try{
            for(;;)try{return pending.get();}
            catch(InterruptedException e){interrupted=true;}
            catch(ExecutionException e){throw new IOException("page write",e.getCause());}
        }finally{
            pending=null;
            if(interrupted)Thread.currentThread().interrupt();
        }
    }
    private void save(int[] page,long time) throws IOException {
        int[] spare=drain();
        int frame=frames;
        CodeRows.Page image=new CodeRows.Page(page,time,++kept,1,0,0,0);
        if(writer==null){
            book.append(image,frame);book.seal();
        }else{
            pending=writer.submit(()->{book.append(image,frame);book.seal();return page;});
            pixels=spare;
        }
    }
    void afterKey(long now){keyTime=now;}

    // A narrow vertical sample inside the scroll track, outside the minimap.
    // Require one unambiguous thumb. An absent or fading thumb is not EOF.
    void scrollbar(int[] strip,int width){
        track=strip.length/width;thumb=-1;
        int[] levels=new int[track],hist=new int[256];
        for(int y=0;y<track;y++){
            int sum=0;
            for(int x=0;x<width;x++)sum+=CodeRows.gray(strip[y*width+x]);
            hist[levels[y]=sum/width]++;
        }
        int middle=track/2,bg=0;
        while(middle>=hist[bg])middle-=hist[bg++];
        int best=0,runner=0,start=0;
        for(int i=0;i<=track;i++){
            if(i<track && Math.abs(levels[i]-bg)>=22)continue;
            int n=i-start;
            if(n>best){runner=best;best=n;thumb=start;}else runner=Math.max(n,runner);
            start=i+1;
        }
        if(best<8 || best>track/2 || runner*2>=best)thumb=-1;
        thumbSize=best;
    }
    @Override boolean reference(int[] tab){
        if(identity==null)identity=tab.clone();
        return OpticalRows.matchesLabel(identity,tab,tagWidth,score->labelScore=score);
    }

    // Signed local edges remove slowly varying glare. Empty margins have no vote.
    // Compare only corresponding positions: never search for a vertical offset.
    static short[] edges(int[] rgb,int w,int h){
        int cols=w/3,rows=h/3;
        short[] out=new short[2*(cols-1)*(rows-1)];
        int[] above=new int[cols];
        for(int y=0,k=0;y<rows;y++){
            int left=0;
            for(int x=0;x<cols;x++){
                int sum=0;
                for(int p=(y*w+x)*3,end=p+3*w;p<end;p+=w)
                    sum+=CodeRows.gray(rgb[p])+CodeRows.gray(rgb[p+1])+CodeRows.gray(rgb[p+2]);
                int v=sum/9;
                if(y>0 && x>0){
                    out[k++]=edge(v-left);
                    out[k++]=edge(v-above[x]);
                }
                above[x]=left=v;
            }
        }
        return out;
    }
    private static short edge(int v){return (short)(v>9?v-9:v< -9?v+9:0);}
    static double similarity(short[] a,short[] b){
        long aa=0,bb=0,ab=0;
        for(int i=0;i<a.length;i++){
            int x=a[i],y=b[i];aa+=x*x;bb+=y*y;ab+=x*y;
        }
        if(Math.min(aa,bb)<Math.max(20000,a.length))return -1;
        return 2.0*ab/(aa+bb);
    }

    @Override int sample(int[] page,int[] tab,long time) throws IOException {
        if(terminal)return 0;
        if(time<=stamp){duplicates++;return 0;}
        if(identity==null || !reference(tab))return stop("paused","tab_changed");
        frames++;
        if(frames==1){
            stamp=time;phase="capturing";
            beforeHome=edges(page,book.width,book.line);
            return HOME;
        }
        if(time-stamp<30)return 0;
        stamp=time;
        short[] view=edges(page,book.width,book.line);
        if(candidate==null || similarity(candidate,view)<.95){
            candidate=view;lastReject="unstable_or_blank_page";return 0;
        }
        double score=previous==null?0:similarity(previous,view);
        // An unchanged early pair can be buffered before the HID event reaches
        // the editor. Only that case needs a grace period, not every flip.
        double motion=previous==null?similarity(beforeHome,view):score;
        if(keyTime>0 && time-keyTime<310 && motion>.95){
            unchangedFrames++;candidate=view;lastReject="waiting_for_motion";return 0;
        }
        beforeHome=null;candidate=null;lastReject="";
        similarity=(int)Math.round(1000*score);
        boolean advanced=thumb>=0 && previousThumb>=0 && thumb>previousThumb+3;
        if(score>=.99 && !advanced){
            same++;
            endHint=thumbMoved && thumb>=0 && previousThumb>=0 && Math.abs(thumb-previousThumb)<=2 &&
                track-thumb-thumbSize<=thumbSize+5;
            if(same>=2 || endHint)return stop("partial","unchanged_after_pagedown");
        }else{
            same=0;
            thumbMoved|=advanced;
            previousThumb=thumb;
            save(page,time);
            if(onAppend!=null)onAppend.run();
            previous=view;
            if(kept>=limit)return stop("partial","page_limit");
        }
        scrolls++;
        return NEXT;
    }
    @Override int stop(String state,String why) throws IOException {
        pixels=null;candidate=previous=beforeHome=null;
        if(writer!=null)writer.shutdown();
        drain();
        return super.stop(state,why);
    }
    @Override void failed(){
        pixels=null;candidate=previous=beforeHome=null;
        if(writer!=null)writer.shutdown();
        try{drain();}catch(IOException ignored){ /* Abort the open tile below. */ }
        super.failed();
    }
}
