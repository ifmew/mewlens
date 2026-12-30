package cn.fieldlens.mobile;

/** Distinct TextureView updates delivered during the last two seconds. Not encoder FPS. */
final class FinderRate {
    private final long[] times=new long[256];
    private int count,head;
    private long stamp;
    void reset(){head=count=0;stamp=0;}
    private void trim(long now){
        while(count>0 && now-times[head]>2000){
            head=(head+1)%times.length;count--;
        }
    }
    void frame(long textureNs,long now){
        if(textureNs<=0 || textureNs==stamp)return;
        if(textureNs<stamp)reset();
        stamp=textureNs;
        trim(now);
        if(count==times.length){head=(head+1)%times.length;count--;}
        times[(head+count++)%times.length]=now;
    }
    double fps(long now){
        trim(now);
        if(count<2)return 0;
        long last=times[(head+count-1)%times.length],span=last-times[head];
        if(now-last>400 || span<500)return 0;
        return Math.round((count-1)*10000.0/span)/10.0;
    }
}
