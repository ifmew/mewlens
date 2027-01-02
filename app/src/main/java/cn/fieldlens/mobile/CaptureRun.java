package cn.fieldlens.mobile;

import java.io.IOException;

/** Local, bounded step controller. A returned wheel tick is a single reservation, never a queue.
 * All methods run on the same worker. A pause seals the verified prefix before it is published. */
class CaptureRun {
    final CodeRows rows;
    final CaptureBook book;
    final int overlap,maxRetries,hz;
    private CodeRows.Page accepted,candidate;
    private final int[][] pool=new int[3][];
    private int[] identity;
    private int lastTicks,attempts,candidateFrame,repairFirst;
    private double perTick;
    private int observedStep,observations,hintedStep;
    private CodeRows hintedFont;
    boolean reusedStep;
    boolean proofUsed;
    long proofStamp;
    Runnable onAppend;
    private long lastTime;
    int frames, rejected,duplicates,scrolls,repairs,resumes,corrected;
    String phase="calibrating",reason="",lastReject="";
    boolean terminal,realigning;
    // A whole-page capture has no line recognizer or wheel calibration.
    CaptureRun(CaptureBook book){
        this.book=book;rows=null;overlap=maxRetries=0;hz=10;
    }
    CaptureRun(CodeRows rows,CaptureBook book,int overlap,int retries,int hz){
        if(overlap<2 || overlap>rows.rows/2 || retries<0 || retries>2 ||
                !(hz==5 || hz==10 || hz==15 || hz==20 || hz==30))
            throw new IllegalArgumentException("请检查重叠行数、补拍次数和更新频率");
        this.rows=rows;this.book=book;this.overlap=overlap;maxRetries=retries;this.hz=hz;
    }
    // A hint carries neither the previous image nor authorization. Learn only from
    // unclamped, integer displacements in a clean, independently verified run.
    void suggest(CaptureRun previous){
        if("complete".equals(previous.phase) && previous.observations>=2 && previous.observedStep>0 &&
                previous.repairs==0 && previous.resumes==0 && previous.overlap==overlap){
            hintedStep=previous.observedStep;
            hintedFont=previous.rows;
        }
    }
    int[] buffer(){
        for(int i=0;i<pool.length;i++){
            int[] p=pool[i];
            if(p==null)return pool[i]=new int[rows.width*rows.height];
            if((accepted==null || accepted.pixels!=p) && (candidate==null || candidate.pixels!=p))return p;
        }
        throw new AssertionError();
    }
    // A tightly cropped active tab must contain contrast. Correlate against the confirmed
    // reference, not the previous tab (a slowly drifting view must not update the baseline).
    static boolean sameTab(int[] a,int[] b){
        if(a.length!=b.length || a.length==0)return false;
        long aa=0,bb=0,ab=0,x=0,y=0;
        for(int i=0;i<a.length;i++){
            int u=gray(a[i]),v=gray(b[i]);
            if(Math.abs(u-v)>84)return false;
            aa+=u*u;bb+=v*v;ab+=u*v;x+=u;y+=v;
        }
        double va=aa-(double)x*x/a.length,vb=bb-(double)y*y/a.length;
        return va>80L*a.length && vb>80L*a.length && Math.abs(x-y)<24L*a.length &&
                ab-(double)x*y/a.length>.88*Math.sqrt(va*vb);
    }
    private static int gray(int c){return CodeRows.gray(c);}
    boolean reference(int[] tab){
        if(identity==null)identity=tab.clone();
        return rows.matchesLabel(identity,tab);
    }
    // A recent, independently exposed reference is evidence only. Never commit its
    // JPEG pixels, let it teach the live font, or reuse it after a retry.
    void prime(int[] pixels,long stamp){
        if(stamp<=0 || frames!=0 || terminal || accepted!=null || candidate!=null || resumes!=0)return;
        try{
            candidate=rows.untrained().inspect(pixels,stamp,true);
            candidateFrame=0;proofStamp=stamp;lastTime=stamp;
        }catch(CodeRows.Reject ignored){ /* No clear reference. Require two live frames. */ }
    }
    // The caller owns the clock. A stale or repeated timestamp can never satisfy stability.
    int sample(int[] pixels,int[] tab,long timestamp) throws IOException {
        if(terminal)return 0;
        if(timestamp<=lastTime){duplicates++;return 0;}
        lastTime=timestamp;frames++;
        if(identity==null || !rows.matchesLabel(identity,tab))return stop("paused","tab_changed");
        CodeRows.Page page;
        try{
            page=rows.inspect(pixels,timestamp,accepted==null);
        }catch(CodeRows.Reject e){
            candidate=null;rejected++;lastReject=e.getMessage();return 0;
        }
        if(accepted!=null && !realigning && (page.last()<=book.covered && lastTicks<=0 ||
                lastTicks>0 && page.first==repairFirst)){
            candidate=null;duplicates++;lastReject="no_progress";return 0;
        }
        boolean proof=candidate!=null && candidateFrame==0;
        if(proof && (timestamp-proofStamp>500 || page.top!=candidate.top)){
            candidate=null;proof=false;
        }
        if(candidate==null || candidate.first!=page.first || candidate.count!=page.count ||
                !rows.agrees(candidate,page,page.first,page.last())){
            if(proof)return stop("paused","reference_changed");
            candidate=page;candidateFrame=frames;lastReject="unstable";return 0;
        }
        int sourceFrame=frames;
        if(proof)proofUsed=true;
        else if(candidate.quality>page.quality){page=candidate;sourceFrame=candidateFrame;}
        candidate=null;
        double multiTickRate=0;
        if(accepted!=null){
            int common=book.covered-page.first+1;
            if(page.first<accepted.first || page.last()<book.covered)
                return stop("paused","backward_or_wrong_file");
            if(common<overlap){
                // Correct an observed overshoot only. Two matching pages and absolute
                // numbers are required. No blind repeat when the screen did not change.
                if(attempts>=maxRetries || realigning || lastTicks==0 || page.first-accepted.first>rows.rows*2 ||
                        lastTicks>0 && page.first>=repairFirst)
                    return stop("partial","insufficient_overlap");
                double moved=lastTicks<0?(page.first-accepted.first)/(double)-lastTicks:(repairFirst-page.first)/(double)lastTicks;
                int up=Math.max(1,(int)Math.ceil((overlap-common+1)/moved));
                repairFirst=page.first;attempts++;repairs++;phase="repairing";
                return wheel(Math.min(Math.abs(lastTicks),up));
            }
            if(!rows.agrees(accepted,page,page.first,book.covered))
                return stop("paused","overlap_changed");
            if(page.last()==book.covered){
                if(!realigning)return stop("paused","no_progress");
                realigning=false;
                return advance(0);
            }
            if(!realigning && lastTicks<0){
                double measured=(page.first-accepted.first)/(double)-lastTicks;
                if(lastTicks<-1 && attempts==0)multiTickRate=measured;
                if(rows.expected>page.last()){
                    if(measured!=(int)measured || observations!=0 && measured!=observedStep)observedStep=-1;
                    else observedStep=(int)measured;
                    observations++;
                }
                if(measured>0)perTick=perTick==0?measured:perTick*.6+measured*.4;
            }
        }
        if(attempts>0)corrected++;
        attempts=0;realigning=false;lastReject="";
        book.append(page,sourceFrame);
        if(onAppend!=null)onAppend.run();
        if(accepted==null && hintedFont!=null){
            if(rows.expected>book.covered && rows.matchesFont(hintedFont) && 2*hintedStep<=rows.rows-overlap){
                perTick=hintedStep;reusedStep=true;
            }
            hintedFont=null;
        }
        accepted=page;
        if(rows.expected>0 && book.covered==rows.expected)return stop("complete","");
        if(page.count<(rows.height-page.top)/rows.line)return stop("partial","confirm_end");
        return advance(multiTickRate);
    }
    private int advance(double multiTickRate){
        phase="capturing";
        int step=perTick<=0?1:Math.max(1,(int)Math.floor((rows.rows-overlap)/perTick));
        // Editors with scroll-beyond-last-line can move most of the last
        // screen off the top. Keep the overlap when only a few rows remain.
        if(rows.expected>book.covered && perTick>0){
            // A one-tick probe can round up by a row. A longer observed
            // move can avoid a second short EOF scroll, but cannot increase
            // the normal overlap-limited step or train a cross-file hint.
            int remaining=rows.expected-book.covered;
            int cap=(int)Math.ceil(remaining/perTick);
            // Fractional discrepancies below one visible row are within
            // the rounding error of the two measured viewport positions.
            if(multiTickRate>0 && remaining-cap*multiTickRate>=1)
                cap=(int)Math.ceil(remaining/multiTickRate);
            step=Math.min(step,cap);
        }
        return wheel(-Math.min(16,step));
    }
    private int wheel(int ticks){
        lastTicks=ticks;scrolls++;
        return ticks;
    }
    int stop(String state,String why) throws IOException {
        if(terminal)return 0;
        phase="verifying";
        book.seal();
        terminal=true;phase=state;reason=why;
        candidate=null;hintedFont=null;
        if("complete".equals(phase) || "failed".equals(phase))accepted=null;
        for(int i=0;i<pool.length;i++)if(accepted==null || pool[i]!=accepted.pixels)pool[i]=null;
        return 0;
    }
    // A locally mismatched label on the very first frame can be caused
    // by lens breathing. A focus hint never changes the verdict or resumes.
    boolean labelFocusNeeded(){
        return terminal && "paused".equals(phase) && "tab_changed".equals(reason) &&
            frames==1 && scrolls==0 && resumes==0 && book.covered==0 &&
            rows instanceof OpticalRows && ((OpticalRows)rows).labelScore>=88;
    }
    void failed(){
        book.abort();phase="failed";reason="storage_or_processing_error";terminal=true;
        candidate=accepted=null;
        for(int i=0;i<pool.length;i++)pool[i]=null;
    }
    void resume(int start){
        if(!terminal || "complete".equals(phase) || "failed".equals(phase) || start!=book.covered+1)
            throw new IllegalArgumentException("只能从已核对范围后的首个缺口恢复");
        terminal=false;realigning=accepted!=null;
        phase="calibrating";reason=lastReject="";candidate=null;lastTicks=0;
        attempts=0;resumes++;
    }
}
