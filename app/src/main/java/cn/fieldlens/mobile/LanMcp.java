package cn.fieldlens.mobile;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.LinkAddress;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** Stateless Streamable HTTP on private Wi-Fi or one approved Tailcat connection, owned by the foreground activity. */
final class LanMcp implements Runnable {
    final ActionLog inputs=new ActionLog();
    private final Runnable clearInputs=inputs::clear;
    static final class Reply extends CompletableFuture<byte[]> {
        final boolean observe;
        boolean quick;
        boolean hd;
        boolean screenDetail=true;
        boolean automatic;
        boolean finder;
        int[] roi;
        long queuedMs;
        int focusX=-1,focusY=-1;
        float diopters=-1;
        float zoom; // 0 follows the finder, -1 fits the screen. Positive values are absolute.
        volatile ActionLog.Event event;
        String frame,observation,inputGuard;
        Reply(boolean observe){this.observe=observe;}
    }
    interface Host {
        String readiness(String peer);
        void direct(LanMcp source,String peer,String tool,JSONObject args,byte[] clip,CompletableFuture<JSONObject> result);
        String copyPreview(LanMcp source, Bitmap buffer, Matrix transform);
        void previewChanged(LanMcp source);
        VoiceSession.Reply voice(LanMcp source,VoiceSession viewer,String action,int id,byte[] audio);
        void requestLanPhoto(LanMcp source, Reply result);
        void requestLanInput(LanMcp source, InputGesture gesture, Reply result);
        void disconnected(LanMcp source);
    }
    private final Host host;
    private final ConnectivityManager manager;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Network network;
    final TailLink tail;
    private final String appName,appVersion;
    private final LinkAddress address;
    private final ServerSocket listener;
    private final String authority;
    private final LivePreview preview;
    private final Set<Socket> clients = new HashSet<>();
    private final ExecutorService workers = Executors.newFixedThreadPool(4);
    private volatile boolean closed;
    volatile CaptureTasks.Reference captureReference;
    final Object captureSession=new Object();
    // TailLink sockets all report loopback. Bind even retries to this one approved share.
    private final String tailCapturePeer="tailcat/"+java.util.UUID.randomUUID();
    String capturePeer(String peer){return tail==null?peer:tailCapturePeer;}
    volatile boolean endedByPeer;

    private final ConnectivityManager.NetworkCallback changes = new ConnectivityManager.NetworkCallback(){
        @Override public void onLost(Network n){ if(network.equals(n)) stop(); }

        @Override public void onLinkPropertiesChanged(Network n, android.net.LinkProperties lp){
            if(network.equals(n) && !lp.getLinkAddresses().contains(address)) stop();
        }
    };

