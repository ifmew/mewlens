package cn.fieldlens.mobile;

import android.app.Instrumentation;
import android.graphics.*;
import android.os.*;
import android.util.Base64;
import java.io.*;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.function.Consumer;
import org.json.*;
import static cn.fieldlens.mobile.AgentVoice.result;

/** Runs the release classes on Android. Only the camera, HID and screen are simulated. */
public class CaptureInstrument extends Instrumentation implements CaptureTasks.Host {
    private static final int W=1664,H=30;
    private final Object session=new Object();
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Paint text=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Handler ui=new Handler(Looper.getMainLooper());
    CaptureTasks tasks;
    CaptureTasks.Reference ref;
    File root;
    int frameId=1;
    private volatile int offset,events;
    private int repeats;
    private boolean wire;
    private boolean stalled;
    private int pauseAfter;
    private long clock;
    @Override public void onCreate(Bundle args){
        super.onCreate(args);
        repeats=Integer.parseInt(args.getString("runs","1"));
        wire="1".equals(args.getString("wire","0"));
        start();
    }
    private static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    @Override public String guard(){return "test/"+events;}
    @Override public Bitmap finderBuffer(){return Bitmap.createBitmap(1920,1080,Bitmap.Config.ARGB_8888);}
    @Override public long previewTime(){
        long time=SystemClock.elapsedRealtime();
        return clock=time-clock>=32?time:clock;
    }
    void draw(Canvas c,int start,int n,int dx,int dy){
        int pitch=Math.round(text.measureText("1"));
        for(int i=0;i<n;i++){
            int line=start+i,y=dy+H*i+21;
            String number=""+line;
            text.setColor(0xff9faebc);
            for(int j=0;j<number.length();j++)
                c.drawText(number,j,j+1,dx+75-(number.length()-j)*pitch,y,text);
            text.setColor(0xffdbe4ee);
            if(line%41>2 || line==1)c.drawText(line==1?"final class CaptureExample {":line==1000?"}":
                "    static boolean item_"+line+"(int n) { return n != 0 && n == "+line+"; }  // 检查 0.07，'_'",dx+96,y,text);
        }
    }
    @Override public boolean copy(Bitmap raw,Matrix transform){
        raw.eraseColor(0xff202329);transform.reset();
        Canvas c=new Canvas(raw);
        text.setColor(0xffffffff);c.drawText("CaptureExample.java",134,57,text);
        draw(c,1+offset,30,128,90);return true;
    }
    @Override public void scroll(int ticks,Consumer<Boolean> done){
        events++;
        if(!stalled)offset=Math.max(0,Math.min(970,offset-3*ticks));
        if(events==pauseAfter)tasks.pause("focus_lost");
        ui.postDelayed(()->done.accept(true),12);
    }
    @Override public void pageKey(boolean home,Consumer<Boolean> done){
        events++;
        offset=home?0:Math.min(offset+28,56);
        ui.postDelayed(()->done.accept(true),12);
    }
    JSONObject pageConfig(String request) throws Exception {
        JSONObject a=config(request,10);
        for(String k:new String[]{"rows","gutter_width","expected_lines","target_hz"})a.remove(k);
        return a;
    }
    void wholePages() throws Exception {
        offset=112;events=0;reference();
        JSONObject a=pageConfig("pages");
        check(new CaptureTools.Spec(a).maxPages==64,"page default without page-only arguments");
        check(new CaptureTools.Spec(new JSONObject(a.toString()).put("mode","page_down").put("max_pages",6)).maxPages==6,
            "explicit page limit");
        check(call("capture_file",config("mixed",10).put("mode","page_down")).has("error"),"reject mixed modes");
        check(call("capture_file",new JSONObject(a.toString()).put("mode","adaptive_step")).has("error"),"require row geometry");
        JSONObject started=call("capture_file",a);
        String id=started.getString("job_id");
        check(!started.getBoolean("finished") && "capture_status".equals(started.getString("next_tool")),"start guidance");
        check(call("capture_range",result("job_id",id,"start_page",1,"end_page",1)).has("error"),"wait for sealing");
        JSONObject report=waitDone(id);
        check(report.getBoolean("finished") && "capture_range".equals(report.getString("next_tool")) &&
            !report.has("retry_start_line") && !report.getBoolean("verified_text"),"partial pages require review");
        check(call("capture_retry",result("job_id",id,"start_line",1,"expected_file","CaptureExample.java","revision","test",
            "frame_id",1,"input_guard",guard(),"confirmed_view",true)).has("error"),"cannot retry whole pages");
        check("page_down".equals(report.getString("mode")) && report.getInt("default_text_bits")==2,"default page/gray");
        check(report.getBoolean("possible_end") && report.getString("phase").equals("partial") &&
            report.getInt("captured_pages")==3 && events==5 && !report.has("covered_lines"),"page order and stop");
        check(call("capture_range",result("job_id",id,"start_line",1,"end_line",1)).has("error"),"mixed units");
        JSONObject r=call("capture_range",result("job_id",id,"start_page",1,"end_page",2));
        byte[] gray=Base64.decode(r.getString("png"),Base64.DEFAULT);
        check(r.getInt("text_bits")==2 && gray[24]==2 && gray[25]==0,"default 2-bit PNG");
        JSONObject manual=call("capture_range",result("job_id",id,"start_page",1,"end_page",2,"text_bits",2));
        check(r.getString("sha256").equals(manual.getString("sha256")),"explicit 2-bit equals default");
        JSONObject original=call("capture_range",result("job_id",id,"start_page",1,"end_page",1,"text_bits",0));
        byte[] rgb=Base64.decode(original.getString("png"),Base64.DEFAULT);
        check(!original.has("text_bits") && rgb[24]==8 && (rgb[25]==2 || rgb[25]==6),"explicit color");
        check(r.getInt("height")==1800 && r.getInt("page_height")==900 &&
            r.getJSONArray("sources").getJSONObject(1).getInt("page")==2,"whole-page join");
        log("PAGES PASS implicit PageDown, default 2-bit PNG equals explicit, color override, mixed modes rejected");
        offset=events=0;
    }
    @Override public void focusLabel(int x,int y){throw new AssertionError("unexpected focus on synthetic editor");}
    @Override public void changed(){}
    JSONObject call(String name,JSONObject args) throws Exception {
        args.put("device_id","phone");
        CompletableFuture<JSONObject> reply=new CompletableFuture<>();
        runOnMainSync(()->{
            try{tasks.call(session,"local",name,args,ref,reply);}
            catch(IllegalArgumentException e){reply.complete(result("error",e.getMessage()));}
        });
        return reply.get(15,TimeUnit.SECONDS);
    }
    JSONObject config(String request,int hz){
        return result("request_id",request,"expected_file","CaptureExample.java","revision","test","input_guard",guard(),
            "frame_id",1,"confirmed_view",true,"rows",30,"gutter_width",84,"expected_lines",1000,
            "editor",CaptureTools.array(128,90,1792,990),"identity_roi",CaptureTools.array(130,33,390,65),"target_hz",hz);
    }
    JSONObject waitDone(String id) throws Exception {
        long start=SystemClock.elapsedRealtime();
        while(SystemClock.elapsedRealtime()-start<75000){
            JSONObject status=call("capture_status",result("job_id",id));
            check(!status.has("error"),status.toString());
            String phase=status.optString("phase");
            if(!phase.equals("capturing") && !phase.equals("calibrating") && !phase.equals("repairing")){
                JSONObject report=call("capture_result",result("job_id",id));
                if(!report.has("error"))return report;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("timeout");
    }
    void reference(){
        Bitmap photo=Bitmap.createBitmap(1920,1080,Bitmap.Config.ARGB_8888);
        copy(photo,new Matrix());
        ByteArrayOutputStream stream=new ByteArrayOutputStream();
        check(photo.compress(Bitmap.CompressFormat.JPEG,94,stream),"reference JPEG");
        photo.recycle();
        ref=new CaptureTasks.Reference("local",result("input_guard",guard(),"frame_id",frameId),stream.toByteArray());
    }
    void interruption() throws Exception {
        offset=0;events=0;
        reference();
        JSONObject a=config("cancel",10);
        check(call("capture_file",config("bad",10).put("input_guard","stale")).has("error"),"stale");
        check(call("capture_file",config("bad",10).put("confirmed_view",false)).has("error"),"unconfirmed");
        check(call("capture_file",config("bad",10).put("editor",CaptureTools.array(1,2,0,0))).has("error"),"bad roi");
        String id=call("capture_file",a).getString("job_id");
        JSONObject stop=call("capture_cancel",result("job_id",id));
        check(stop.getBoolean("stop_requested") && !stop.getBoolean("finished") &&
            "capture_status".equals(stop.getString("next_tool")),"wait for cancellation");
        JSONObject cancelled=waitDone(id);
        check(cancelled.optString("phase").equals("cancelled") && events==0 && !cancelled.has("next_tool") &&
            cancelled.getInt("retry_start_line")==1,"cancel before first image");
        check(call("capture_cancel",result("job_id",id)).getBoolean("finished") && events==0,"repeat cancel");
        pauseAfter=2;
        id=call("capture_file",config("paused",10)).getString("job_id");
        JSONObject progress=waitDone(id);
        check(progress.optString("phase").equals("paused") && events==2 && progress.optInt("covered_lines")==33,progress.toString());
        reference();
        JSONObject resume=result("job_id",id,"start_line",34,"expected_file","CaptureExample.java","revision","wrong",
            "frame_id",1,"input_guard",guard(),"confirmed_view",true);
        check(call("capture_retry",resume).has("error"),"revision");
        check(progress.getInt("retry_start_line")==34 && progress.getBoolean("finished"),"resume hint");
        JSONObject restarting=call("capture_retry",resume.put("revision","test"));
        check(!restarting.getBoolean("finished") && !restarting.has("retry_start_line") &&
            "capture_status".equals(restarting.getString("next_tool")),"resume");
        JSONObject resumed=waitDone(id);
        check(resumed.getBoolean("finished") && !resumed.has("retry_start_line"),"complete cannot resume");
        check(resumed.optString("phase").equals("complete"),"resume completion "+resumed.optString("phase")+
            " reason="+resumed.optString("reason")+" last="+resumed.optString("last_reject")+
            " covered="+resumed.optInt("covered_lines")+" offset="+offset+" events="+events);
        offset=0;reference();stalled=true;int before=events;
        id=call("capture_file",config("stall",10)).getString("job_id");
        progress=waitDone(id);
        check(progress.getString("phase").equals("partial") && events==before+1,"blind repeat");
        stalled=false;
        log("FAULTS PASS cancel, invalid input, focus, resume, no-motion timeout");
    }
    void test(int trial,int hz) throws Exception {
        offset=0;reference();
        JSONObject a=config("run"+trial,hz);
        long start=SystemClock.elapsedRealtime();
        JSONObject accepted=call("capture_file",a);
        check(!accepted.has("error"),accepted.toString());
        check("adaptive_step".equals(accepted.getString("mode")) && accepted.getInt("default_text_bits")==0,
            "legacy row request keeps original images");
        String id=accepted.getString("job_id");
        check(call("capture_file",a).optString("job_id").equals(id),"idempotency");
        check(call("capture_file",config("run"+trial,hz).put("expected_file","other")).has("error"),"conflict");
        JSONObject report=waitDone(id);
        long wall=SystemClock.elapsedRealtime()-start;
        check(report.getString("phase").equals("complete") && report.getInt("covered_lines")==1000 &&
            report.getJSONArray("gaps").length()==0 && report.getJSONArray("tiles").length()==5,report.toString().substring(0,Math.min(report.toString().length(),650)));
        JSONArray tiles=report.getJSONArray("tiles");
        // Check all five committed files on every run. Also compare actual image pixels against
        // separately rendered rows, including a range straddling the first tile boundary.
        for(int j=0;j<tiles.length();j++){
            JSONObject info=tiles.getJSONObject(j);
            File file=new File(root,"capture/"+id+"/"+info.getString("id"));
            CaptureBook.Tile t=new CaptureBook.Tile(file,info.getInt("first"),info.getInt("last"));
            check(t.sha256.equals(info.getString("sha256")),"checksum");
        }
        if(trial==0){
            check(call("capture_range",result("job_id",id,"start_line",1,"end_line",90)).has("error"),"range size");
            check(call("capture_range",result("job_id",id,"start_line",232,"end_line",250,"text_bits",3)).has("error"),"invalid depth");
            for(int bits:new int[]{1,2,4,8}){
                JSONObject r=call("capture_range",result("job_id",id,"start_line",232,"end_line",250,"text_bits",bits));
                byte[] data=Base64.decode(r.getString("png"),Base64.NO_WRAP);
                check(data[24]==bits && data[25]==0 && r.getInt("text_bits")==bits,"preview depth");
                check(CaptureBook.hex(CaptureBook.digest().digest(data)).equals(r.getString("sha256")),"preview checksum");
                Bitmap block=BitmapFactory.decodeByteArray(data,0,data.length);
                check(r.getInt("source_width")==W && r.getInt("width")==block.getWidth() && block.getWidth()<=W &&
                    block.getHeight()==19*H,"preview seam");
                block.recycle();
            }
            for(int i=1;i<=1000;i+=31)compare(id,i,Math.min(i+30,1000));
        }else compare(id,232,250);
        log("SAMPLE "+trial+","+hz+","+report.getLong("elapsed_ms")+","+report.getInt("effective_frames")+","+
            report.getInt("sampled_frames")+","+report.getInt("repairs")+","+report.getLong("bytes")+","+wall);
    }
    void compare(String id,int first,int last) throws Exception {
        JSONObject range=call("capture_range",result("job_id",id,"start_line",first,"end_line",last));
        check(!range.has("text_bits") && !range.has("source_width"),"original range");
        byte[] data=Base64.decode(range.getString("png"),Base64.NO_WRAP);
        check(CaptureBook.hex(CaptureBook.digest().digest(data)).equals(range.getString("sha256")),"range checksum");
        Bitmap block=BitmapFactory.decodeByteArray(data,0,data.length);
        Bitmap expected=Bitmap.createBitmap(W,(last-first+1)*H,Bitmap.Config.ARGB_8888);
        expected.eraseColor(0xff202329);
        draw(new Canvas(expected),first,last-first+1,0,0);
        check(block.sameAs(expected),"pixels "+first+"-"+last);
        block.recycle();expected.recycle();
    }
    // The real LAN transport and PNG response envelope, on LensCheck's private virtual NIC.
    // The host only exposes the generated fixture. There is no camera or HID connection.
    private final class Fixture implements LanMcp.Host {
        public String readiness(String peer){return "1 1 1 back inactive 0 off idle 0 on idle - {}";}
        public void direct(LanMcp lan,String peer,String name,JSONObject a,byte[] clip,CompletableFuture<JSONObject> out){
            try{
                if(!CaptureTools.handles(name) || !lan.localAddress().equals(peer))throw new IllegalArgumentException("fixture peer");
                tasks.call(lan.captureSession,peer,name,a,lan.captureReference,out);
            }catch(IllegalArgumentException e){out.complete(result("error",e.getMessage()));}
        }
        public void requestLanPhoto(LanMcp lan,LanMcp.Reply reply){
            reference();
            reply.frame=result("frame_id",1,"input_guard",guard(),"zoom",1,"preview_zoom",1).toString();
            reply.complete(ref.jpeg);
        }
        public void requestLanInput(LanMcp lan,InputGesture g,LanMcp.Reply r){
            // No HID. Create an action receipt on the emulator's private test host.
            long t=SystemClock.elapsedRealtime();
            ActionLog.Action a=lan.inputs.begin(g,t-3);
            r.event=lan.inputs.finish(a,true,t-2);
            reference();
            r.frame=lan.inputs.frame(t,true,true,true,false,
                ",\"tier\":\"normal\",\"time_mock\":true,\"width\":1920,\"height\":1080,\"zoom\":1,\"preview_zoom\":1,\"input_guard\":\""+guard()+"\"");
            r.complete(ref.jpeg);
        }
        public String copyPreview(LanMcp lan,Bitmap b,Matrix m){return null;}
        public void previewChanged(LanMcp lan){}
        public VoiceSession.Reply voice(LanMcp lan,VoiceSession v,String a,int i,byte[] b){return null;}
        public void disconnected(LanMcp lan){}
    }
    JSONObject rpc(LanMcp lan,String name,JSONObject args) throws Exception {
        boolean list=name.equals("tools/list");
        byte[] bytes=result("jsonrpc","2.0","id",1,"method",list?name:"tools/call",
            "params",list?new JSONObject():result("name",name,"arguments",args.put("device_id","phone"))).toString().getBytes(StandardCharsets.UTF_8);
        String address=lan.localAddress();
        check(address.startsWith("10.0.2."),"only emulator virtual Wi-Fi");
        try(Socket socket=new Socket(address,47843)){
            socket.setSoTimeout(9000);
            OutputStream out=socket.getOutputStream();
            out.write(("POST /mcp HTTP/1.1\r\nHost: "+address+":47843\r\nContent-Type: application/json\r\nContent-Length: "+
                bytes.length+"\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            out.write(bytes);out.flush();
            InputStream in=socket.getInputStream();
            ByteArrayOutputStream data=new ByteArrayOutputStream();
            byte[] buf=new byte[32768];
            for(int n;(n=in.read(buf))!=-1;)data.write(buf,0,n);
            String http=new String(data.toByteArray(),StandardCharsets.UTF_8);
            check(http.startsWith("HTTP/1.1 200"),"MCP HTTP response");
            JSONObject res=new JSONObject(http.substring(http.indexOf("\r\n\r\n")+4)).getJSONObject("result");
            if(list)return res;
            check(!res.optBoolean("isError"),res.optJSONArray("content").optJSONObject(0).optString("text"));
            JSONObject info=res.getJSONObject("structuredContent");
            if(name.equals("capture_range")){
                JSONObject img=res.getJSONArray("content").getJSONObject(1);
                check("image/png".equals(img.getString("mimeType")) && !info.has("png"),"MCP image envelope");
                byte[] binary=Base64.decode(img.getString("data"),Base64.NO_WRAP);
                check(CaptureBook.hex(CaptureBook.digest().digest(binary)).equals(info.getString("sha256")),"wire SHA-256");
                Bitmap decoded=BitmapFactory.decodeByteArray(binary,0,binary.length);
                if(args.has("start_page")){
                    check(binary[24]==2 && binary[25]==0 && info.getInt("text_bits")==2,"wire default 2-bit grayscale");
                    check(decoded.getWidth()==info.getInt("width") && decoded.getHeight()==30*H,"wire page");
                }else check(decoded.getWidth()==W && decoded.getHeight()==19*H,"wire PNG size");
                decoded.recycle();
            }
            return info;
        }
    }
    void wireTrial() throws Exception {
        check("ranchu".equals(Build.HARDWARE),"Android emulator only");
        LanMcp lan=new LanMcp(getTargetContext(),new Fixture(),null);
        try{
            JSONObject proof=rpc(lan,"take_photo",new JSONObject());
            JSONObject config=config("wire",10).put("input_guard",proof.getString("input_guard"));
            String id=rpc(lan,"capture_file",config).getString("job_id");
            JSONObject key=result("job_id",id);
            check(id.equals(rpc(lan,"capture_file",config).getString("job_id")),"wire duplicate");
            long start=SystemClock.elapsedRealtime();
            while(rpc(lan,"capture_status",key).getInt("covered_lines")<30){
                check(SystemClock.elapsedRealtime()-start<5000,"wire start");Thread.sleep(40);
            }
            rpc(lan,"capture_cancel",key);
            JSONObject status;
            do{
                Thread.sleep(50);status=rpc(lan,"capture_status",key);
                check(SystemClock.elapsedRealtime()-start<8000,"wire cancel");
            }while(!status.getString("phase").equals("cancelled"));
            proof=rpc(lan,"take_photo",new JSONObject());
            rpc(lan,"capture_retry",result("job_id",id,"start_line",status.getInt("covered_lines")+1,
                "expected_file","CaptureExample.java","revision","test","frame_id",1,
                "confirmed_view",true,"input_guard",proof.getString("input_guard")));
            do{
                Thread.sleep(100);status=rpc(lan,"capture_status",key);
                check(SystemClock.elapsedRealtime()-start<25000,"wire completion "+status);
            }while(!status.getString("phase").equals("complete"));
            JSONObject manifest=rpc(lan,"capture_result",key);
            check(manifest.getInt("covered_lines")==1000 && manifest.getJSONArray("gaps").length()==0,"wire coverage");
            int seam=manifest.getJSONArray("tiles").getJSONObject(0).getInt("last");
            rpc(lan,"capture_range",result("job_id",id,"start_line",seam-8,"end_line",seam+10));
            log("WIRE PASS six tools, 1000 lines, cancel/retry, cross-tile PNG and SHA-256");
            offset=0;
            JSONObject action=rpc(lan,"act_and_observe",result("action","move_pointer_right","detail","photo"));
            check(lan.captureReference!=null && lan.captureReference.action,"wire action receipt");
            JSONObject early=config("wire-action",20).put("reuse_reference",true)
                .put("frame_id",action.getInt("frame_id")).put("input_guard",action.getString("input_guard"));
            id=rpc(lan,"capture_file",early).getString("job_id");
            key=result("job_id",id);
            long deadline=SystemClock.elapsedRealtime()+16000;
            do{
                Thread.sleep(50);
                status=rpc(lan,"capture_status",key);
                check(SystemClock.elapsedRealtime()<deadline,"wire action completion "+status);
            }while(!status.getString("phase").equals("complete"));
            JSONObject done=rpc(lan,"capture_result",key);
            check(done.getBoolean("reference_confirmed") && done.getInt("covered_lines")==1000 &&
                done.getInt("sampled_frames")==2*done.getInt("effective_frames")-1,"wire proof");
            log("REFERENCE PASS mock action -> LAN full frame -> fresh first screen, 1000 lines");
            JSONArray tools=rpc(lan,"tools/list",new JSONObject()).getJSONArray("tools");
            int defaults=0,extensions=0;
            for(int i=0;i<tools.length();i++){
                JSONObject tool=tools.getJSONObject(i);
                String name=tool.getString("name");
                if(!name.startsWith("capture_"))continue;
                extensions++;
                JSONObject hints=tool.getJSONObject("annotations");
                boolean read=name.equals("capture_status") || name.equals("capture_result") || name.equals("capture_range");
                check(!tool.getString("title").isEmpty() && hints.getBoolean("readOnlyHint")==read,name+" read-only");
                check(hints.getBoolean("openWorldHint")==(name.equals("capture_file") || name.equals("capture_retry")),name+" input");
                if(!read)check(hints.getBoolean("idempotentHint")==name.equals("capture_cancel"),name+" replay");
                if(!name.equals("capture_file") && !name.equals("capture_range"))continue;
                JSONObject props=tool.getJSONObject("inputSchema").getJSONObject("properties");
                if(name.equals("capture_file"))check("page_down".equals(props.getJSONObject("mode").getString("default")),"mode schema");
                else check(props.getJSONObject("text_bits").getInt("default")==2,"depth schema");
                defaults++;
            }
            check(defaults==2 && extensions==6 && tools.length()==15,"capture tools");
            proof=rpc(lan,"take_photo",new JSONObject());
            id=rpc(lan,"capture_file",pageConfig("wire-pages").put("input_guard",proof.getString("input_guard"))).getString("job_id");
            key=result("job_id",id);
            deadline=SystemClock.elapsedRealtime()+12000;
            do{
                Thread.sleep(60);status=rpc(lan,"capture_status",key);
                check(SystemClock.elapsedRealtime()<deadline,"page completion "+status);
            }while(!status.getBoolean("finished"));
            check("partial".equals(status.getString("phase")) && "capture_range".equals(status.getString("next_tool")) &&
                !status.has("retry_start_line") && !status.has("tiles") && !status.has("sources"),"light poll before direct read");
            rpc(lan,"capture_range",result("job_id",id,"start_page",1,"end_page",1));
            done=rpc(lan,"capture_result",key);
            check("page_down".equals(done.getString("mode")) && done.getInt("captured_pages")==3 &&
                done.getJSONArray("tiles").length()>0 && done.getJSONArray("sources").length()==3,"optional manifest");
            log("DEFAULTS PASS MCP tools/list -> implicit page_down -> 2-bit grayscale PNG with verified SHA-256");
        }finally{lan.stop();}
    }
    void log(String line){Bundle b=new Bundle();b.putString("stream","\n"+line+"\n");sendStatus(0,b);}
    void runTests() throws Exception {
        for(int i=0;i<repeats;i++)test(i,10);
        if(repeats>=20)for(int hz:new int[]{5,15,20,30})test(repeats+hz,hz);
        if(wire)wireTrial();else {wholePages();interruption();}
    }
    @Override public void onStart(){
        Bundle out=new Bundle();int code=0;
        try{
            text.setTextSize(20);text.setTypeface(Typeface.MONOSPACE);
            root=getTargetContext().getCacheDir();
            runOnMainSync(()->tasks=new CaptureTasks(root,this,worker));
            runTests();
            out.putString("stream","\nCAPTURE PASS\n");code=-1;
        }catch(Throwable e){out.putString("stream","\n"+android.util.Log.getStackTraceString(e));}
        finally{
            if(tasks!=null)runOnMainSync(()->tasks.destroy());
            worker.shutdown();
            finish(code,out);
        }
    }
}
