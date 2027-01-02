package cn.fieldlens.mobile;

import org.json.*;
import java.util.*;
import static cn.fieldlens.mobile.AgentVoice.require;
import static cn.fieldlens.mobile.AgentVoice.result;

/** Shared by LAN and Tailcat. The desktop connector opts into the extra tools. */
final class CaptureTools {
    private static final String PAGE_MODE="page_down";
    static final int PAGE_BITS=2;
    private enum Tool {
        FILE("capture_file","开始采集当前文件",
            "先用 take_photo 核对文件、焦点和右边界，框住全部可见正文。默认发送 Ctrl+Home 和 PageDown，按行模式会滚动鼠标。返回 job_id，用 capture_status 查进度。"),
        STATUS("capture_status","查看采集进度",
            "查询阶段、停止原因、页数或行数和单次取图上限。finished=false 时稍后再查。结束后有图可直接用 capture_range 读取。finished 和 possible_end 都不能证明全文完整。"),
        RESULT("capture_result","查看采集清单与校验值",
            "仅在任务结束后需要核对来源时调用。返回图块清单、SHA-256 和源帧索引，不含图片或 OCR 正文。取图可跳过此步。"),
        RANGE("capture_range","读取指定页或行的图片",
            "任务结束后分批取 PNG，范围从 1 开始且含首尾。整页给 start_page/end_page，按行给 start_line/end_line，不能混用。核对首尾和漏行，仅合并相邻页接缝处的重叠行。"),
        RETRY("capture_retry","从缺口续采按行任务",
            "仅限 adaptive_step 返回 retry_start_line 时。回到有重叠的最后一屏，用新的 take_photo 核对同一文件和版本后续采，会发送滚轮输入。整页任务不支持。"),
        CANCEL("capture_cancel","停止当前采集",
            "停止该 job_id 后续的翻页或滚轮输入，保留已采内容。收到 stop_requested 后用 capture_status 等待封存。不会关闭 MCP 或移除连接。");