    @SuppressWarnings("deprecation")
    LanMcp(Context context, Host host, TailLink tail) throws IOException {
        inputs.onRecord=()->{
            main.removeCallbacks(clearInputs);
            main.postDelayed(clearInputs,ActionLog.KEEP_MS+1);
        };
        manager = context.getSystemService(ConnectivityManager.class);
        this.host = host;
        appName=context.getString(R.string.app_name);
        try{
            appVersion=context.getPackageManager().getPackageInfo(context.getPackageName(),0).versionName;
        }catch(android.content.pm.PackageManager.NameNotFoundException e){throw new IOException(e);}
        preview = new LivePreview(context.getResources(),this,host,main);
        this.tail=tail;
        if(tail!=null){
            network=null;address=null;listener=null;
            authority=TailLink.AUTHORITY;
            tail.attach(this);
            return;
        }
        Network selected=null;
        LinkAddress link=null;
        // Snapshot existing links, then track the chosen network, including a non-default Wi-Fi.
        for(Network n:manager.getAllNetworks()){
            NetworkCapabilities caps=manager.getNetworkCapabilities(n);
            android.net.LinkProperties properties=manager.getLinkProperties(n);
            if(caps==null || properties==null)continue;
            for(LinkAddress a:properties.getLinkAddresses()){
                if(DirectAccess.eligible(caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),a.getAddress())){
                    if(selected!=null)throw new IOException("存在多个可用地址，请只保留一个目标网络");
                    selected=n;link=a;break;
                }
            }
        }
        if(selected==null)throw new IOException("请连接有内网 IPv4 的 Wi-Fi，或选择 Tailcat");
        network=selected;
        address=link;
        listener = new ServerSocket();
        try{
            listener.bind(new InetSocketAddress(address.getAddress(), 47843), 8);
            manager.registerNetworkCallback(new android.net.NetworkRequest.Builder().clearCapabilities()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build(),changes);
            if(!active()){
                manager.unregisterNetworkCallback(changes);
                throw new IOException("连接已变更");
            }
        }catch(IOException | RuntimeException e){
            listener.close();
            throw new IOException("直连失败，请检查所选网络和端口 47843");
        }
        authority = address.getAddress().getHostAddress() + ":47843";
        new Thread(this,"FieldLens-LAN").start();
    }

    String localAddress(){return tail!=null?"":address.getAddress().getHostAddress();}
    String url(){ return "http://" + authority + "/mcp"; }
    boolean previewing(){ return preview.streaming(); }
    VoiceSession viewer(){return preview.viewer();}
    boolean active(){
        if(closed)return false;
        if(tail!=null)return tail.active();
        android.net.LinkProperties lp=manager.getLinkProperties(network);
        return lp!=null && lp.getLinkAddresses().contains(address);
    }

    synchronized void stop(){
        if(closed) return;
        closed = true;
        captureReference=null;
        main.removeCallbacks(clearInputs);
        main.post(clearInputs);
        VoiceSession session=viewer();
        if(session!=null)session.close();
        if(tail!=null)tail.detach(this);
        else{
            try{ manager.unregisterNetworkCallback(changes); }catch(IllegalArgumentException ignored){}
            try{ listener.close(); }catch(IOException ignored){}
        }
        for(Socket socket : clients) try{ socket.close(); }catch(IOException ignored){}
        workers.shutdownNow();
        main.post(() -> host.disconnected(this));
    }

    @Override public void run(){
        try{
            while(active())dispatch(listener.accept());
        }catch(IOException ignored){}finally{ stop(); }
    }
    synchronized void dispatch(Socket socket){
        if(closed || clients.size()>=4 || tail!=null && !tail.active() ||
                tail==null && !DirectAccess.allows(address.getAddress(),address.getPrefixLength(),socket.getInetAddress())){
            try{socket.close();}catch(IOException ignored){}
            return;
        }
        clients.add(socket);
        workers.execute(() -> serve(socket));
    }

    static String line(InputStream in) throws IOException {
        StringBuilder s = new StringBuilder();
        while(s.length()<4096){
            int b=in.read();
            if(b<0) throw new EOFException();
            if(b=='\n') return s.toString().trim();
            s.append((char)b);
        }
        throw new IOException();
    }

    static Map<String,String> headers(InputStream in) throws IOException {
        Map<String,String> headers=new HashMap<>();
        for(int i=0;i<48;i++){
            String h=line(in);
            if(h.isEmpty())return headers;
            int colon=h.indexOf(':');
            if(colon<1 || headers.put(h.substring(0,colon).toLowerCase(Locale.ROOT),h.substring(colon+1).trim())!=null)
                throw new IOException();
        }
        throw new IOException();
    }

    private static void respond(OutputStream out, String status, JSONObject body) throws IOException {
        byte[] bytes = body == null ? new byte[0] : body.toString().getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + status + "\r\nConnection: close\r\nCache-Control: no-store\r\n"
            + "Content-Type: application/json\r\nContent-Length: " + bytes.length + "\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.US_ASCII));
        out.write(bytes);
        out.flush();
    }

    private void serve(Socket socket){
        try(Socket client=socket){
            client.setSoTimeout(5000);
            BufferedInputStream in=new BufferedInputStream(client.getInputStream());
            OutputStream out=client.getOutputStream();
            String[] request=line(in).split(" ");
            Map<String,String> headers=headers(in);
            boolean voice=request.length==3 && "POST".equals(request[0]) && (preview.path+"voice").equals(request[1]);
            String origin=headers.get("origin");
            if(!authority.equals(headers.get("host")) || origin!=null && !(voice && origin.equals("http://"+authority))){
                respond(out,"403 Forbidden",null);
                return;
            }
            if(tail!=null && request.length==3 && "POST".equals(request[0]) &&
                    "/session/end".equals(request[1]) && "end".equals(headers.get("x-fieldlens-session")) &&
                    "0".equals(headers.get("content-length")) && !headers.containsKey("transfer-encoding")){
                endedByPeer=true;
                try{respond(out,"204 No Content",null);}finally{stop();}
                return;
            }
            if(voice){exchangeVoice(client,in,out,headers);return;}
            if(request.length==3 && "GET".equals(request[0]) &&
                    preview.serve(request[1],client,"reconnect".equals(headers.get("x-fieldlens-preview")))) return;
            if(request.length!=3 || !"/mcp".equals(request[1])){
                respond(out,"404 Not Found",null);
                return;
            }
            if(!"POST".equals(request[0])){
                respond(out,"405 Method Not Allowed",null);
                return;
            }
            int size=Integer.parseInt(headers.getOrDefault("content-length","0"));
            // 12 s of mono PCM16 plus Base64, WAV header and the JSON-RPC envelope.
            if(size<1 || size>512*1024 || headers.containsKey("transfer-encoding")
                    || !headers.getOrDefault("content-type","").split(";")[0].trim().equalsIgnoreCase("application/json")){
                respond(out,"400 Bad Request",null);
                return;
            }
            byte[] body=new byte[size];
            new DataInputStream(in).readFully(body);
            JSONObject reply=rpc(new JSONObject(new String(body,StandardCharsets.UTF_8)),client.getInetAddress().getHostAddress());
            if(active()) respond(out,reply==null?"202 Accepted":"200 OK",reply);
        }catch(IOException | JSONException | NumberFormatException ignored){
        }finally{
            synchronized(this){ clients.remove(socket); }
        }
    }

    private void exchangeVoice(Socket client,InputStream in,OutputStream out,Map<String,String> headers) throws IOException {
        VoiceSession s=viewer();
        if(s==null || !s.matches(client.getInetAddress().getHostAddress(),headers.get("x-fieldlens-voice"))){
            respond(out,"403 Forbidden",null);return;
        }
        String action=headers.getOrDefault("x-voice-action","");
        int size=Integer.parseInt(headers.getOrDefault("content-length","-1"));
        int id=Integer.parseInt(headers.getOrDefault("x-voice-id","0"));
        if(size<0 || size>VoiceSession.LIMIT || size%2!=0 || headers.containsKey("transfer-encoding") ||
            !"application/octet-stream".equals(headers.get("content-type")) ||
            !("poll".equals(action) || size==0 && ("join".equals(action) || "end".equals(action)))){
            respond(out,"400 Bad Request",null);return;
        }
        byte[] pcm=new byte[size];
        new DataInputStream(in).readFully(pcm);
        FutureTask<VoiceSession.Reply> task=new FutureTask<>(()->host.voice(this,s,action,id,pcm));
        main.post(task);
        try{
            VoiceSession.Reply response=task.get(2,TimeUnit.SECONDS);
            if(response==null || !active() || viewer()!=s){respond(out,"410 Gone",null);return;}
            String head="HTTP/1.1 200 OK\r\nConnection: close\r\nCache-Control: no-store\r\n"
                +"Content-Type: application/octet-stream\r\nX-Voice-State: "+response.state
                +"\r\nX-Voice-Id: "+response.id+"\r\nContent-Length: "+response.data.length+"\r\n\r\n";
            out.write(head.getBytes(StandardCharsets.US_ASCII));
            out.write(response.data);out.flush();
        }catch(InterruptedException e){Thread.currentThread().interrupt();}
        catch(ExecutionException | TimeoutException e){respond(out,"503 Service Unavailable",null);}
        finally{main.removeCallbacks(task);}
    }

    private static JSONObject tool(String name,String description,boolean needsDevice) throws JSONException {
        JSONObject props=new JSONObject();
        JSONObject schema=new JSONObject().put("type","object").put("properties",props).put("additionalProperties",false);
        if(needsDevice){
            props.put("device_id",new JSONObject().put("type","string").put("enum",new JSONArray().put("phone")));
            schema.put("required",new JSONArray().put("device_id"));
        }
        if("take_photo".equals(name)){
            props.put("roi",new JSONObject().put("type","array").put("minItems",4).put("maxItems",4)
                .put("items",new JSONObject().put("type","integer").put("minimum",0).put("maximum",1920))
                .put("description","可选局部高清 [左,上,右,下]，按 1920×1080 正向全图，右下不含。"));
            props.put("screen_detail",new JSONObject().put("type","boolean").put("default",true)
                .put("description","优化屏幕细字。false 关闭分区选焦与文字增强，保留常规拍照作对照。"));
            props.put("focus_diopters",new JSONObject().put("type","number").put("minimum",0)
                .put("description","仅本次手动指定对焦距离，单位屈光度，0 为无穷远。不能与对焦坐标同时使用。"));
            props.put("focus_x",integerSchema(0,FrameMath.WIDTH-1,"与 focus_y 一起传，在正向 1920×1080 全幅坐标处重新自动对焦"));
            props.put("focus_y",integerSchema(0,FrameMath.HEIGHT-1,"与 focus_x 一起传，单位为全幅图像像素"));
            props.put("zoom",new JSONObject().put("oneOf",new JSONArray()
                .put(new JSONObject().put("type","number").put("minimum",1).put("maximum",2))
                .put(new JSONObject().put("type","string").put("enum",new JSONArray().put("auto"))))
                .put("description","本张照片的相机数字变焦倍数，1 至 2 或 auto 自动尽量保留屏幕四角。不改变取景倍率。"));
            props.put("hd",new JSONObject().put("type","boolean").put("default",false)
                .put("description","传感器尺寸足够时返回 3840×2160，实际尺寸见 width、height"));
        }else if("switch_camera".equals(name)){
            props.put("facing",new JSONObject().put("type","string").put("enum",new JSONArray().put("front").put("back")));
            schema.getJSONArray("required").put("facing");
        }else if(AgentVoice.isTool(name)){
            props.put("call_id",new JSONObject().put("type","string").put("description","持续通话传 call 返回的凭据，可信电脑单次 speak、listen 可省略"));
            if(name.equals("hangup"))schema.getJSONArray("required").put("call_id");
            if(name.equals("speak")){
                props.put("text",new JSONObject().put("type","string").put("minLength",1).put("maxLength",160));
                props.put("wav",new JSONObject().put("type","string").put("maxLength",517464));
                props.put("pcm16",new JSONObject().put("type","string").put("maxLength",512000));
                JSONArray choices=new JSONArray();
                for(String key:new String[]{"text","wav","pcm16"})
                    choices.put(new JSONObject().put("required",new JSONArray().put(key)));
                schema.put("oneOf",choices);
            }
            if(name.equals("listen")){
                props.put("seconds",integerSchema(1,12,"最长收听秒数，默认 5"));
                props.put("format",new JSONObject().put("type","string").put("enum",new JSONArray().put("auto").put("audio").put("text"))
                    .put("description","auto 优先设备离线识别，不可用时返回 WAV 供调用端识别。text 仅设备离线识别。"));
            }
            if(name.equals("call")){
                props.put("pcm16",new JSONObject().put("type","string").put("description","可选回传音频，Base64 小端单声道 16 kHz PCM16，每次不超过 250 ms"));
                props.put("receive",new JSONObject().put("type","boolean").put("description","接听后请求最近一帧 PCM16，仅实时客户端使用"));
            }
        }
        boolean observe="act_and_observe".equals(name);
        if(observe){
            props.put("input_guard",new JSONObject().put("type","string").put("minLength",1).put("maxLength",96)
                .put("description","可选，原样传入上帧 input_guard。其他输入、重新共享或目标断开后失效。"));
            props.put("action",new JSONObject().put("type","string").put("enum",new JSONArray()
                .put("move_pointer").put("click_pointer").put("scroll_pointer").put("drag_pointer")
                .put("move_pointer_right").put("wiggle_pointer").put("key").put("text")));
            props.put("key",new JSONObject().put("type","string").put("minLength",1).put("maxLength",12)
                .put("description","单个美式键位或 Enter、Tab、Esc、Space、Backspace、Delete、Left/Right/Up/Down、Home、End、PageUp/Down、Insert、F1-F12 等。字母大小写不代表 Shift。"));
            props.put("modifiers",new JSONObject().put("type","array").put("uniqueItems",true).put("maxItems",4)
                .put("items",new JSONObject().put("type","string").put("enum",new JSONArray().put("ctrl").put("shift").put("alt").put("meta")))
                .put("description","仅 key 可选，meta 对应 Win 或 Command；释放所有按键后返回。"));
            props.put("text",new JSONObject().put("type","string").put("minLength",1).put("maxLength",InputReports.MAX_TEXT)
                .put("pattern","^[ -~]+$").put("description","美式布局可打印 ASCII，保留大小写，不自动回车。"));
            props.put("speed",new JSONObject().put("type","string").put("enum",textSpeeds())
                .put("description","仅 text 可选，每次默认 normal。normal、fast、turbo 分别按 52、24、16 毫秒调度，实际速度取决于设备。提速前请先在目标输入框核对。"));
            schema.getJSONArray("required").put("action");
            props.put("detail",new JSONObject().put("type","string")
                .put("enum",new JSONArray().put("photo").put("preview").put("none"))
                .put("description","省略时自动选档。preview 快速定位，photo 普通照片，none 仅动作摘要。"));
            int limit=InputGesture.MAX_DISTANCE;
            props.put("dx",integerSchema(-limit,limit,"向右为正，向左为负"));
            props.put("dy",integerSchema(-limit,limit,"向下为正，向上为负"));
            props.put("button",new JSONObject().put("type","string")
                .put("enum",new JSONArray().put("left").put("right").put("middle")));
            props.put("count",integerSchema(1,2,"1 单击，2 双击，默认单击"));
            props.put("ticks",integerSchema(-127,127,"滚轮刻度，正数向上，负数向下"));
        }
        return new JSONObject().put("name",name).put("description",description).put("inputSchema",schema);
    }
    private static JSONArray textSpeeds(){
        return new JSONArray().put("normal").put("fast").put("turbo");
    }
    private static JSONObject integerSchema(int min,int max,String description) throws JSONException {
        return new JSONObject().put("type","integer").put("minimum",min).put("maximum",max)
            .put("description",description);
    }
    private static int integer(JSONObject args,String key){
        Object value=args.opt(key);
        if(!(value instanceof Integer))throw new IllegalArgumentException(key+" 必须为整数");
        return (Integer)value;
    }
    private static InputGesture input(String name, JSONObject args){
        if(args.has("speed") && (!"text".equals(name) || !(args.opt("speed") instanceof String)))
            throw new IllegalArgumentException("仅 text 动作可指定 speed 字符串");
        switch(name){
            case "text":
                if(args.length()!=(args.has("speed")?3:2) || !(args.opt("text") instanceof String))
                    throw new IllegalArgumentException("text 动作需要 text 字符串，可选 speed");
                return InputGesture.text(args.optString("text"),args.optString("speed","normal"));
            case "key":
                boolean hasModifiers=args.has("modifiers");
                if(args.length()!=(hasModifiers?3:2) || !(args.opt("key") instanceof String))
                    throw new IllegalArgumentException("key 动作需要 key 键名，可选 modifiers 数组");
                int mask=0;
                if(hasModifiers){
                    JSONArray keys=args.optJSONArray("modifiers");
                    if(keys==null || keys.length()>4)throw new IllegalArgumentException("modifiers 应为不重复的修饰键数组");
                    for(int i=0;i<keys.length();i++){
                        int bit=InputGesture.modifier(keys.optString(i));
                        if((mask&bit)!=0)throw new IllegalArgumentException("modifiers 不能重复");
                        mask|=bit;
                    }
                }
                return InputGesture.key(args.optString("key"),mask);
            case "move_pointer":
            case "drag_pointer":
                if(args.length()==3)return InputGesture.move(integer(args,"dx"),integer(args,"dy"),name.equals("drag_pointer"));
                break;
            case "scroll_pointer":
                if(args.length()==2)return InputGesture.scroll(integer(args,"ticks"));
                break;
            case "click_pointer":
                boolean hasCount=args.has("count");
                if(args.length()==(hasCount?3:2))return InputGesture.click(args.optString("button"),hasCount?integer(args,"count"):1);
                break;
            case "move_pointer_right":
                if(args.length()==1)return InputGesture.move(120,0,false);
                break;
            case "wiggle_pointer":
                if(args.length()==1)return InputGesture.wiggle();
                break;
        }
        throw new IllegalArgumentException("请按 tools/list 的参数说明调用键鼠工具");
    }

    private JSONObject rpc(JSONObject msg,String peer) throws JSONException {
        if(!"2.0".equals(msg.optString("jsonrpc"))) throw new JSONException("jsonrpc");
        if(!msg.has("id")) return null;
        JSONObject response=new JSONObject().put("jsonrpc","2.0").put("id",msg.get("id"));
        JSONObject args=msg.optJSONObject("params");
        if(args==null) args=new JSONObject();
        JSONObject result=new JSONObject();
        switch(msg.optString("method")){
            case "initialize":
                String requested=args.optString("protocolVersion");
                String version=Arrays.asList("2025-11-25","2025-06-18","2025-03-26").contains(requested)?requested:"2025-11-25";
                result.put("protocolVersion",version).put("capabilities",new JSONObject().put("tools",new JSONObject()))
                    .put("serverInfo",new JSONObject().put("name",tail==null?"FieldLens LAN":"FieldLens Tailcat").put("title",appName).put("version",appVersion))
                    .put("instructions","先调用 devices，设备 ID 为 phone。用 act_and_observe 操作键鼠，keyboard 就绪才可发按键或文本。观察失败先拍照核对，勿重发。可信电脑可直接 speak、listen。持续通话先 call，若 pending 则等手机接听，后续传 call_id，结束用 hangup。");
                break;
            case "ping": break;
            case "tools/list":
                result.put("tools",new JSONArray()
                    .put(tool("devices","检查相机、pointer 和 keyboard。键鼠共用 MCP 接入范围，发键前确认 keyboard 为 true。",false))
                    .put(tool("live_preview","返回本次共享的实时视频预览页和 MJPEG 地址。用浏览器打开 url，可全屏并叠加网格调整支架。",true))
                    .put(tool("switch_camera","切到 front 前置或 back 后置，等待镜头就绪。已在目标镜头时不重复切换。",true))
                    .put(tool("call","不传 call_id 时可信电脑自动接通，其他设备需手机接听。带 call_id 查询状态或双向交换音频。等待 30 秒，接通后空闲 90 秒失效。",true))
                    .put(tool("speak","只传 wav、pcm16 或 text 之一。音频用 Base64，16 kHz 单声道小端 PCM16，最长 12 秒。text 需本机离线合成。播放结束后返回。",true))
                    .put(tool("listen","收听一次。format=audio 返回 MCP 音频块，其 data 可直接传给 speak 的 wav。不保存录音。",true))
                    .put(tool("hangup","结束本次 MCP 通话，立即取消播报和收听。",true))
                    .put(tool("take_photo","拍摄 JPEG。读小字优先 hd=true，稳定取景时按镜头能力分区选焦。可指定点自动对焦或单次手动调焦。",true))
                    .put(tool("act_and_observe","移动或拖动用 dx、dy（相对 HID 计数），点击用 button 和可选 count，滚动用 ticks。keyboard 就绪后用 key 和可选 modifiers 发按键（如 Ctrl+F），用 text 输入短文本。先确认焦点。默认返回操作后照片，sent 仅表示已发送，需核对效果。",true)));
                break;
            case "tools/call": result=call(args,peer); break;
            default: return response.put("error",new JSONObject().put("code",-32601).put("message","Method not found"));
        }
        if(msg.optString("method").equals("tools/list"))CaptureTools.add(result.getJSONArray("tools"));
        return response.put("result",result);
    }

    private JSONObject call(JSONObject params,String peer) throws JSONException {
        String name=params.optString("name");
        JSONObject args=params.optJSONObject("arguments");
        JSONObject content=new JSONObject().put("type","text");
        JSONObject result=new JSONObject().put("content",new JSONArray().put(content));
        boolean action="act_and_observe".equals(name);
        Reply reply=new Reply(action && !(args!=null && "none".equals(args.opt("detail"))));
        try{
            if("devices".equals(name) || "live_preview".equals(name)){
                FutureTask<String> state=new FutureTask<>(()->host.readiness(peer));
                main.post(state);
                String[] flags=state.get(2,TimeUnit.SECONDS).split(" ");
                if("live_preview".equals(name)){
                    if(args==null || args.length()!=1 || !"phone".equals(args.opt("device_id")))
                        throw new IllegalArgumentException("请指定 device_id 为 phone");
                    if(!active() || !"1".equals(flags[0]) || !"1".equals(flags[1]))
                        throw new IllegalArgumentException("请在手机上开启 MCP 并等待相机就绪");
                    String url="http://"+authority+preview.path;
                    JSONObject links=new JSONObject().put("url",url).put("mjpeg_url",url+"live.mjpg");
                    content.put("text",links.toString());
                    return result.put("structuredContent",links);
                }
                boolean online=active();
                JSONObject phone=new JSONObject().put("device_id","phone").put("online",online)
                    .put("sharing",flags[0].equals("1")).put("camera",flags[1].equals("1")).put("pointer",flags[2].equals("1"))
                    // Keep the 0.11 client field. The selected transport admitted this connection.
                    .put("keyboard_allowed",online)
                    .put("text_speeds",textSpeeds())
                    .put("keyboard",online && flags[0].equals("1") && flags[1].equals("1") && flags[2].equals("1"))
                    .put("facing",flags[3]).put("network",tail==null?"wifi":"tailcat")
                    .put("voice",new JSONObject().put("microphone",flags[4]).put("on_device_asr",flags[5].equals("1"))
                    .put("tts",flags[6]).put("call",flags[7]).put("automatic",flags[8].equals("1")).put("speaker",flags[9]))
                    .put("prefocus",flags[10]);
                if(!"-".equals(flags[11]))phone.put("screen_corners",new JSONArray(flags[11]));
                phone.put("capture_file",new JSONObject(flags[12]));
                content.put("text",new JSONArray().put(phone).toString());
                return result;
            }
            if(args!=null && "phone".equals(args.opt("device_id"))){
                if("switch_camera".equals(name) || AgentVoice.isTool(name) || CaptureTools.handles(name)){
                    byte[] clip=null;
                    if("speak".equals(name)){
                        boolean wave=args.has("wav"), raw=args.has("pcm16");
                        if((wave?1:0)+(raw?1:0)+(args.has("text")?1:0)!=1)
                            throw new IllegalArgumentException("请只传 wav、pcm16、text 中的一项");
                        if(wave || raw)clip=AudioClip.decode(args.remove(wave?"wav":"pcm16"),wave,AudioClip.MAX);
                    }
                    byte[] audioIn=clip;
                    CompletableFuture<JSONObject> operation=new CompletableFuture<>();
                    main.post(()->host.direct(this,peer,name,args,audioIn,operation));
                    try{
                        JSONObject data=operation.get(42,TimeUnit.SECONDS);
                        if(data.has("error"))throw new IllegalArgumentException(data.getString("error"));
                        Object audio=data.remove("wav");
                        Object png=data.remove("png");
                        content.put("text",data.toString());
                        if(png!=null)result.getJSONArray("content").put(new JSONObject().put("type","image")
                            .put("mimeType","image/png").put("data",png));
                        if(audio!=null)result.getJSONArray("content").put(new JSONObject().put("type","audio")
                            .put("mimeType","audio/wav").put("data",audio));
                        return result.put("structuredContent",data);
                    }finally{operation.cancel(false);}
                }
                boolean photo="take_photo".equals(name);
                if(photo){
                    if(args.has("screen_detail")){
                        Object value=args.remove("screen_detail");
                        if(!(value instanceof Boolean))throw new IllegalArgumentException("screen_detail 应为布尔值");
                        reply.screenDetail=(Boolean)value;
                    }
                    if(args.has("focus_diopters")){
                        Object v=args.remove("focus_diopters");
                        if(!(v instanceof Number) || !(((Number)v).doubleValue()>=0) ||
                            args.has("focus_x") || args.has("focus_y"))
                            throw new IllegalArgumentException("手动对焦需要非负屈光度，不能与对焦坐标并用");
                        reply.diopters=((Number)v).floatValue();
                    }
                    if(args.has("zoom")){
                        Object value=args.remove("zoom");
                        if("auto".equals(value))reply.zoom=-1f;
                        else if(value instanceof Number && ((Number)value).doubleValue()>=1 && ((Number)value).doubleValue()<=2)
                            reply.zoom=((Number)value).floatValue();
                        else throw new IllegalArgumentException("zoom 应为 1 到 2 或 auto");
                    }
                    if(args.has("roi")){
                        JSONArray box=args.optJSONArray("roi");
                        if(box==null || box.length()!=4)throw new IllegalArgumentException("roi 需要四个坐标");
                        reply.roi=new int[4];
                        for(int i=0;i<4;i++){
                            if(!(box.opt(i) instanceof Integer))throw new IllegalArgumentException("roi 坐标须为整数");
                            reply.roi[i]=(Integer)box.opt(i);
                        }
                        if(!FrameMath.validRoi(reply.roi))throw new IllegalArgumentException("roi 应在 1920×1080 内且宽高为正");
                        args.remove("roi");
                        reply.hd=true;
                    }
                    if(args.has("hd")){
                        Object hd=args.remove("hd");
                        if(!(hd instanceof Boolean))throw new IllegalArgumentException("hd 应为布尔值");
                        reply.hd=(Boolean)hd;
                        if(!reply.hd && reply.roi!=null)throw new IllegalArgumentException("roi 需高清，省略 hd 即可");
                    }
                    if(args.has("focus_x") || args.has("focus_y")){
                        reply.focusX=integer(args,"focus_x");
                        reply.focusY=integer(args,"focus_y");
                        if(!FrameMath.validFocus(reply.focusX,reply.focusY))
                            throw new IllegalArgumentException("焦点坐标超出 1920×1080");
                        args.remove("focus_x");args.remove("focus_y");
                    }
                    if(args.length()!=1)throw new IllegalArgumentException("请检查拍照参数");
                    main.post(() -> host.requestLanPhoto(this,reply));
                }else{
                    if(!action)throw new IllegalArgumentException("未知工具，请查看 tools/list。键鼠动作请使用 act_and_observe");
                    if(!(args.opt("action") instanceof String))
                        throw new IllegalArgumentException("请指定 action");
                    reply.automatic=!args.has("detail");
                    if(args.has("detail")){
                        Object detail=args.remove("detail");
                        reply.quick="preview".equals(detail);
                        if(!reply.quick && !"photo".equals(detail) && !"none".equals(detail))
                            throw new IllegalArgumentException("detail 应为 photo、preview 或 none");
                    }
                    if(args.has("input_guard")){
                        Object token=args.remove("input_guard");
                        if(!(token instanceof String) || ((String)token).isEmpty() || ((String)token).length()>96)
                            throw new IllegalArgumentException("请从新画面获取 input_guard");
                        reply.inputGuard=(String)token;
                    }
                    InputGesture gesture=input((String)args.remove("action"),args);
                    main.post(() -> host.requestLanInput(this,gesture,reply));
                }
                byte[] data=reply.get(reply.observe?16:12,TimeUnit.SECONDS);
                if(data!=null && active()){
                    if(photo || reply.observe){
                        content.put("type","image").put("mimeType","image/jpeg").put("data",Base64.encodeToString(data,Base64.NO_WRAP));
                        if(reply.frame!=null){
                            JSONObject meta=new JSONObject(reply.frame);
                            result.put("structuredContent",meta);
                            if(!reply.hd && reply.roi==null && !closed &&
                                    meta.optDouble("zoom")==meta.optDouble("preview_zoom") &&
                                    (photo || reply.observe && CaptureTasks.Reference.actionFrame(meta,reply.event))){
                                captureReference=new CaptureTasks.Reference(capturePeer(peer),meta,data,!photo);
                            }
                        }
                        if(reply.observe)result.getJSONArray("content").put(new JSONObject().put("type","text").put("text",reply.frame));
                    }else{
                        content.put("text",reply.event==null?"已发送":reply.event.json);
                        if(reply.event!=null)result.put("structuredContent",new JSONObject(reply.event.json).put("queued_ms",reply.queuedMs));
                    }
                    return result;
                }
            }
        }catch(IllegalArgumentException e){
            content.put("text",e.getMessage());
            return result.put("isError",true);
        }catch(InterruptedException e){ Thread.currentThread().interrupt(); }
        catch(ExecutionException | TimeoutException ignored){}
        finally{ reply.cancel(false); }
        if(reply.event!=null){
            result.put("structuredContent",new JSONObject(reply.event.json));
            content.put("text","动作可能已生效，未取得结果。请先用 take_photo 核对，勿重复执行。"+reply.event.json);
        }else content.put("text","请检查工具、设备 ID、"+appName+"前台状态及相机或键鼠是否就绪");
        return result.put("isError",true);
    }
}
