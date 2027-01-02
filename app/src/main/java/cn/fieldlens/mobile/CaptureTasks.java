package cn.fieldlens.mobile;

import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import org.json.*;
import static cn.fieldlens.mobile.AgentVoice.require;
import static cn.fieldlens.mobile.AgentVoice.result;

/** One foreground task. All admission, cancellation, camera copies and HID dispatch run on main.
 * No next wheel event exists until the worker has committed a pair of matching fresh frames. */
final class CaptureTasks {
    interface Host {
        String guard();
        long previewTime();
        Bitmap finderBuffer();
        boolean copy(Bitmap raw,Matrix transform);
        void scroll(int ticks,Consumer<Boolean> done);
        default void pageKey(boolean home,Consumer<Boolean> done){done.accept(false);}
        void focusLabel(int x,int y);
        void changed();
    }
    static final class Reference {
        final String peer,guard;
        final long at,id,exposure;
        final boolean action;
        final byte[] jpeg;
        Reference(String peer,JSONObject meta,byte[] jpeg){
            this(peer,meta,jpeg,false);
        }
        Reference(String peer,JSONObject meta,byte[] jpeg,boolean action){
            this.action=action;
            this.peer=peer;this.jpeg=jpeg;guard=meta.optString("input_guard");
            id=meta.optLong("frame_id");at=SystemClock.elapsedRealtime();
            exposure=full(meta) && "sensor".equals(meta.optString("clock"))?meta.optLong("time_ms"):0;
        }
        private static boolean full(JSONObject m){
            return m.optInt("width")==1920 && m.optInt("height")==1080 && !m.has("roi") &&
                "normal".equals(m.optString("tier")) && !m.optBoolean("intervened") &&
                m.optDouble("zoom")==m.optDouble("preview_zoom");
        }
        static boolean actionFrame(JSONObject m,ActionLog.Event action){
            JSONObject input=m.optJSONObject("input");
            return full(m) && action!=null && m.optLong("time_ms")>action.at && m.optLong("action_id")==action.id &&
                m.optLong("seq")==action.seq && input!=null && "sent".equals(input.optString("state")) &&
                input.optLong("seq")==action.seq && "agent".equals(input.optString("source")) &&
                input.optInt("buttons",-1)==0 && !m.optString("input_guard").isEmpty();
        }
    }
    private final File root;
    private final Host host;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Executor worker;
    private final LinkedHashMap<String,Job> jobs=new LinkedHashMap<>();
    private final Set<String> requests=new HashSet<>();
    private Job active;
    CaptureTasks(File cache,Host host,Executor worker){
        root=new File(cache,"capture");this.host=host;this.worker=worker;
        worker.execute(()->{
            File[] dirs=root.listFiles();
            if(dirs!=null)for(File dir:dirs)remove(dir);
        });
    }
    private static void remove(File dir){
        File[] tiles=dir.listFiles();
        if(tiles!=null)for(File tile:tiles)if(tile.getName().matches("lines-[0-9]+\\.png"))tile.delete();
        dir.delete();
    }
    boolean busy(){return active!=null;}
    boolean sending(){return active!=null && !active.stopping;}
    String label(){
        if(active!=null && active.run instanceof PageScan)
            return active.spec.file+"  ·  已采 "+active.status.optInt("captured_pages")+" 页，待核对";
        return active==null?"":active.spec.file+"  ·  已采 "+active.status.optInt("covered_lines")+" 行";
    }
    void pause(String reason){if(active!=null)active.halt("paused",reason);}
    void cancel(){if(active!=null)active.halt("cancelled","cancelled");}
    void destroy(){
        pause("closed");
        for(Job job:jobs.values())worker.execute(()->remove(job.run.book.dir));
        jobs.clear();requests.clear();
    }
    private static String fingerprint(JSONObject args){
        TreeMap<String,String> map=new TreeMap<>();
        for(Iterator<String> it=args.keys();it.hasNext();){
            String key=it.next();
            map.put(key,String.valueOf(args.opt(key)));
        }
        return new JSONObject(map).toString();
    }
    private void authorize(JSONObject a,String peer,Reference ref){
        require(!busy(),"已有文件任务，请先查看进度或取消");
        String token=host.guard();
        require(token!=null,"需要前台共享、空闲的原生横向 1080p 后摄及已连接的键鼠");
        require(ref!=null && (!ref.action || a.optBoolean("reuse_reference",false)) &&
                peer.equals(ref.peer) && ref.id==a.optLong("frame_id") &&
                token.equals(a.opt("input_guard")) && token.equals(ref.guard) &&
                SystemClock.elapsedRealtime()-ref.at<=120000,"请重新用 take_photo 拍摄普通全图并核对焦点、文件和行号");
    }
    void call(Object session,String peer,String name,JSONObject a,Reference ref,CompletableFuture<JSONObject> reply){
        CaptureTools.validate(name,a);
        if(name.equals("capture_file")){
            CaptureTools.Spec spec=new CaptureTools.Spec(a);
            String key=peer+"\n"+spec.request;
            for(Job old:jobs.values())if(old.key.equals(key)){
                require(old.owner==session && old.signature.equals(fingerprint(a)),"request_id 已绑定其他请求或共享");
                reply.complete(old.status);return;
            }
            require(!requests.contains(key),"request_id 已过期，禁止自动重复采集");
            authorize(a,peer,ref);
            Job job=new Job(spec,session,peer,key,fingerprint(a));
            Job previous=jobs.get(spec.stepFrom);
            if(previous!=null && previous.owner==session && previous.peer.equals(peer) && previous.finished &&
                    SystemClock.elapsedRealtime()-previous.finishedAt<=120000 && spec.sameView(previous.spec))
                job.run.suggest(previous.run);
            // Bounded private cache. Older request IDs remain reserved for duplicate suppression.
            if(jobs.size()>=4){
                Job first=jobs.remove(jobs.keySet().iterator().next());
                worker.execute(()->remove(first.run.book.dir));
            }
            jobs.put(job.id,job);requests.add(key);
            job.begin(ref,0);reply.complete(job.status);return;
        }
        Job job=jobs.get(a.optString("job_id"));
        boolean retry=name.equals("capture_retry");
        require(job!=null && job.peer.equals(peer) && (job.owner==session || retry),"本次共享没有该任务");
        if(retry){
            require(job.spec.maxPages==0,"整页模式不按行续采，请核对缺口后另行补拍");
            require(job.spec.matches(a),"文件、项目或版本不一致");
            authorize(a,peer,ref);
            int first=a.optInt("start_line");
            require(job.finished && job.canResume() && job.run.book.sealed+1==first,
                "请用 capture_status 查询 retry_start_line，仅可从该行续采");
            job.owner=session;job.begin(ref,first);
        }else if(name.equals("capture_cancel") && job==active){
            job.halt("cancelled","cancelled");
            reply.complete(result("job_id",job.id,"phase","verifying","stop_requested",true,
                "finished",false,"next_tool","capture_status"));return;
        }
        else if(name.equals("capture_result")){
            require(job.finished,"任务仍在运行，请查询 capture_status");
            reply.complete(job.report);return;
        }else if(name.equals("capture_range")){
            require(job.finished,"请用 capture_status 等待 finished=true 后再读取");
            boolean pages=job.spec.maxPages>0;
            require(a.has("start_page")==pages && a.has("end_page")==pages &&
                a.has("start_line")!=pages && a.has("end_line")!=pages,
                pages?"请使用 start_page 和 end_page":"请使用 start_line 和 end_line");
            int from=a.optInt(pages?"start_page":"start_line"),to=a.optInt(pages?"end_page":"end_line");
            int bits=a.optInt("text_bits",pages?CaptureTools.PAGE_BITS:0);
            require(from<=to && to<=job.run.book.sealed && to-from+1<=job.spec.rangeLimit(),
                "请按升序取图，已封存 "+job.run.book.sealed+(pages?" 页":" 行")+"，单次最多 "+job.spec.rangeLimit()+(pages?" 页":" 行"));
            worker.execute(()->{
                if(reply.isDone())return;
                try{reply.complete(CaptureImages.range(job.id,job.run.book,from,to,bits));}
                catch(IOException|RuntimeException|OutOfMemoryError e){reply.complete(result("error","图块读取失败"));}
            });
            return;
        }
        reply.complete(job.status);
    }

