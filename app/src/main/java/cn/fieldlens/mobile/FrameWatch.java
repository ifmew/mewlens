package cn.fieldlens.mobile;

/** Compare real preview samples, not repeated reads of the same texture. */
final class FrameWatch {
    static final int WIDTH=640,HEIGHT=360;
    private final byte[] before=new byte[WIDTH*HEIGHT], previous=new byte[WIDTH*HEIGHT];
    private long start,last,quietSince;
    private int frames,delta;
    private boolean settled,expectMotion;
    private long earliest;
    enum Tier { PREVIEW, NORMAL, HD }
    static Tier tier(InputGesture gesture,boolean stable){
        if(gesture.keyboard())return gesture.steps.get(0).character!=0?Tier.HD:Tier.NORMAL;
        for(InputGesture.Step step:gesture.steps){
            if(step.buttons!=0)return Tier.NORMAL;
            if(step.wheel!=0)return stable?Tier.NORMAL:Tier.PREVIEW;
        }
        return Tier.PREVIEW;
    }
    boolean fresh(Tier tier,long sent){
        if(tier==Tier.PREVIEW)return frames>0 && last-sent>=45 &&
            (delta>=4 || last-sent>=Math.max(100,earliest));
        return tier==Tier.NORMAL && frames>=2 && last-sent>=135 && delta>=4;
    }

    void start(int[] pixels,long time,boolean expectMotion){
        start(pixels,time,expectMotion,0);
    }
    // The HID write may complete before a sleeping receiver displays the final stroke.
    static long minimumDelay(InputGesture gesture,boolean idle){
        if(gesture.steps.get(0).character!=0)return idle?520:280;
        if(gesture.keyboard())return idle?550:210;
        return idle?520:120;
    }
    void start(int[] pixels,long time,boolean expectMotion,long earliest){
        this.earliest=earliest;
        this.expectMotion=expectMotion;
        for(int i=0;i<before.length;i++)before[i]=previous[i]=luma(pixels[i]);
        start=last=time;frames=delta=0;quietSince=0;settled=false;
    }
    private static byte luma(int c){return (byte)(((c>>16&255)+2*(c>>8&255)+(c&255))/4);}
    boolean sample(int[] pixels,long time,long sent){
        if(time<=last || time<=sent)return false;
        last=time;
        int moving=0,strong=0,lighter=0,darker=0;
        delta=0;
        for(int i=0;i<previous.length;i++){
            byte value=luma(pixels[i]);
            int difference=Math.abs((value&255)-(previous[i]&255));
            if(difference>=36)moving++;
            if(difference>=66)strong++;
            int change=(value&255)-(before[i]&255);
            if(Math.abs(change)>=66)delta++;
            if(expectMotion){
                if(change>=18)lighter++;
                if(change<=-18)darker++;
            }
            previous[i]=value;
        }
        // On a white page the faint arrow leaves a light footprint at its old
        // position and a darker one at its new position. Reject global flicker.
        if(delta<4 && lighter>=3 && darker>=3 && lighter+darker<=128)delta=lighter+darker;
        frames++;
        // A small pointer can cover just four samples. Wait past a double-image transition.
        if(quietSince==0 || moving>previous.length/500 || strong>=4)quietSince=time;
        settled=frames>=3 && time-quietSince>=85 && time-sent>=Math.max(150,earliest) && (!expectMotion || delta>=4);
        return settled;
    }
    String result(long wait){
        return "{\"settled\":"+settled+",\"samples\":"+frames+",\"wait_ms\":"+wait+
            ",\"before_ms\":"+start+",\"sample_ms\":"+last+
            ",\"changed_pixels\":"+delta+",\"change_detected\":"+(frames>0?Boolean.toString(delta>=4):"null")+"}";
    }
}