        final String name,title,help;
        Tool(String name,String title,String help){this.name=name;this.title=title;this.help=help;}
        JSONObject annotations(){
            if(this==STATUS || this==RESULT || this==RANGE)return result("readOnlyHint",true,"openWorldHint",false);
            return result("readOnlyHint",false,"openWorldHint",this!=CANCEL,
                "destructiveHint",true,"idempotentHint",this==CANCEL);
        }
    }
    private static Tool find(String name){
        for(Tool tool:Tool.values())if(tool.name.equals(name))return tool;
        return null;
    }
    static boolean handles(String name){return find(name)!=null;}
    private static JSONObject integer(int low,int high){return result("type","integer","minimum",low,"maximum",high);}
    private static JSONObject text(int max){return result("type","string","minLength",1,"maxLength",max);}
    private static JSONObject box(int n,String hint){
        return result("type","array","minItems",n,"maxItems",n,"items",integer(0,1920),"description",hint);
    }
    static void add(JSONArray tools){
        for(Tool tool:Tool.values())tools.put(schema(tool));
    }
    private static JSONObject schema(Tool tool){
        JSONObject p=result("device_id",result("type","string","enum",new JSONArray().put("phone")));
        JSONArray keys=new JSONArray().put("device_id");
        if(tool!=Tool.FILE){
            JSONObject job=text(48);
            pPut(job,"description","沿用 capture_file 返回的 job_id。");
            pPut(p,"job_id",job);keys.put("job_id");
        }
        if(tool==Tool.FILE || tool==Tool.RETRY){
            pPut(p,"expected_file",text(320));
            pPut(p,"project",text(120));pPut(p,"revision",text(120));
            pPut(p,"input_guard",text(96));pPut(p,"frame_id",integer(1,Integer.MAX_VALUE));
            pPut(p,"confirmed_view",result("type","boolean","enum",new JSONArray().put(true),
                "description","已核对当前文件、版本、编辑器焦点、右边界、无折叠或换行，允许所选模式的滚轮或 Ctrl+Home、PageDown 操作。"));
            keys.put("expected_file").put("input_guard").put("frame_id").put("confirmed_view");
        }
        if(tool==Tool.FILE){
            JSONObject request=text(96);
            pPut(request,"description","每次新采集使用唯一值。同一共享内相同参数和编号返回原任务，查询进度用 capture_status。");
            pPut(p,"request_id",request);
            JSONObject step=text(48);
            pPut(step,"description","同一共享、项目版本和版面内已完成任务的 job_id。仅尝试复用已验证的滚轮步长，不符时重新试滚。");
            pPut(p,"step_from_job_id",step);
            pPut(p,"reuse_reference",result("type","boolean","description",
                "已核对普通全图，可用同一设备最后一次已发送操作的 1080p 回图。只尝试复用新鲜首屏作为复核，始终另取实时帧。"));
            pPut(p,"editor",result("oneOf",new JSONArray()
                .put(box(4,"1080p 编辑区 [左,上,右,下]，右下不含。整页需覆盖全部可见正文，按行需含行号。"))
                .put(box(8,"1080p 编辑区四角，左上起顺时针，排除标题。整页需覆盖全部可见正文，按行需含行号。"))));
            pPut(p,"identity_roi",box(4,"活动文件路径和名称紧框 [左,上,右,下]，整页至少 160×12，避开动态状态。"));
            pPut(p,"optical",result("type","boolean","description",
                "仅用于按行拍屏。需提供 digit_width、至少 10 行的 expected_lines。identity_roi 选当前路径与完整文件名，至少 160×12。"));
            pPut(p,"rows",integer(10,60));pPut(p,"gutter_width",integer(12,240));
            pPut(p,"digit_width",integer(4,48));pPut(p,"expected_lines",integer(1,99999));
            pPut(p,"overlap_lines",integer(2,30));pPut(p,"max_retries_per_gap",integer(0,2));
            pPut(p,"auto_repair",result("type","boolean"));
            pPut(p,"target_hz",result("type","integer","enum",new JSONArray().put(5).put(10).put(15).put(20).put(30)));
            pPut(p,"mode",result("type","string","enum",new JSONArray().put(PAGE_MODE).put("adaptive_step"),"default",PAGE_MODE,
                "description","默认 page_down，省略行号、行数和滚轮参数。adaptive_step 需 rows、gutter_width。旧调用省略 mode 但同时给出这两项时仍按行。"));
            JSONObject limit=integer(1,240);
            pPut(limit,"description","page_down 最多保存的页数，默认 64。到上限后停止，仍需核对文件尾。");
            pPut(p,"max_pages",limit);
            pPut(p,"scrollbar_roi",box(4,"仅 page_down 可选。完整竖向滚动槽内的窄条，避开缩略图。仅辅助判断停止，仍需核对首尾。"));
            pPut(p,"resolution",result("type","string","enum",new JSONArray().put("1080p")));
            pPut(p,"output",result("type","string","enum",new JSONArray().put("stitched")));
            keys.put("request_id").put("editor").put("identity_roi");
        }
        if(tool==Tool.RETRY){
            JSONObject start=integer(1,100000);
            pPut(start,"description","使用同一任务的 retry_start_line，即 covered_lines + 1。");
            pPut(p,"start_line",start);keys.put("start_line");
        }
        if(tool==Tool.RANGE){
            pPut(p,"start_line",integer(1,99999));
            pPut(p,"end_line",integer(1,99999));
            pPut(p,"start_page",integer(1,240));pPut(p,"end_page",integer(1,240));
            pPut(p,"text_bits",result("type","integer","enum",new JSONArray().put(0).put(1).put(2).put(4).put(8),"default",PAGE_BITS,
                "description","整页默认 2 位灰度，按行默认 0。0 取彩色原图，1/2/4/8 为有损灰度预览，保留左边界和行高，仅裁右侧空白。"));
        }
        return result("name",tool.name,"title",tool.title,"description",tool.help,"annotations",tool.annotations(),"inputSchema",
            result("type","object","properties",p,"required",keys,"additionalProperties",false));
    }
    private static void pPut(JSONObject o,String key,Object value){
        try{o.put(key,value);}catch(JSONException e){throw new IllegalArgumentException(key);}
    }
    static void validate(String tool,JSONObject args){
        Tool entry=find(tool);
        require(entry!=null,"未知采集工具");
        JSONObject schema=schema(entry).optJSONObject("inputSchema");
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
        final int[] tab,quad,scrollbar;
        final int retries,overlap,hz,width,height,maxPages;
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
            width=(int)Math.round((top+bottom)/2);
            scrollbar=a.has("scrollbar_roi")?box(a,"scrollbar_roi"):null;
            // A legacy row crop may be shorter than a PageDown step and lose lines.
            boolean legacyRows=a.has("rows") && a.has("gutter_width");
            if(PAGE_MODE.equals(a.optString("mode",legacyRows?"adaptive_step":PAGE_MODE))){
                if(scrollbar!=null)require(scrollbar[2]-scrollbar[0]>=2 && scrollbar[2]-scrollbar[0]<=24 &&
                    scrollbar[3]-scrollbar[1]>=120,"滚动槽取样宽度需为 2–24 像素，高度至少 120 像素");
                for(String key:new String[]{"rows","gutter_width","digit_width","expected_lines","overlap_lines",
                        "optical","step_from_job_id","auto_repair","max_retries_per_gap","target_hz"})
                    require(!a.has(key),"page_down 不使用 "+key);
                height=(int)Math.round((left+right)/2);
                require(tw>=160 && th>=12,"请完整框选活动文件路径和名称");
                require(width>=160 && width<=1920 && height>=120 && height<=1080,"请检查整页编辑区大小");
                layout=null;maxPages=a.optInt("max_pages",64);overlap=retries=0;hz=10;
                return;
            }
            require(a.has("rows") && a.has("gutter_width"),"按行采集需要 rows 和 gutter_width");
            require(!a.has("max_pages"),"max_pages 仅用于 page_down");
            require(scrollbar==null,"scrollbar_roi 仅用于 page_down");
            maxPages=0;
            int count=a.optInt("rows");
            int line=(int)Math.round((left+right)/(2*count));
            int gutter=a.optInt("gutter_width"),pitch=a.optInt("digit_width",0),end=a.optInt("expected_lines",0);
            if(a.optBoolean("optical")){
                require(tw>=160 && th>=12 && end>=10 && pitch>=5,"拍屏需完整路径、数字宽度和至少 10 行的末行号");
                layout=new OpticalRows(width,count,line,gutter,pitch,end,tw);
            }else layout=new CodeRows(width,count,line,gutter,pitch,end);
            height=layout.height;
            retries=a.optBoolean("auto_repair",true)?a.optInt("max_retries_per_gap",2):0;
            overlap=a.optInt("overlap_lines",4);hz=a.optInt("target_hz",10);
            require(overlap<=count/2,"重叠行数不能超过半屏");
        }
        private double distance(int a,int b){return Math.hypot(quad[a]-quad[b],quad[a+1]-quad[b+1]);}
        boolean matches(JSONObject a){
            return file.equals(a.opt("expected_file")) && project.equals(a.optString("project","")) && revision.equals(a.optString("revision",""));
        }
        boolean sameView(Spec previous){
            return maxPages==0 && previous.maxPages==0 && !project.isEmpty() && project.equals(previous.project) && !revision.isEmpty() &&
                revision.equals(previous.revision) && Arrays.equals(quad,previous.quad) &&
                layout.getClass()==previous.layout.getClass() &&
                layout.rows==previous.layout.rows && layout.gutter==previous.layout.gutter;
        }
        int rangeLimit(){return maxPages>0?Math.min(4,3200000/(width*height)):Math.min(100,1920*1080/(width*layout.line));}
    }
    static JSONArray array(int... values){
        JSONArray result=new JSONArray();
        for(int value:values)result.put(value);
        return result;
    }
    private CaptureTools(){}
}