    private final class Job {
        final String id=UUID.randomUUID().toString(),peer,key,signature;
        final CaptureTools.Spec spec;
        final CaptureRun run;
        final Matrix transform=new Matrix();
        Object owner;
        JSONObject status,report;
        boolean finished,stopping;
        private String token;
        private Bitmap raw;
        private CaptureImages images;
        private long started,priorMs,deadline,after,lastFrame,lastWheel;
        private long firstPage=-1,lastPage=-1,finishedAt;
        private final Runnable poll=this::poll;
        private Runnable scheduledWheel;
        private int generation;
        private final Runnable timeout=()->halt("paused","input_timeout");
        Job(CaptureTools.Spec spec,Object session,String peer,String key,String signature){
            this.spec=spec;this.peer=peer;this.key=key;this.signature=signature;owner=session;
            if(spec.maxPages>0){
                PageScan scan=new PageScan(new File(root,id),spec.width,spec.height,
                    spec.maxPages,spec.tab[2]-spec.tab[0]);
                scan.pipeline();run=scan;
            }
            else run=new CaptureRun(spec.layout,new CaptureBook(new File(root,id),spec.width,spec.layout.line),spec.overlap,spec.retries,spec.hz);
            run.onAppend=()->{
                lastPage=priorMs+now()-started;
                if(firstPage<0)firstPage=lastPage;
            };
        }
        private long now(){return SystemClock.elapsedRealtime();}
        boolean canResume(){
            return spec.maxPages==0 && run.terminal && Arrays.asList("paused","partial","cancelled").contains(run.phase);
        }
        JSONObject snapshot(){
            JSONObject data=progress();
            // Terminal snapshots are only published after sealing. Never suggest sending input automatically.
            try{
                data.put("finished",run.terminal);
                if(!run.terminal)data.put("next_tool","capture_status");
                else if(run.book.sealed>0)data.put("next_tool","capture_range");
                if(canResume())data.put("retry_start_line",run.book.sealed+1);
            }catch(JSONException e){throw new IllegalStateException(e);}
            return data;
        }
        JSONObject progress(){
            long elapsed=priorMs+now()-started;
            if(run instanceof PageScan){
                PageScan scan=(PageScan)run;
                return result("job_id",id,"request_id",spec.request,"expected_file",spec.file,
                    "project",spec.project,"revision",spec.revision,"phase",run.phase,"reason",run.reason,
                    "mode","page_down","default_text_bits",CaptureTools.PAGE_BITS,"captured_pages",run.book.sealed,"max_pages",spec.maxPages,
                    "max_range_pages",spec.rangeLimit(),"elapsed_ms",elapsed,"sampled_frames",run.frames,
                    "page_down_requests",run.scrolls,"unchanged_count",scan.same,"similarity_per_mille",scan.similarity,
                    "scrollbar_end_hint",scan.endHint,"early_unchanged_frames",scan.unchangedFrames,
                    "possible_end","unchanged_after_pagedown".equals(run.reason),"verified_text",false,
                    "label_correlation_pct",scan.labelScore,"last_reject",run.lastReject);
            }
            int covered=run.book.covered,total=spec.layout.expected;
            JSONArray gaps=new JSONArray();
            if(covered<total || total==0)gaps.put(result("first",covered+1,"last",total==0?JSONObject.NULL:total));
            JSONObject status=result("job_id",id,"request_id",spec.request,"expected_file",spec.file,
                "project",spec.project,"revision",spec.revision,"phase",run.phase,"reason",run.reason,
                "mode","adaptive_step","default_text_bits",0,
                "covered_lines",covered,"coverage",covered==0?new JSONArray():new JSONArray().put(CaptureTools.array(1,covered)),
                "expected_lines",total==0?JSONObject.NULL:total,"gaps",gaps,
                "effective_frames",run.book.spans.size(),"sampled_frames",run.frames,"rejected_frames",run.rejected,
                "duplicates",run.duplicates,"scroll_requests",run.scrolls,"repairs",run.repairs,"repaired_pages",run.corrected,
                "resumes",run.resumes,"elapsed_ms",elapsed,"elapsed_estimate_remaining_ms",
                covered==0 || total==0?JSONObject.NULL:elapsed*(total-covered)/covered,
                "first_page_ms",firstPage<0?JSONObject.NULL:firstPage,"last_page_ms",lastPage<0?JSONObject.NULL:lastPage,
                "reused_step",run.reusedStep,"overlap_lines",spec.overlap,
                "reference_confirmed",run.proofUsed,"reference_time_ms",run.proofUsed?run.proofStamp:JSONObject.NULL,
                "max_range_lines",spec.rangeLimit(),"target_hz",spec.hz,
                "source","finder_1080p","verified_text",false,"last_reject",run.lastReject);
            if(run.rows instanceof OpticalRows){
                OpticalRows optical=(OpticalRows)run.rows;
                try{
                    status.put("optical",true).put("gutter_row",optical.rejectRow)
                        .put("label_correlation_pct",optical.labelScore).put("body_row",optical.bodyRow)
                        .put("source_coordinates","normalized_editor");
                }catch(JSONException e){throw new IllegalStateException(e);}
            }
            return status;
        }
        void begin(Reference ref,int first){
            generation++;
            started=now();token=ref.guard;active=this;stopping=finished=false;
            if(first>0)run.resume(first);
            status=snapshot();host.changed();
            worker.execute(()->{
                try{
                    images=new CaptureImages(spec);
                    long proof=first==0 && spec.reuseReference && ref.exposure>0 &&
                        ref.exposure<=started && started-ref.exposure<=400?ref.exposure:0;
                    if(!images.confirm(run,ref.jpeg,proof)){main.post(()->halt("paused","check_identity_roi"));return;}
                    raw=host.finderBuffer();
                    main.post(()->waitForFrame(now()));
                }catch(RuntimeException|OutOfMemoryError e){main.post(()->halt("failed","camera_buffer"));}
            });
        }
        boolean current(){return active==this && !stopping;}
        boolean allowed(){
            if(!current())return false;
            if(!token.equals(host.guard())){halt("paused","intervened");return false;}
            return true;
        }
        void waitForFrame(long time){
            if(!current())return;
            after=time;deadline=time+2200;
            main.post(poll);
        }
        void poll(){
            if(!allowed())return;
            if(now()>deadline){
                halt("partial",status.optString("last_reject","").isEmpty()?"no_fresh_frame":status.optString("last_reject"));return;
            }
            long stamp=host.previewTime();
            if(stamp<=after || stamp<=lastFrame || now()-stamp>400){
                main.postDelayed(poll,spec.hz>=15?4:12);return;
            }
            lastFrame=stamp;
            try{
                raw.eraseColor(0);
                if(!host.copy(raw,transform)){halt("paused","finder_unavailable");return;}
            }catch(RuntimeException|OutOfMemoryError e){halt("paused","finder_unavailable");return;}
            worker.execute(()->{
                try{
                    int wheel=images.observe(run,raw,transform,stamp);
                    JSONObject progress=snapshot();
                    boolean done=run.terminal;
                    main.post(()->{
                        if(!current())return;
                        if(done){halt(run.phase,run.reason);return;}
                        status=progress;
                        // Check the preview clock now. A sample still needs a newer exposure.
                        if(wheel==0){main.post(poll);return;}
                        host.changed();
                        scheduledWheel=()->send(wheel);
                        main.postDelayed(scheduledWheel,Math.max(0,lastWheel+(1000+spec.hz-1)/spec.hz-now()));
                    });
                }catch(IOException|RuntimeException|OutOfMemoryError e){
                    run.failed();main.post(()->halt("failed","storage_or_processing_error"));
                }
            });
        }
        void send(int ticks){
            if(!allowed())return;
            if(now()-lastFrame>500){halt("paused","stale_view");return;}
            lastWheel=now();
            int sent=generation;
            main.postDelayed(timeout,2000);
            Consumer<Boolean> done=ok->{
                if(sent!=generation)return;
                main.removeCallbacks(timeout);
                if(!current())return;
                token=host.guard();
                if(!ok || token==null){halt("paused","interrupted");return;}
                long at=now();
                if(run instanceof PageScan)((PageScan)run).afterKey(at);
                waitForFrame(at+8);
            };
            if(run instanceof PageScan)host.pageKey(ticks==PageScan.HOME,done);
            else host.scroll(ticks,done);
        }
        void halt(String state,String why){
            if(!current())return;
            stopping=true;
            if(scheduledWheel!=null)main.removeCallbacks(scheduledWheel);
            main.removeCallbacks(poll);main.removeCallbacks(timeout);
            worker.execute(()->{
                try{run.stop(state,why);}
                catch(IOException|RuntimeException|OutOfMemoryError e){run.failed();}
                if(raw!=null){raw.recycle();raw=null;}
                if(images!=null){images.release();images=null;}
                JSONObject output;
                try{
                    output=CaptureImages.manifest(run,spec,snapshot());
                    output.put("elapsed_ms",priorMs+now()-started);
                }
                catch(JSONException e){output=result("error","无法生成清单");}
                JSONObject summary=snapshot();
                JSONObject manifest=output;
                main.post(()->{
                    if(active!=this)return;
                    status=summary;report=manifest;finishedAt=now();finished=true;active=null;
                    priorMs=summary.optLong("elapsed_ms");
                    if(run.labelFocusNeeded() && token.equals(host.guard())){
                        int[] a=spec.tab;
                        host.focusLabel(a[0]+(a[2]-a[0])/4,(a[1]+a[3])/2);
                    }
                    host.changed();
                });
            });
        }
    }
}
