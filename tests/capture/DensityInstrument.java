package cn.fieldlens.mobile;

import android.graphics.*;
import android.os.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.*;
import java.util.function.Consumer;
import org.json.*;
import static cn.fieldlens.mobile.AgentVoice.result;

/** Clocked Android playback. Only generated files in the instrumentation cache are opened.
 * The app still has to locate the rows, compare fresh frames and commit the actual PNGs. */
public final class DensityInstrument extends CaptureInstrument {
    private static final int W=1664;
    private static final int[] LENGTHS={150,1,49,7,83,240,30,10,395,43,62,275,98,170,65,515,94,48,
        66,287,50,87,110,24,117,345,53,31,165,29,75,168,371,78,139,298,45,84,1000,90,125,35,
        251,36,72,481,33,40,109,201};
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Paint font=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint title=new Paint(Paint.ANTI_ALIAS_FLAG);
    private int rows,line,overlap,advance,inputs;
    private int fps;
    private volatile int top;
    private String mode,name;
    private String[] code;
    private File folder;
    private volatile CountDownLatch completion;
    private static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    private static long now(){return SystemClock.elapsedRealtime();}
    @Override public void onCreate(Bundle args){
        mode=args.getString("mode","all");
        super.onCreate(args);
    }
    @Override public String guard(){return "sim/"+frameId+"/"+inputs;}
    @Override public long previewTime(){long t=now();return fps==0?t-t%33:(t*fps/1000)*1000/fps;}
    @Override public void scroll(int ticks,Consumer<Boolean> done){
        inputs++;
        top=Math.max(0,Math.min(code.length-rows,top-3*ticks));
        main.postDelayed(()->done.accept(true),12);
    }
    @Override public void changed(){
        if(!tasks.busy() && completion!=null)completion.countDown();
    }
    @Override public boolean copy(Bitmap raw,Matrix transform){
        raw.eraseColor(0xff202329);transform.reset();
        Canvas canvas=new Canvas(raw);
        canvas.drawText(name,134,57,title);
        draw(canvas,1+top,Math.min(rows,code.length-top),128,90);
        return true;
    }
    @Override void draw(Canvas c,int start,int n,int dx,int dy){
        for(int i=0;i<n;i++){
            int number=start+i,baseline=dy+line*i+Math.round(line*.71f);
            String label=""+number;
            font.setColor(0xff9faebc);
            for(int j=0;j<label.length();j++)
                c.drawText(label,j,j+1,dx+75-(label.length()-j)*advance,baseline,font);
            font.setColor(0xffdbe4ee);
            String body=code[number-1];
            c.drawText(body,dx+96,baseline,font);
            if(!body.isEmpty())c.drawText("0.7;'",dx+W-6*advance,baseline,font);
        }
    }
    private File fixture(int index,int count)throws IOException{
        String ext=new String[]{"java","vue","xml","sql"}[index%4];
        File f=new File(folder,"File"+(100+index)+"."+ext);
        try(PrintWriter out=new PrintWriter(f,"UTF-8")){
            for(int n=1;n<=count;n++){
                String id="item_"+index+"_"+n;
                if(n%71>64)out.println();
                else if(n%59>54)out.println("   /* repeated block */");
                else if(ext.equals("java"))out.println("  boolean "+id+" = price != "+n+" && qty == 0;  // 金额 0.07，编号 '_' ");
                else if(ext.equals("vue"))out.println("  <span v-if=\"qty != "+n+"\">{{ "+id+" }}</span>");
                else if(ext.equals("xml"))out.println("  <line id=\""+id+"\" value=\""+n+".02\"/>");
                else out.println("SELECT "+id+", quantity FROM inventory WHERE id <> "+n+";");
            }
            check(!out.checkError(),"fixture");
        }
        return f;
    }
    private void open(File src)throws IOException{
        ArrayList<String> lines=new ArrayList<>();
        try(BufferedReader r=new BufferedReader(new InputStreamReader(new FileInputStream(src),StandardCharsets.UTF_8))){
            String s;
            while((s=r.readLine())!=null)lines.add(s);
        }
        name=src.getName();code=lines.toArray(new String[0]);top=0;
    }
    private JSONObject request(int hz,String hint)throws Exception{
        JSONObject a=result("request_id","sim-"+frameId,"expected_file",name,"revision","fixture-v2","project","replay",
            "input_guard",guard(),"frame_id",frameId,"confirmed_view",true,"rows",rows,"gutter_width",84,
            "expected_lines",code.length,"overlap_lines",overlap,"editor",CaptureTools.array(128,90,1792,90+rows*line),
            "identity_roi",CaptureTools.array(130,33,294,65),"target_hz",hz);
        if(!hint.isEmpty())a.put("step_from_job_id",hint);
        return a;
    }
    private File held(String id,JSONObject tile)throws Exception{
        return new File(folder,id+"-"+tile.getString("id"));
    }
    private void compare(JSONObject report)throws Exception{
        String id=report.getString("job_id");
        check(name.equals(report.getString("expected_file")) && report.getInt("covered_lines")==code.length &&
            report.getInt("row_height")==line && report.getJSONArray("gaps").length()==0,"coverage "+name);
        JSONArray sources=report.getJSONArray("sources");
        int end=0;
        for(int j=0;j<sources.length();j++){
            JSONObject span=sources.getJSONObject(j);
            check(span.getInt("first")==end+1 && span.getInt("last")>end,"source order");
            end=span.getInt("last");
        }
        check(end==code.length,"source EOF");
        int first=1;
        JSONArray tiles=report.getJSONArray("tiles");
        for(int j=0;j<tiles.length();j++){
            JSONObject t=tiles.getJSONObject(j);
            File f=held(id,t);
            int last=t.getInt("last");
            check(t.getInt("first")==first && t.getString("sha256").equals(new CaptureBook.Tile(f,first,last).sha256),"tile");
            Bitmap got=BitmapFactory.decodeFile(f.getPath());
            check(got!=null && got.getWidth()==W && got.getHeight()==line*(last-first+1),"size");
            Bitmap expected=Bitmap.createBitmap(W,got.getHeight(),Bitmap.Config.ARGB_8888);
            expected.eraseColor(0xff202329);
            draw(new Canvas(expected),first,last-first+1,0,0);
            // A PNG decoded as opaque has different bitmap metadata from the canvas.
            int[] a=new int[W*line],b=new int[a.length];
            for(int y=0;y<got.getHeight();y+=line){
                got.getPixels(a,0,W,0,y,W,line);expected.getPixels(b,0,W,0,y,W,line);
                if(!Arrays.equals(a,b)){
                    int k=0;
                    while(a[k]==b[k])k++;
                    throw new AssertionError("pixel mismatch "+name+" line "+(first+y/line)+" col "+k%W+
                        " y "+k/W+" got "+Integer.toHexString(a[k])+" expected "+Integer.toHexString(b[k]));
                }
            }
            got.recycle();expected.recycle();
            check(f.delete(),"release verified fixture link");
            first=last+1;
        }
        check(first==code.length+1,"tile EOF");
    }
    private void batch(String tag,int r,int hz,int count,boolean reuse,int delay,boolean legacy)throws Exception{
        rows=r;line=900/r;overlap=(r+7)/8;
        font.setTextSize(tag.startsWith("big")?14:Math.round(line*2/3f));
        advance=Math.round(font.measureText("1"));
        check(96+100*advance<W-6*advance,"line width");
        File[] files=new File[count];
        boolean same=tag.equals("long") || tag.equals("bigLong") || tag.equals("bigFastLong");
        boolean useProof=tag.startsWith("bigFast");
        for(int i=0;i<count;i++)files[i]=same?fixture(0,1000):fixture(i,LENGTHS[i]);
        JSONObject[] reports=new JSONObject[count];
        String[] records=new String[count];
        int lastGood=-1;
        long begin=now(),previous=begin;
        for(int i=0;i<count;i++){
            ++frameId;
            if(i>0 && delay>0)Thread.sleep(delay);
            open(files[i]);
            long opened=now();
            long stamp=previewTime();
            reference();
            if(useProof){
                JSONObject meta=result("frame_id",frameId,"input_guard",guard(),"time_ms",stamp,"clock","sensor",
                    "width",1920,"height",1080,"tier","normal","zoom",1,"preview_zoom",1);
                ref=new CaptureTasks.Reference("local",meta,ref.jpeg,true);
            }
            long proof=now();
            String hint=reuse && lastGood>=0 && i-lastGood<=4?reports[lastGood].getString("job_id"):"";
            JSONObject args=request(hz,hint);
            if(useProof)args.put("reuse_reference",true);
            completion=new CountDownLatch(1);
            long sent=now();
            JSONObject accepted=call("capture_file",args);
            check(!accepted.has("error"),accepted.toString());
            String id=accepted.getString("job_id");
            check(completion.await(40,TimeUnit.SECONDS),"timeout "+name);
            JSONObject report=reports[i]=call("capture_result",result("job_id",id));
            check("complete".equals(report.optString("phase")),name+" "+report.toString().substring(0,Math.min(460,report.toString().length())));
            // Save a local copy before cache eviction. Include its cost in the wall clock.
            JSONArray tiles=report.getJSONArray("tiles");
            for(int j=0;j<tiles.length();j++){
                JSONObject t=tiles.getJSONObject(j);
                File src=new File(root,"capture/"+id+"/"+t.getString("id"));
                java.nio.file.Files.copy(src.toPath(),held(id,t).toPath());
            }
            long end=now(),app=report.getLong("elapsed_ms");
            int pages=report.getInt("effective_frames"),sampled=report.getInt("sampled_frames");
            if(fps>0){
                check(report.getBoolean("reference_confirmed")==useProof && sampled==2*pages-(useProof?1:0),"evidence "+name);
                if(useProof)check(report.getLong("reference_time_ms")==stamp &&
                    report.getJSONArray("sources").getJSONObject(0).getLong("source_ms")>stamp,"reference selected");
            }
            long first=legacy?-1:report.getLong("first_page_ms"),last=legacy?-1:report.getLong("last_page_ms");
            check(legacy || 0<=first && first<=last && last<=app && app<=end-sent,"clock");
            boolean used=report.optBoolean("reused_step");
            check(!used || !hint.isEmpty(),"unexpected reuse");
            if(pages>=4 && report.getInt("repairs")==0)lastGood=i;
            records[i]="DENSITY "+tag+","+rows+","+hz+","+delay+","+i+","+name+","+code.length+","+pages+","+sampled+","+
                report.getInt("repairs")+","+(used?1:0)+","+(opened-previous)+","+(proof-opened)+","+(sent-previous)+","+
                first+","+last+","+app+","+(end-previous)+","+report.getLong("bytes");
            previous=end;
        }
        long checked=now();
        for(int i=0;i<count;i++){open(files[i]);compare(reports[i]);}
        long verify=now()-checked;
        for(String record:records)log(record);
        log("VERIFIED "+tag+","+rows+","+count+","+(previous-begin)+","+verify);
    }
    @Override void runTests()throws Exception{
        folder=new File(root,"sim-"+SystemClock.elapsedRealtime());
        check(folder.mkdir(),"fixture directory");
        font.setTypeface(Typeface.MONOSPACE);
        title.setTypeface(Typeface.MONOSPACE);title.setTextSize(20);title.setColor(Color.WHITE);
        if(mode.equals("cadence")){
            fps=30;
            batch("bigDual30",48,30,50,true,0,false);
            batch("bigFast30",48,30,50,true,0,false);
            fps=60;
            batch("bigDual60",48,30,50,true,0,false);
            batch("bigFast60",48,30,50,true,0,false);
            batch("bigFastWait",48,30,50,true,250,false);
            batch("bigFastLong",48,30,20,true,0,false);
        }else if(mode.equals("fastcheck")){
            fps=60;
            batch("bigFastCheck",48,30,8,true,0,false);
        }else if(mode.equals("smoke"))batch("smoke",48,20,8,true,0,false);
        else if(mode.equals("check"))batch("check",30,10,4,false,0,true);
        else if(mode.equals("legacy")){
            batch("old30",30,10,50,false,0,true);
            batch("old48",48,20,50,false,0,true);
        }else if(mode.equals("long")){
            batch("long",48,20,20,true,0,false);
        }else if(mode.equals("delay")){
            batch("delay",48,20,50,true,250,false);
        }else if(mode.equals("large")){
            batch("bigCold",48,20,50,false,0,false);
            batch("big",48,20,50,true,0,false);
            batch("bigDelay",48,20,50,true,250,false);
            batch("bigLong",48,20,20,true,0,false);
        }else if(mode.equals("all")){
            batch("base",30,10,50,false,0,false);
            batch("cold",48,20,50,false,0,false);
            for(int r:new int[]{40,30,48,36})batch("reuse",r,20,50,true,0,false);
        }else throw new AssertionError("mode "+mode);
        for(File f:folder.listFiles())check(f.delete(),"cleanup fixture");
        check(folder.delete(),"cleanup folder");
    }
}
