package cn.fieldlens.mobile;

import org.json.*;
import java.util.*;
import static cn.fieldlens.mobile.AgentVoice.require;
import static cn.fieldlens.mobile.AgentVoice.result;

/** Shared by LAN and Tailcat. The desktop connector opts into the extra tools. */
final class CaptureTools {
    private static final String[] NAMES={"capture_file","capture_status","capture_result","capture_range","capture_retry","capture_cancel"};
    private static final String[] HELP={
        "对已打开文件从首行开始采集。先 take_photo 核对文件、焦点、完整行与右边界。仅发送滚轮，返回 job_id。",
        "查询阶段、已核对行数、剩余范围和耗时。未完成时不把停滚当文件尾。",
        "取已结束任务的清单、分块校验值、源帧索引和质量报告。用 capture_range 读图。",
        "取含首尾行的原分辨率 PNG。行数上限见 max_range_lines，允许跨图块。",
        "重新拍照确认同一文件和版本，回到有重叠的最后一屏，从第一个未完成行续采。",
        "停止本次任务，不再滚动。已确认的行保留在本次共享中。"
    };
    static boolean handles(String name){return Arrays.asList(NAMES).contains(name);}
    private static JSONObject integer(int low,int high){return result("type","integer","minimum",low,"maximum",high);}
    private static JSONObject text(int max){return result("type","string","minLength",1,"maxLength",max);}
    private static JSONObject box(int n,String hint){
        return result("type","array","minItems",n,"maxItems",n,"items",integer(0,1920),"description",hint);
    }
    static void add(JSONArray tools){
        for(int i=0;i<NAMES.length;i++)tools.put(schema(i));
    }
    private static JSONObject schema(int i){
        JSONObject p=result("device_id",result("type","string","enum",new JSONArray().put("phone")));
        JSONArray keys=new JSONArray().put("device_id");
        if(i!=0){pPut(p,"job_id",text(48));keys.put("job_id");}
        if(i==0 || i==4){
            pPut(p,"expected_file",text(320));
            pPut(p,"project",text(120));pPut(p,"revision",text(120));
            pPut(p,"input_guard",text(96));pPut(p,"frame_id",integer(1,Integer.MAX_VALUE));
            pPut(p,"confirmed_view",result("type","boolean","enum",new JSONArray().put(true),
                "description","已核对当前文件、版本、编辑器焦点、行号、右边界、无折叠或换行，允许滚动。"));
            keys.put("expected_file").put("input_guard").put("frame_id").put("confirmed_view");
        }
        if(i==0){
            pPut(p,"request_id",text(96));
            JSONObject step=text(48);
            pPut(step,"description","同一共享、项目版本和版面内已完成任务的 job_id。仅尝试复用已验证的滚轮步长，不符时重新试滚。");
            pPut(p,"step_from_job_id",step);
            pPut(p,"reuse_reference",result("type","boolean","description",
                "已核对普通全图，可用同一设备最后一次已发送操作的 1080p 回图。只尝试复用新鲜首屏作为复核，始终另取实时帧。"));
            pPut(p,"editor",result("oneOf",new JSONArray()
                .put(box(4,"1080p 上包含行号的完整行矩形 [左,上,右,下]，右下不含"))
                .put(box(8,"1080p 上编辑区四角，左上起顺时针，排除标题与不完整行"))));
            pPut(p,"identity_roi",box(4,"当前文件活动标签文字紧框 [左,上,右,下]，包含选中标记，不含动态状态"));
            pPut(p,"optical",result("type","boolean","description",
                "拍屏模式。需提供 digit_width、至少 10 行的 expected_lines。identity_roi 选当前路径与完整文件名，至少 160×12。"));
            pPut(p,"rows",integer(10,60));pPut(p,"gutter_width",integer(12,240));
            pPut(p,"digit_width",integer(4,48));pPut(p,"expected_lines",integer(1,99999));
            pPut(p,"overlap_lines",integer(2,30));pPut(p,"max_retries_per_gap",integer(0,2));
            pPut(p,"auto_repair",result("type","boolean"));
            pPut(p,"target_hz",result("type","integer","enum",new JSONArray().put(5).put(10).put(15).put(20).put(30)));
            pPut(p,"mode",result("type","string","enum",new JSONArray().put("adaptive_step")));
            pPut(p,"resolution",result("type","string","enum",new JSONArray().put("1080p")));
            pPut(p,"output",result("type","string","enum",new JSONArray().put("stitched")));
            keys.put("request_id").put("editor").put("identity_roi").put("gutter_width").put("rows");
        }
        if(i==3 || i==4){pPut(p,"start_line",integer(1,100000));keys.put("start_line");}
        if(i==3){pPut(p,"end_line",integer(1,99999));keys.put("end_line");}
        return result("name",NAMES[i],"description",HELP[i],"inputSchema",
            result("type","object","properties",p,"required",keys,"additionalProperties",false));
    }
    private static void pPut(JSONObject o,String key,Object value){
        try{o.put(key,value);}catch(JSONException e){throw new IllegalArgumentException(key);}
    }
    static void validate(String tool,JSONObject args){
        JSONObject schema=schema(Arrays.asList(NAMES).indexOf(tool)).optJSONObject("inputSchema");
        JSONObject props=schema.optJSONObject("properties");
        JSONArray keys=schema.optJSONArray("required");
        for(int i=0;i<keys.length();i++)require(args.has(keys.optString(i)),"缺少 "+keys.optString(i));
        for(Iterator<String> it=args.keys();it.hasNext();){
            String name=it.next();
            JSONObject v=props.optJSONObject(name);
            require(v!=null,"未知采集参数 "+name);
            Object value=args.opt(name);
            JSONArray options=v.optJSONArray("enum");
            if(options!=null){
                boolean found=false;
                for(int i=0;i<options.length();i++)if(options.opt(i).equals(value)){found=true;break;}
                require(found,name+" 取值不支持");
            }
            switch(v.optString("type")){
                case "integer":require(value instanceof Integer && (Integer)value>=v.optInt("minimum",Integer.MIN_VALUE) &&
                    (Integer)value<=v.optInt("maximum",Integer.MAX_VALUE),name+" 应为范围内整数");break;
                case "boolean":require(value instanceof Boolean,name+" 需要布尔值");break;
                case "string":require(value instanceof String && !((String)value).trim().isEmpty() &&
                    ((String)value).length()<=v.optInt("maxLength",Integer.MAX_VALUE) && !((String)value).matches("(?s).*\\p{Cntrl}.*"),"请检查 "+name);break;
                default:box(args,name);
            }
        }
    }
    static int[] box(JSONObject args,String key){
        JSONArray a=args.optJSONArray(key);
        require(a!=null && (a.length()==4 || key.equals("editor") && a.length()==8),"请检查 "+key+" 坐标");
        int[] xy=new int[a.length()];
        for(int i=0;i<xy.length;i++){
            require(a.opt(i) instanceof Integer && a.optInt(i)>=0 && a.optInt(i)<=(i%2==0?1920:1080),"坐标超出 1080p");
            xy[i]=a.optInt(i);
        }
        if(xy.length==4)require(FrameMath.validRoi(xy),"矩形坐标错误");
        return xy;
    }
    static final class Spec {
        final String file,project,revision,request,stepFrom;
        final boolean reuseReference;
        final int[] tab,quad;
        final int retries,overlap,hz;
        final CodeRows layout;
        Spec(JSONObject a){
            file=a.optString("expected_file");project=a.optString("project","");
            revision=a.optString("revision","");request=a.optString("request_id");
            stepFrom=a.optString("step_from_job_id","");
            reuseReference=a.optBoolean("reuse_reference",false);
            tab=box(a,"identity_roi");
            int tw=tab[2]-tab[0],th=tab[3]-tab[1];
            require(tw>=24 && th>=8 && tw*th<=120000,"请选择活动标签文字区域");
            int[] p=box(a,"editor");
            quad=p.length==8?p:new int[]{p[0],p[1],p[2],p[1],p[2],p[3],p[0],p[3]};
            require(quad[2]>quad[0] && quad[4]>quad[6] && quad[7]>quad[1] && quad[5]>quad[3],
                "请按编辑区左上、右上、右下、左下填入四角");
            for(int i=0;i<8;i+=2){
                int b=(i+2)%8,c=(i+4)%8;
                require((quad[b]-quad[i])*(quad[c+1]-quad[b+1])>(quad[b+1]-quad[i+1])*(quad[c]-quad[b]),
                    "编辑区请按左上、右上、右下、左下排列");
            }
            double top=distance(0,2),bottom=distance(4,6),left=distance(6,0),right=distance(2,4);
            require(Math.min(top,bottom)>.65*Math.max(top,bottom) && Math.min(left,right)>.65*Math.max(left,right),
                "机位过斜，请重新校准");
            int width=(int)Math.round((top+bottom)/2);
            int count=a.optInt("rows");
            int line=(int)Math.round((left+right)/(2*count));
            int gutter=a.optInt("gutter_width"),pitch=a.optInt("digit_width",0),end=a.optInt("expected_lines",0);
            if(a.optBoolean("optical")){
                require(tw>=160 && th>=12 && end>=10 && pitch>=5,"拍屏需完整路径、数字宽度和至少 10 行的末行号");
                layout=new OpticalRows(width,count,line,gutter,pitch,end,tw);
            }else layout=new CodeRows(width,count,line,gutter,pitch,end);
            retries=a.optBoolean("auto_repair",true)?a.optInt("max_retries_per_gap",2):0;
            overlap=a.optInt("overlap_lines",4);hz=a.optInt("target_hz",10);
            require(overlap<=count/2,"重叠行数不能超过半屏");
        }
        private double distance(int a,int b){return Math.hypot(quad[a]-quad[b],quad[a+1]-quad[b+1]);}
        boolean matches(JSONObject a){
            return file.equals(a.opt("expected_file")) && project.equals(a.optString("project","")) && revision.equals(a.optString("revision",""));
        }
        boolean sameView(Spec previous){
            return !project.isEmpty() && project.equals(previous.project) && !revision.isEmpty() &&
                revision.equals(previous.revision) && Arrays.equals(quad,previous.quad) &&
                layout.getClass()==previous.layout.getClass() &&
                layout.rows==previous.layout.rows && layout.gutter==previous.layout.gutter;
        }
        int rangeLimit(){return Math.min(100,1920*1080/(layout.width*layout.line));}
    }
    static JSONArray array(int... values){
        JSONArray result=new JSONArray();
        for(int value:values)result.put(value);
        return result;
    }
    private CaptureTools(){}
}
