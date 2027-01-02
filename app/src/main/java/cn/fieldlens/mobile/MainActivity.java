package cn.fieldlens.mobile;

import android.Manifest;
import android.app.*;
import android.bluetooth.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.*;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;
import org.json.JSONObject;
import java.util.concurrent.*;
import static cn.fieldlens.mobile.LensViews.*;

public final class MainActivity extends Activity implements StillCamera.Listener, LocalHid.Listener, LanMcp.Host {
    private static final int CAMERA_GRANT=11,BT_GRANT=12,PROBE_GRANT=13;
    private static final int SHOW_GRANT=14,MAKE_VISIBLE=15,SCAN_GRANT=16,SHARE_GRANT=17,RECONNECT_GRANT=18;
    private static final int AUDIO_GRANT=19;
    private static final int RED=0xffffa399;
    private Intercom intercom;
    private AgentVoice agent;
    private CompletableFuture<JSONObject> switching;
    private boolean wantFront;
    private final Runnable lensTimeout=()->finishLens("切换镜头超时，请核对当前镜头");
    private Button flip,mute,speaker,answer,hangup;
    private LinearLayout callBar;
    private TextView caller;
    private boolean muted,micPrompt,quiet;
    private String wifiVoice,voiceLocal;
    private VoiceSession permissionCall;
    private int permissionEpoch;
    private int pendingGrant,pendingPairSeconds;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ArrayList<Button> keyButtons=new ArrayList<>();
    private final Button[] modifierKeys=new Button[3];
    private InputLink hid;
    private SharedPreferences preferences;
    private boolean reconnectOnResume;
    private StillCamera camera;
    private LanMcp lan;
    private CaptureTasks files;
    private boolean openShareOnResume, directEnabled;
    private InputRun inputRun;
    private long lastSent;
    private Pending pending;
    private final InputGesture.Burst typingBurst=new InputGesture.Burst();
    private boolean tailMode,networkChosen,showInvite;
    private TailMemory tailMemory;
    private TailLink pausedLink,removedNotice;
    private String relayHost,tailState="",tailCode="",copiedInvite;
    private AlertDialog pairDialog;
    private final Runnable tailTick=this::pollTail;
    private final DeveloperPairing developer=new DeveloperPairing(this);
    private boolean sharing;
    private int targetEpoch;
    private CompletableFuture<byte[]> remotePhoto;
    private Button share,help;
    private TextView endpointStatus,serviceTitle,serviceState,hidState;
    private LinkIcon networkIcon,keyboardIcon;
    private LinearLayout serviceInfo;
    private LinearLayout tabs;
    private TextView battery,linkStatus,subtext,pairHelp,focusStatus;
    private LinearLayout root,header,panes,cameraSide,panel,mouseArea,keyArea,tools;
    private ScrollView scroll;
    private TextView keyboardHint;
    private FrameLayout lens;
    private TextureView preview;
    private Finder finder;
    private Pad pad;
    private Button capture,zoom,lock,grid,closeLocal,connect,switchHost,mouseTab,keyTab,left,right;
    private boolean wide,gridOn,keyboard,saving,resumed,requesting;
    private int mods;
    private Bitmap review;
    private byte[] picture;
    private String savedName;
    private Toast toast;
    private AlertDialog dialog;
    private AlertDialog guide;
    private TextView guidePrompt;
    private Button guideCopy;
    private final Runnable batteryTask=new Runnable(){
        @Override public void run(){
            if(!resumed)return;
            Intent i=registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if(i!=null){
                int pct=100*i.getIntExtra(BatteryManager.EXTRA_LEVEL,0)/Math.max(1,i.getIntExtra(BatteryManager.EXTRA_SCALE,100));
                int t=i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,-1);
                String details="电量 "+pct+"%"+(t>0?"   "+Math.round(t/10f)+"°C":"");
                battery.setText(details);
                battery.setContentDescription("电池"+details);
            }
            main.postDelayed(this,30000);
        }
    };
    private int dp(float v){return Math.round(v*getResources().getDisplayMetrics().density);}
    private LinearLayout box(boolean row){
        LinearLayout b=new LinearLayout(this);
        b.setOrientation(row?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        if(row)b.setGravity(Gravity.CENTER_VERTICAL);
        return b;
    }
    private TextView label(String text,float size,int color,boolean bold){
        TextView t=new TextView(this); t.setText(text);t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP,size);
        if(bold)t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setIncludeFontPadding(false);t.setGravity(Gravity.CENTER_VERTICAL);return t;
    }
    private GradientDrawable surface(int color,int radius,int edge){
        GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));
        if(edge!=0)d.setStroke(dp(1),edge);return d;
    }
    private void color(Button b,int background,int foreground,int edge){
        if(b.getTag()!=null && b.getTag().equals(background) && b.getCurrentTextColor()==foreground)return;
        b.setTag(background);b.setTextColor(foreground);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x3800b897),surface(background,9,edge),null));
    }
    private Button button(String title,View.OnClickListener click){
        Button b=new Button(this);b.setText(title);b.setAllCaps(false);b.setMinWidth(0);b.setMinimumWidth(0);
        b.setMinHeight(0);b.setMinimumHeight(0);b.setSingleLine(true);
        b.setGravity(Gravity.CENTER);b.setPadding(dp(4),0,dp(4),0);b.setStateListAnimator(null);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP,14);b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setAutoSizeTextTypeUniformWithConfiguration(10,14,1,TypedValue.COMPLEX_UNIT_SP);
        b.setFilterTouchesWhenObscured(true);
        color(b,BUTTON,INK,0);
        b.setOnClickListener(click);return b;
    }
    private void add(LinearLayout p,View child,int width,int height,float weight,int leading){
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(width<0?width:dp(width),height<0?height:dp(height),weight);
        if(p.getOrientation()==LinearLayout.HORIZONTAL)params.setMarginStart(dp(leading));else params.topMargin=dp(leading);
        p.addView(child,params);
    }
    private void enable(View v,boolean yes){v.setEnabled(yes);v.setAlpha(yes?1f:.52f);}
    private LinearLayout connectionRow(boolean network){
        LinearLayout row=box(true), info=box(false), line=box(true);
        LinkIcon icon=new LinkIcon(this,network);
        add(row,icon,32,32,0,0);
        TextView title=label(network?"MCP 与相机":"蓝牙键鼠",14,INK,true);
        TextView state=label("",11,SOFT,false);
        TextView detail=label("",12,SOFT,false);
        for(TextView t:new TextView[]{title,state,detail}){
            t.setSingleLine(true);t.setEllipsize(TextUtils.TruncateAt.END);
        }
        add(line,title,-2,-2,0,0);add(line,state,0,-2,1,8);
        info.setGravity(Gravity.CENTER_VERTICAL);
        add(info,line,-1,-2,0,0);add(info,detail,-1,-2,0,3);
        add(row,info,0,-1,1,10);
        if(network){
            networkIcon=icon;serviceTitle=title;serviceState=state;endpointStatus=detail;
            serviceInfo=info;
            info.setOnClickListener(v->chooseService());
            info.setBackground(new RippleDrawable(ColorStateList.valueOf(0x3069e4c2),null,surface(INK,6,0)));
            add(row,label("›",19,SOFT,false),12,38,0,2);
        }else{
            keyboardIcon=icon;hidState=state;linkStatus=detail;
        }
        add(panel,row,-1,51,0,0);
        return row;
    }
    private void alert(String text){
        if(!resumed)return;
        if(toast!=null)toast.cancel();
        toast=Toast.makeText(this,text,Toast.LENGTH_SHORT);toast.show();
    }
    @SuppressWarnings("deprecation")
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        hid=new InputLink(this,this);
        hid.manual=(kind,x,y,button)->{
            if(lan!=null && sharing){
                files.pause("manual_input");
                camera.interaction();cancelPending();
                lan.inputs.manual(kind,x,y,button,SystemClock.elapsedRealtime());
            }
        };
        preferences=getPreferences(MODE_PRIVATE);
        muted=preferences.getBoolean("muted",false);
        intercom=new Intercom(this::refreshVoice);
        agent=new AgentVoice(this,intercom,this::refreshVoice);
        if(!preferences.contains("restoreLegacyHost")){
            boolean upgraded=preferences.contains("lanMode") || preferences.contains("station");
            preferences.edit().putBoolean("restoreLegacyHost",upgraded).apply();
        }
        // Old VPN-only users must never be silently switched to open LAN sharing.
        boolean oldVpn=!preferences.getString("trustedPeer","").isEmpty();
        tailMemory=new TailMemory(this);
        tailMode=oldVpn || preferences.getBoolean("tailMode",false);
        networkChosen=oldVpn || preferences.getBoolean("networkChosen",preferences.contains("directEnabled") || preferences.contains("lanMode"));
        // Start on Tailcat for new installations and upgrades from LAN.
        // Subsequent explicit network choices are persistent.
        if(!networkChosen || !preferences.getBoolean("agentNetwork",false)){
            tailMode=true;networkChosen=true;
        }
        relayHost=preferences.getString("relayHost","");
        if(!preferences.contains("wifiVoice")){
            try(BufferedReader input=new BufferedReader(new InputStreamReader(getAssets().open("voice-pair"),"US-ASCII"))){
                String[] pair=input.readLine().split(",");
                if(pair.length==2 && DirectAccess.validPeer(pair[0]) && DirectAccess.validPeer(pair[1]))
                    preferences.edit().putString("voiceLocal",pair[0]).putString("wifiVoice",pair[1]).apply();
            }catch(IOException ignored){}
        }
        wifiVoice=preferences.getString("wifiVoice","");
        voiceLocal=preferences.getString("voiceLocal","");
        quiet=preferences.getBoolean("quiet",false);
        agent.setQuiet(quiet);
        // Legacy clients that never shared on the LAN must explicitly enable direct access once.
        directEnabled=networkChosen && !tailMode && preferences.getBoolean("directEnabled",preferences.getBoolean("lanMode",false));
        preferences.edit().remove("trustedPeer").putBoolean("agentNetwork",true).putBoolean("networkChosen",networkChosen).putBoolean("tailMode",tailMode).remove("station").remove("lanMode").putBoolean("directEnabled",directEnabled).apply();
        root=box(false);root.setBackgroundColor(BG);
        root.addOnLayoutChangeListener((v,l,t,r,bottom,ol,ot,or,ob)->{
            if(guide!=null && guide.isShowing() && (or-ol!=r-l || ob-ot!=bottom-t))sizeGuide();
        });
        root.setOnApplyWindowInsetsListener((v,insets)->{
            if(Build.VERSION.SDK_INT>=30){
                Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime());
                v.setPadding(bars.left,bars.top,bars.right,bars.bottom);
            }
            return insets;
        });
        if(Build.VERSION.SDK_INT>=30 && Build.VERSION.SDK_INT<35)getWindow().setDecorFitsSystemWindows(false);
        header=box(true);header.setPadding(dp(16),0,dp(14),0);
        ImageView brand=new ImageView(this);brand.setImageResource(R.drawable.lens);
        add(header,brand,28,28,0,0);
        add(header,label(getString(R.string.app_name),19,INK,true),-2,-1,0,8);
        focusStatus=label("",13,MINT,false);focusStatus.setSingleLine(true);
        focusStatus.setAutoSizeTextTypeUniformWithConfiguration(10,13,1,TypedValue.COMPLEX_UNIT_SP);
        add(header,focusStatus,0,-1,1,18);
        battery=label("",12,SOFT,false);battery.setSingleLine(true);battery.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        battery.setAutoSizeTextTypeUniformWithConfiguration(9,12,1,TypedValue.COMPLEX_UNIT_SP);
        add(header,battery,0,-1,1,5);
        flip=button("切前置",v->{if(review==null && !saving)switchLens();});
        add(header,flip,60,40,0,6);
        mute=button("启用麦克风",v->toggleMic());
        add(header,mute,57,40,0,5);
        speaker=button("静音",v->{
            quiet=!quiet;
            preferences.edit().putBoolean("quiet",quiet).apply();
            agent.setQuiet(quiet);refreshVoice();
        });
        add(header,speaker,57,40,0,5);
        help=button("使用帮助",v->showHelp());color(help,PANEL,INK,BORDER);
        add(header,help,64,40,0,6);
        add(root,header,-1,60,0,0);
        callBar=box(true);callBar.setPadding(dp(12),0,dp(12),0);
        callBar.setBackgroundColor(0xff16312f);
        caller=label("",13,INK,true);add(callBar,caller,0,-1,1,0);
        answer=button("接听",v->acceptVoice());color(answer,MINT,DARK,0);
        hangup=button("拒绝",v->{intercom.hangUp();refreshVoice();});color(hangup,0xff40272c,RED,0);
        add(callBar,answer,62,40,0,5);add(callBar,hangup,62,40,0,5);
        add(root,callBar,-1,52,0,0);
        scroll=new ScrollView(this);scroll.setVerticalScrollBarEnabled(false);
        scroll.addOnLayoutChangeListener((v,l,t,r,bottom,ol,ot,or,ob)->{
            if(wide && (or-ol!=r-l || ob-ot!=bottom-t)) v.post(this::fitWide);
        });
        add(root,scroll,-1,0,1,0);
        panes=box(false);panes.setGravity(Gravity.TOP);
        scroll.addView(panes,new ScrollView.LayoutParams(-1,-2));
        cameraSide=box(false);
        lens=new FrameLayout(this){
            @Override protected void onMeasure(int ws,int hs){
                int width=MeasureSpec.getSize(ws);
                super.onMeasure(ws,MeasureSpec.makeMeasureSpec(Math.round(width*9/16f),MeasureSpec.EXACTLY));
            }
        };
        lens.setBackground(surface(PANEL,13,0));lens.setClipToOutline(true);
        preview=new TextureView(this);finder=new Finder(this);
        lens.addView(preview,new FrameLayout.LayoutParams(-1,-1));lens.addView(finder,new FrameLayout.LayoutParams(-1,-1));
        camera=new StillCamera(this,preview,worker,this);
        files=new CaptureTasks(getCacheDir(),new FileHost(),worker);
        add(cameraSide,lens,-1,-2,0,0);
        tools=box(true);
        capture=button("仅本机取景",v->captureAction());
        color(capture,MINT,DARK,0);
        zoom=button("1×",v->{if(review!=null)clearReview();else {targetEpoch++;camera.cycleZoom();}});
        zoom.setContentDescription("切换取景倍率");
        lock=button("锁焦锁光",v->camera.toggleLock());
        grid=button("网格",v->{gridOn=!gridOn;refreshCamera();});
        closeLocal=button("关闭相机",v->{if(!sharing && !camera.busy())camera.stop();});
        add(tools,capture,0,48,1.7f,0);add(tools,zoom,0,48,.87f,8);
        add(tools,lock,0,48,1.45f,8);add(tools,grid,0,48,.85f,8);
        add(tools,closeLocal,0,48,1.35f,8);
        add(cameraSide,tools,-1,-2,0,10);
        subtext=label("",12,SOFT,false);subtext.setGravity(Gravity.CENTER);
        add(cameraSide,subtext,-1,-2,0,10);
        panel=box(false);panel.setBackground(surface(PANEL,14,0));panel.setPadding(dp(12),dp(5),dp(12),dp(10));
        LinearLayout service=connectionRow(true);
        share=button("开启 MCP",v->changeShare());
        add(service,share,78,40,0,5);
        View divider=new View(this);divider.setBackgroundColor(0xff30404e);add(panel,divider,-1,1,0,0);
        LinearLayout row=connectionRow(false);
        switchHost=button("换电脑",v->{if(hid.pairing())hid.stop();else permission(BT_GRANT);});
        add(row,switchHost,62,40,0,4);
        connect=button("选择电脑",v->{
            if(hid.active() && !hid.pairing()){hid.stop();alert("已断开蓝牙键鼠");}
            else if(!hid.active() && preferences.contains("hostAddress"))permission(RECONNECT_GRANT);
            else permission(BT_GRANT);
        });
        add(row,connect,78,40,0,6);
        pairHelp=label("在电脑上添加这部手机并核对配对码，完成后点「选择电脑」。",13,MINT,false);
        add(panel,pairHelp,-1,-2,0,8);
        tabs=box(true);tabs.setBackground(surface(0xff101821,10,0));tabs.setPadding(dp(3),dp(3),dp(3),dp(3));
        mouseTab=button("触控板",v->{keyboard=false;refreshHid();});
        keyTab=button("键盘",v->{keyboard=true;refreshHid();});
        add(tabs,mouseTab,0,34,1,0);add(tabs,keyTab,0,34,1,3);
        add(panel,tabs,-1,-2,0,6);
        mouseArea=box(false);pad=new Pad(this,hid);add(mouseArea,pad,-1,142,0,0);
        LinearLayout clicks=box(true);left=button("左键",v->hid.click(1));right=button("右键",v->hid.click(2));
        add(clicks,left,0,44,1,0);add(clicks,right,0,44,1,8);
        add(mouseArea,clicks,-1,-2,0,8);
        add(panel,mouseArea,-1,-2,0,8);
        keyArea=box(false);setupKeyboard();add(panel,keyArea,-1,-2,0,8);
        add(panes,cameraSide,-1,-2,0,0);add(panes,panel,-1,-2,0,0);
        adjust(getResources().getConfiguration());
        setContentView(root);
        refreshCamera();refreshHid();
    }
    private void setupKeyboard(){
        String[][] captions={{"Esc","Tab","↑","退格","回车"},{"Ctrl","←","↓","→","空格"},{"Shift","Alt","字母与符号","短文本"}};
        int[][] values={{41,43,82,42,40},{-1,80,81,79,44},{-2,-4,-8,-9}};
        for(int r=0;r<values.length;r++){
            LinearLayout row=box(true);
            for(int i=0;i<values[r].length;i++){
                final int k=values[r][i];
                Button b=button(captions[r][i],v->{
                    if(k==-9){showText();return;}
                    if(k==-8){letters();return;}
                    if(k<0){mods^=-k;refreshHid();return;}
                    hit(k);
                });
                if(k<0 && k>=-4)modifierKeys[Integer.numberOfTrailingZeros(-k)]=b;
                keyButtons.add(b);
                add(row,b,0,42,k==-8?1.65f:k==-9?1.35f:1,i==0?0:5);
            }
            add(keyArea,row,-1,-2,0,r==0?0:5);
        }
        keyboardHint=label("组合键只作用于下一次按键",12,SOFT,false);
        add(keyArea,keyboardHint,-1,20,0,7);
    }
    private void hit(int k){
        if(!hid.connected() || hid.busy())return;
        int m=mods;mods=0;hid.key(k,m);refreshHid();
    }
    private void adjust(Configuration c){
        wide=c.orientation==Configuration.ORIENTATION_LANDSCAPE && c.screenWidthDp>=560;
        header.getLayoutParams().height=dp(wide?48:60);
        focusStatus.setVisibility(wide?View.VISIBLE:View.GONE);
        battery.setVisibility(wide || c.screenWidthDp>=470?View.VISIBLE:View.GONE);
        // On narrow screens the status labels are hidden. Let the buttons share the space after the app name.
        for(Button b:new Button[]{flip,mute,speaker,help}){
            ((LinearLayout.LayoutParams)b.getLayoutParams()).weight=battery.getVisibility()==View.GONE?1:0;
        }
        help.setText(wide?"使用帮助":"帮助");
        keyboardHint.setVisibility(wide?View.GONE:View.VISIBLE);
        subtext.setVisibility(wide?View.GONE:View.VISIBLE);
        panes.setOrientation(wide?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        panes.setPadding(dp(16),dp(4),dp(16),dp(wide?6:18));
        LinearLayout.LayoutParams a=new LinearLayout.LayoutParams(wide?0:-1,-2,wide?1:0);
        LinearLayout.LayoutParams b=new LinearLayout.LayoutParams(wide?0:-1,-2,wide?1:0);
        if(wide)b.setMarginStart(dp(14));else b.topMargin=dp(12);
        cameraSide.setLayoutParams(a);panel.setLayoutParams(b);
        ViewGroup.LayoutParams ph=pad.getLayoutParams();
        ph.height=dp(wide?Math.max(84,Math.min(160,c.screenHeightDp-292)):Math.max(114,Math.min(194,c.screenHeightDp-622)));
        pad.setLayoutParams(ph);
        preview.post(this::fitWide);
        preview.post(camera::transform);
    }
    private void fitWide(){
        if(!wide || scroll.getWidth()==0 || scroll.getHeight()<dp(190))return;
        int remaining=scroll.getHeight()-dp(70);
        int width=Math.min((scroll.getWidth()-dp(46))/2,Math.max(dp(246),remaining*16/9));
        LinearLayout.LayoutParams leftPane=(LinearLayout.LayoutParams)cameraSide.getLayoutParams();
        if(leftPane.width!=width){
            leftPane.width=width;leftPane.weight=0;cameraSide.setLayoutParams(leftPane);
        }
        int height=FrameMath.bound(scroll.getHeight()-dp(234),dp(60),dp(205));
        ViewGroup.LayoutParams track=pad.getLayoutParams();
        if(track.height!=height){track.height=height;pad.setLayoutParams(track);}
    }
    @Override public void onConfigurationChanged(Configuration newConfig){
        files.pause("orientation_changed");
        cancelPending();
        camera.interaction();
        if(inputRun!=null && inputRun.watch!=null)inputRun.finish(false);
        if(remotePhoto!=null){camera.discardPending();remotePhoto.complete(null);remotePhoto=null;}
        super.onConfigurationChanged(newConfig);adjust(newConfig);refreshCamera();
    }
    private void refreshCamera(){
        boolean collecting=files!=null && files.busy();
        boolean taking=camera.busy() || observing() || collecting, running=camera.active(), live=camera.ready(), photo=review!=null;
        capture.setText(photo?(saving?"正在保存…":savedName==null?"保存到相册":"已保存"):taking?camera.progress():live?"拍照":running?"启动中…":"仅本机取景");
        color(capture,photo || live?MINT:BUTTON,photo || live?DARK:INK,0);
        enable(capture,photo?!saving && savedName==null:!running || (live && (!taking || camera.prefocusing())));
        String z=camera.zoom()==1?"1×":camera.zoom()==2?"2×":String.format(Locale.ROOT,"%.1f×",camera.zoom());
        zoom.setText(photo?"返回取景":z);
        zoom.setContentDescription(photo?"返回取景":"切换取景倍率，当前"+z);
        enable(zoom,photo?!saving:camera.canZoom() && live && !taking);
        zoom.setVisibility(running || photo?View.VISIBLE:View.GONE);
        lock.setVisibility(!photo && running?View.VISIBLE:View.GONE);
        grid.setVisibility(lock.getVisibility());
        closeLocal.setVisibility(!photo && running && !sharing?View.VISIBLE:View.GONE);
        enable(closeLocal,!taking);
        enable(lock,live && !taking && camera.canLock());
        lock.setText(camera.locked()?"解锁":!running?"锁焦锁光":camera.lockName());
        color(lock,camera.locked()?DARK:BUTTON,camera.locked()?MINT:INK,0);
        color(grid,gridOn?DARK:BUTTON,gridOn?MINT:INK,0);
        enable(grid,live&&!taking);
        String framing=camera.screen()==null?"请让屏幕四角入镜":camera.focused()?"已框选 · 已合焦":"已框选屏幕";
        if(camera.locked())framing=camera.screen()==null?"已手动锁定":"已框选 · 手动锁定";
        String caption=photo?review.getWidth()+" × "+review.getHeight()+"  ·  "+((picture.length+1023)/1024)+" KB":live?framing:running?"正在切换或启动相机":"相机已关闭";
        String status=photo?"照片预览":live?framing:running?"正在取景":"开启 MCP 后自动取景";
        focusStatus.setText(status);
        focusStatus.setTextColor(live && !photo && camera.screen()!=null?MINT:SOFT);
        finder.state(review,live,gridOn,caption,camera.screen());
        subtext.setText(photo?(savedName==null?"双指放大查看，返回后丢弃未保存的照片":"已保存到相册  /  FieldLens"):
            live?framing+"  ·  音量键拍照":status);
        if(collecting){
            capture.setText("停止采集");color(capture,RED,DARK,0);enable(capture,true);
            subtext.setText(files.label());
        }
        showConnection();
        flip.setVisibility(running && !photo?View.VISIBLE:View.GONE);
        flip.setText(camera.front()?"切后置":"切前置");
        flip.setContentDescription(camera.front()?"前置取景，切换到后置相机":"后置取景，切换到前置相机");
        enable(flip,camera.canSwitch() && !observing() && !collecting);
        refreshVoice();
        if(hid!=null)power();
    }
    private boolean micGranted(){
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED;
    }
    private VoiceSession viewer(){
        if(agent.session()!=null)return agent.session();
        return lan==null?null:lan.viewer();
    }
    private String autoPeer(){
        if(tailMode)return "";
        return voiceLocal.isEmpty() || lan!=null && voiceLocal.equals(lan.localAddress())?wifiVoice:"";
    }
    private boolean trusted(String ip){
        if(tailMode)return lan!=null && lan.tail!=null && lan.tail.agent();
        return !ip.isEmpty() && ip.equals(autoPeer());
    }
    private void requestInitialMic(){
        if(!micGranted() && !muted && !preferences.getBoolean("micAsked",false) &&
                resumed && !requesting && hasWindowFocus() && camera.ready() && sharing){
            preferences.edit().putBoolean("micAsked",true).apply();
            askForMic(null);
        }
    }
    private void toggleMic(){
        if(!micGranted()){askForMic(null);return;}
        muted=!muted;
        preferences.edit().putBoolean("muted",muted).apply();
        refreshVoice();
    }
    private void askForMic(VoiceSession incoming){
        if(requesting || !resumed)return;
        permissionCall=incoming;permissionEpoch=incoming==null?0:incoming.epoch();
        requesting=micPrompt=true;
        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},AUDIO_GRANT);
    }
    private void acceptVoice(){
        VoiceSession s=viewer();
        if(s==null || !s.pending())return;
        if(!micGranted() && !muted){askForMic(s);return;}
        s.accept(s.epoch(),SystemClock.elapsedRealtime());refreshVoice();
    }
    private void refreshVoice(){
        if(isDestroyed() || camera==null)return;
        VoiceSession s=viewer();
        // The permission result may precede window focus. Keep the call pending until both arrive.
        if(micPrompt && !requesting && resumed && hasWindowFocus()){
            micPrompt=false;
            if(permissionCall!=null && permissionCall==s && permissionEpoch==s.epoch()){
                if(micGranted())s.accept(permissionEpoch,SystemClock.elapsedRealtime());
                else intercom.hangUp();
            }
            permissionCall=null;
        }
        agent.sync(muted || !micGranted());
        s=viewer();
        boolean permission=micGranted(), live=camera.active() && review==null;
        intercom.configure(s,live && camera.ready() && resumed && hasWindowFocus() && permission && !muted && !agent.recognizing());
        mute.setVisibility(live?View.VISIBLE:View.GONE);
        speaker.setVisibility(live?View.VISIBLE:View.GONE);
        speaker.setText(quiet?"开声":"静音");
        speaker.setContentDescription(quiet?"恢复小爪机扬声器":"将小爪机扬声器静音，仍可传音");
        color(speaker,quiet?0xff40272c:BUTTON,quiet?RED:INK,0);
        mute.setText(!permission?"授权开麦":muted?"开麦":intercom.failed()?"麦异常":"闭麦");
        if(live && sharing && camera.ready()){
            agent.prepare();
            if(!permission && !micPrompt && !preferences.getBoolean("micAsked",false))main.post(this::requestInitialMic);
        }
        mute.setContentDescription(!permission?"允许麦克风权限":muted?"麦克风已关闭，点按恢复":"闭麦，停止麦克风采集");
        color(mute,muted?0xff40272c:BUTTON,muted?RED:intercom.ready()?MINT:INK,0);
        boolean pending=s!=null && s.pending(), talking=s!=null && s.connected();
        callBar.setVisibility(pending || talking?View.VISIBLE:View.GONE);
        main.removeCallbacks(checkVoice);
        if(pending || talking){
            answer.setVisibility(pending?View.VISIBLE:View.GONE);
            hangup.setText(pending?"拒绝":"挂断");
            String kind=s.agent?"智能体":"网页";
            String callerName=tailMode?"Tailcat "+tailCode:s.peer;
            caller.setText(pending?kind+"对讲请求  "+s.token.substring(0,4)+"\n"+callerName+" · 接听后传音":
                s.agent?kind+" · "+(!agent.phase().isEmpty()?agent.phase():muted?"已闭麦":!permission?"麦克风未授权":"已接通")+"   "+callerName:
                "对讲中 · "+(intercom.ready()?"正在传音":"已闭麦")+"   "+callerName);
            main.postDelayed(checkVoice,1000);
        }
    }
    private final Runnable checkVoice=new Runnable(){
        @Override public void run(){
            VoiceSession s=viewer();
            if(s==null || s.expire(SystemClock.elapsedRealtime())){
                intercom.hangUp();refreshVoice();
            }else if(s.pending() || s.connected())main.postDelayed(this,1000);
        }
    };
    @Override public VoiceSession.Reply voice(LanMcp source,VoiceSession s,String action,int id,byte[] pcm){
        if(source!=lan || viewer()!=s || !sharing || !camera.active())return null;
        long now=SystemClock.elapsedRealtime();
        if("join".equals(action)){
            if(!visibleForAgent() || !s.join(now))return null;
            id=s.epoch();
            if(trusted(s.peer))s.accept(id,now);
            refreshVoice();
        }else if(!s.poll(id,now)){
            if(!s.pending() && !s.connected()){intercom.hangUp();refreshVoice();}
            return null;
        }else if("end".equals(action)){
            intercom.hangUp();refreshVoice();return null;
        }
        if(s.pending())return new VoiceSession.Reply("pending",id,new byte[0]);
        if(!visibleForAgent() || !s.connected())return null;
        intercom.play(s,id,pcm);
        boolean send=intercom.ready();
        return new VoiceSession.Reply(send?"live":"muted",id,send?s.drain(id):new byte[0]);
    }
    private void refreshHid(){
        boolean active=hid.active(),enabled=hid.connected()&&!hid.busy();
        showConnection();
        boolean canReconnect=!active && preferences.contains("hostAddress");
        switchHost.setVisibility(canReconnect || hid.pairing()?View.VISIBLE:View.GONE);
        switchHost.setText(hid.pairing()?"取消等待":"换电脑");
        linkStatus.setText(canReconnect?"上次 · "+preferences.getString("hostLabel",""):!active?"选择一台电脑开始操作":hid.state());
        hidState.setText(hid.connected()?(hid.busy()?"发送中":"已连接"):active?"":"未连接");
        hidState.setTextColor(hid.connected()?MINT:SOFT);
        keyboardIcon.setActivated(hid.connected());
        boolean disconnect=active&&!hid.pairing();
        if(hid.pairing())pairHelp.setText("在电脑上添加这部手机并核对配对码，完成后点「选择电脑」。");
        pairHelp.setVisibility(hid.pairing()?View.VISIBLE:View.GONE);
        connect.setText(hid.connected()?"断开键鼠":disconnect?"取消连接":canReconnect?"重连":"选择电脑");
        color(connect,disconnect?BUTTON:0xff163d38,disconnect?INK:MINT,0);
        mouseArea.setVisibility(!keyboard?View.VISIBLE:View.GONE);
        keyArea.setVisibility(keyboard?View.VISIBLE:View.GONE);
        mouseTab.setSelected(!keyboard);keyTab.setSelected(keyboard);
        color(mouseTab,keyboard?0xff101821:0xff1b3e3e,keyboard?SOFT:MINT,0);
        color(keyTab,!keyboard?0xff101821:0xff1b3e3e,!keyboard?SOFT:MINT,0);
        if(!enabled){mods=0;pad.release();}
        enable(left,enabled);enable(right,enabled);pad.invalidate();
        for(Button b:keyButtons)enable(b,enabled);
        for(int i=0;i<modifierKeys.length;i++){
            boolean on=(mods & (1<<i))!=0;
            color(modifierKeys[i],on?MINT:BUTTON,on?DARK:INK,0);
        }
        power();
    }
    private void power(){
        boolean on=camera.active()||hid.active()||review!=null;
        if(on && resumed)getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
    private void showConnection(){
        boolean viewing=lan!=null && lan.previewing();
        boolean local=!sharing && camera.active();
        serviceTitle.setText(tailMode?"Tailcat MCP":"MCP 与相机");
        serviceState.setText(!sharing?(local?"仅本机":"已关闭"):review!=null?"已暂停":viewing?"预览中":"已开启");
        serviceState.setTextColor(sharing && review==null?MINT:SOFT);
        networkIcon.setActivated(sharing && review==null);
        endpointStatus.setText(lan!=null?(tailMode?tailState:lan.url()):local?"相机已打开，未共享":
            tailMode?(tailMemory.present()?"已保留连接 · 开启后自动重连":"开启后到帮助复制连接信息"):"点击选择网络或复制地址");
        serviceInfo.setContentDescription(serviceTitle.getText()+"，"+serviceState.getText()+"，"+endpointStatus.getText()+"，连接设置");
        share.setText(sharing?"关闭 MCP":"开启 MCP");
        share.setContentDescription(share.getText()+(sharing?"，同时关闭相机":"，同时开启相机"));
        color(share,sharing?BUTTON:0xff163d38,sharing?INK:MINT,0);
    }
    private void changeShare(){
        if(sharing){
            closeShare();
            alert(tailMode && tailMemory.present()?"MCP 和相机已关闭，连接已保留":"MCP 和相机已关闭");
            return;
        }
        if(review!=null || camera.busy() || saving){alert("请先返回取景");return;}
        if(!networkChosen){chooseNetwork();return;}
        permission(SHARE_GRANT);
    }
    boolean startDeveloperPairing(boolean workstation){
        if(!resumed || !networkChosen || !tailMode || !relayHost.isEmpty() || requesting ||
                saving || review!=null || !tailCode.isEmpty() ||
                checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)return false;
        if(workstation && !hasWindowFocus() || lan!=null && lan.tail!=null && lan.tail.agent())return false;
        if(lan==null){
            if(!hasWindowFocus() || camera.busy())return false;
            changeShare();
        }
        if(!sharing || lan==null || lan.tail==null)return false;
        String state=lan.tail.status();
        if(!"starting".equals(state) && !"waiting".equals(state))return false;
        if(workstation)showInvite=false;
        alert(workstation?"正在验证绑定开发机的本次连接":"正在向已授权的调试电脑传码，请在手机核对指纹");
        return true;
    }
    private void closeShare(){
        if(resumed && lan!=null && lan.tail!=null && lan.tail.pause())pausedLink=lan.tail;
        suspendShare();
        clearInvite();
    }
    private void stopNotices(){
        if(pausedLink!=null){pausedLink.close();pausedLink=null;}
        if(removedNotice!=null){removedNotice.close();removedNotice=null;}
    }
    private void deliverRemoval(){deliverRemoval(null);}
    private void deliverRemoval(TailLink retired){
        if(!resumed || !tailMode || removedNotice!=null || !tailMemory.pendingRemoval()){
            if(retired!=null)retired.close();
            return;
        }
        try{
            removedNotice=TailLink.notifyRemoval(tailMemory,retired,notice->main.post(()->{
                if(removedNotice!=notice)return;
                notice.close();removedNotice=null;
                tailMemory.acknowledged();
            }));
        }catch(IOException ignored){if(retired!=null)retired.close();}
    }
    private void manageConnection(){
        boolean saved=tailMemory.present();
        String status=!tailMode?"正在使用局域网":!sharing?"MCP 已关闭":tailState;
        String detail=saved?"已保存一条 Tailcat 连接或邀请。关闭 MCP 会保留它，重新开启后原电脑可以自动重连。\n\n"+
            "移除后原电脑立即失去访问权限，未使用的邀请也会失效。再次连接需要新的邀请。":
            tailMemory.pendingRemoval()?"已移除连接。原电脑无法访问。双方在线时会通知电脑停止重试。":
            "没有已保存的 Tailcat 连接。首次连接请在帮助中复制给 Agent。";
        AlertDialog.Builder menu=new AlertDialog.Builder(this).setTitle("连接管理")
            .setMessage(status+"\n"+(relayHost.isEmpty()?"公共 DERP":relayHost)+"\n\n"+detail)
            .setNegativeButton("返回",null);
        if(saved)menu.setPositiveButton("移除连接",(d,w)->removeConnection());
        show(menu);
        if(saved)dialog.getButton(DialogInterface.BUTTON_POSITIVE).setTextColor(RED);
    }
    private void removeConnection(){
        boolean reopen=tailMode && sharing;
        if(reopen)closeShare();
        if(removedNotice!=null){removedNotice.close();removedNotice=null;}
        clearInvite();
        try{tailMemory.remove();}
        catch(IOException e){alert(e.getMessage());return;}
        TailLink retired=pausedLink;pausedLink=null;
        deliverRemoval(retired);
        if(reopen && resumed && !requesting && !isFinishing())permission(SHARE_GRANT);
        showConnection();refreshGuidePrompt();
        alert("已移除连接，原电脑无法再接入");
    }
    private void suspendShare(){
        developer.clear();
        if(files!=null)files.pause("sharing_ended");
        cancelPending();
        sharing=false;
        agent.end();
        finishLens("共享已停止");
        if(inputRun!=null)inputRun.finish(false);
        main.removeCallbacks(tailTick);
        // Switching to chat to paste a pending invitation is a pause.
        if(lan!=null && lan.tail!=null && !lan.tail.agent())clearInvite();
        tailCode="";tailState="";showInvite=false;
        if(pairDialog!=null){pairDialog.dismiss();pairDialog=null;}
        boolean wasLan=lan!=null;
        if(wasLan){lan.inputs.clear();lan.stop();lan=null;}
        refreshGuidePrompt();
        if(remotePhoto!=null){camera.discardPending();remotePhoto.complete(null);remotePhoto=null;}
        // Clear sharing first. Releasing the camera synchronously notifies onCameraChange.
        if(wasLan && camera.active())camera.stop();
        else refreshCamera();
    }
    private void chooseService(){
        if(!networkChosen){chooseNetwork();return;}
        if(tailMode){
            AlertDialog.Builder menu=new AlertDialog.Builder(this).setTitle("Tailcat 连接")
                .setMessage((lan==null?"当前未共享":tailState)+"\n"+(relayHost.isEmpty()?"公共 DERP":relayHost)+
                    "\n\n在帮助中复制连接信息，第一台接入的电脑可直接使用相机、键鼠和语音。"+
                    "关闭 MCP 会保留连接。要永久退出，请在连接管理中移除连接。")
                .setNegativeButton("选择网络",(d,w)->chooseNetwork())
                .setNeutralButton("连接管理",(d,w)->manageConnection());
            if(lan==null)menu.setPositiveButton("开启 MCP",(d,w)->changeShare());
            else if(!lan.tail.agent() && tailCode.isEmpty())menu.setPositiveButton("旧版扫码",(d,w)->showInvite=true);
            else menu.setPositiveButton("关闭 MCP",(d,w)->changeShare());
            show(menu);return;
        }
        String message=(lan==null?"开启 MCP 会同时打开相机。":lan.url())+
            "\n\n局域网 · 同网段设备可直接查看画面、操作鼠标并输入文字。请只在可信的独立 Wi-Fi 使用。"+
            "\n\n语音自动接通对象为 "+(autoPeer().isEmpty()?"无":autoPeer())+"。其他来电需接听。";
        AlertDialog.Builder menu=new AlertDialog.Builder(this).setTitle("局域网 MCP").setMessage(message)
            .setNegativeButton("选择网络",(d,w)->chooseNetwork());
        if(lan!=null){
            LanMcp source=lan;
            menu.setPositiveButton("复制 Codex 命令",(d,w)->copyEndpoint(source,"命令","codex mcp add fieldlens --url "+source.url()))
                .setNeutralButton("复制地址",(d,w)->copyEndpoint(source,"地址",source.url()));
        }else menu.setPositiveButton("开启 MCP",(d,w)->changeShare()).setNeutralButton("取消",null);
        show(menu);
    }
    private void chooseNetwork(){
        EditText peer=new EditText(this);
        peer.setSingleLine();peer.setHint("电脑 IPv4 地址");
        peer.setText(wifiVoice);peer.setSelectAllOnFocus(true);
        show(new AlertDialog.Builder(this).setTitle("选择网络")
            .setMessage("Tailcat · 跨网连接，只放行一台电脑。切换到局域网会保留原配对。更换中继前需移除原连接。\n\n局域网 · 同一 Wi-Fi 网段无需验证即可看画面、操作键鼠。仅在可信网络开启。下方地址只用于语音自动接通，可留空。")
            .setView(peer).setNeutralButton("取消",null)
            .setNegativeButton("Wi-Fi",(d,w)->selectNetwork(false,peer.getText().toString().trim()))
            .setPositiveButton("Tailcat",(d,w)->tailOptions()));
    }
    private void tailOptions(){
        EditText host=new EditText(this);
        host.setHint("私有 DERP 域名（可选）");host.setSingleLine();host.setText(relayHost);
        LinearLayout options=box(false);
        options.setPadding(dp(20),0,dp(20),0);
        add(options,label("保持小爪机在前台，等待和使用均不限时。网络恢复后自动重连。",14,INK,false),-1,-2,0,0);
        add(options,host,-1,-2,0,4);
        show(new AlertDialog.Builder(this).setTitle("Tailcat 连接设置")
            .setView(options).setNegativeButton("取消",null)
            .setNeutralButton("中继说明",(d,w)->show(new AlertDialog.Builder(this).setTitle("DERP 中继")
                .setMessage("留空使用公共 DERP 协调连接。能直连时自动切换，无法直连时由中继转发加密流量。私有中继仅填受信任的域名，需有效 TLS 证书，使用 443 端口，不回退公共节点。")
                .setPositiveButton("返回",(a,b)->tailOptions())))
            .setPositiveButton("开启 Tailcat",(d,w)->{
                String name=host.getText().toString().trim().toLowerCase(Locale.ROOT);
                if(!name.isEmpty() && (name.length()>253 || !name.matches("([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z][a-z0-9-]{0,62}"))){
                    alert("仅填写 DERP 域名，不含协议或端口");return;
                }
                selectNetwork(true,name);
            }));
    }
    private void selectNetwork(boolean tail,String value){
        if(!tail && !value.isEmpty() && !DirectAccess.validPeer(value)){alert("请填写电脑 IPv4 地址");return;}
        if(review!=null || saving || camera.busy()){alert("请先返回取景");return;}
        if(tail && !value.equals(relayHost) && tailMemory.present()){
            alert("更换中继前，请在「连接管理」移除原连接");return;
        }
        if(tail && tailMode && value.equals(relayHost)){
            if(!sharing)changeShare();
            return;
        }
        if(!tail)voiceLocal=lan!=null && !tailMode?lan.localAddress():"";
        if(sharing || tailMode){suspendShare();clearInvite();}
        stopNotices();
        networkChosen=true;tailMode=tail;directEnabled=false;
        if(tail)relayHost=value;else wifiVoice=value;
        preferences.edit().putBoolean("networkChosen",true).putBoolean("tailMode",tail).putBoolean("directEnabled",false)
            .putString("relayHost",relayHost)
            .putString("wifiVoice",wifiVoice).putString("voiceLocal",voiceLocal).apply();
        deliverRemoval();showConnection();changeShare();
    }
    private void clearInvite(){
        if(copiedInvite==null)return;
        try{
            android.content.ClipboardManager cm=getSystemService(android.content.ClipboardManager.class);
            ClipData clip=cm.getPrimaryClip();
            if(clip!=null && clip.getItemCount()>0 && TextUtils.equals(copiedInvite,clip.getItemAt(0).getText()))cm.clearPrimaryClip();
        }catch(SecurityException ignored){}
        copiedInvite=null;
    }
    private void pollTail(){
        if(lan==null || lan.tail==null || !sharing)return;
        TailLink link=lan.tail;
        String state=link.status();
        if("closed".equals(state) || state.isEmpty()){disconnected(lan);return;}
        boolean verify=state.startsWith("check:");
        if(developer.verifying()){
            int result=developer.verify(link,state);
            if(result<0){closeShare();alert("开发机校验失败，共享已关闭");return;}
            if(result==1){
                tailCode=state.substring(6);
                state=link.status();
                alert("已验证绑定开发机 · 断网自动重连");
            }
            verify=false;
        }
        if("waiting".equals(state))developer.waiting(link);
        if(link.agent() && !"waiting".equals(state) && !"starting".equals(state))clearInvite();
        String status=verify?"请核对指纹":"waiting".equals(state)?(link.agent()?"等待智能体接入":"帮助中复制连接信息"):
            "starting".equals(state)?"正在连接中继…":"reconnecting".equals(state)?"等待自动重连":
            "direct".equals(state)?"已直连 · 不限时":"relay".equals(state)?"DERP 中继 · 不限时":"已确认，连接中";
        if(!status.equals(tailState)){tailState=status;showConnection();refreshGuidePrompt();}
        if(resumed && (guide==null || !guide.isShowing()) && (dialog==null || dialog==pairDialog || !dialog.isShowing())){
            if(verify && (tailCode.isEmpty() || pairDialog==null || !pairDialog.isShowing())){
                tailCode=state.substring(6);
                if(pairDialog!=null)pairDialog.dismiss();
                clearInvite();
                pairDialog=new AlertDialog.Builder(this).setTitle("核对电脑指纹")
                    .setMessage(tailCode+"\n\n确认与电脑配对窗口完全一致。允许这台电脑查看相机、操作已连接的蓝牙键鼠。语音需另行接听。共享不限时，关闭 MCP 后保留配对，可在连接管理中移除。")
                    .setCancelable(false).setNegativeButton("拒绝并关闭",(d,w)->closeShare())
                    .setPositiveButton("一致，允许",(d,w)->{
                        if(lan!=null && lan.tail==link && !link.confirm(tailCode))closeShare();
                    }).create();
                showPairDialog();
            }else if(showInvite && "waiting".equals(state)){
                showInvite=false;
                String png=link.qr();
                if(!png.isEmpty()){
                    byte[] bytes=android.util.Base64.decode(png,android.util.Base64.DEFAULT);
                    ImageView image=new ImageView(this);
                    image.setAdjustViewBounds(true);
                    image.setMaxHeight(Math.min(dp(260),getResources().getDisplayMetrics().heightPixels/2));
                    image.setImageBitmap(BitmapFactory.decodeByteArray(bytes,0,bytes.length));
                    pairDialog=new AlertDialog.Builder(this).setTitle("配对小爪机")
                        .setMessage("在电脑本地窗口扫码或粘贴配对码。请勿发给智能体。保持本机前台，核对指纹后允许。")
                        .setView(image).setNegativeButton("收起",null).setPositiveButton("复制配对码",(d,w)->{
                            String secret=link.invite();
                            if(secret.isEmpty())return;
                            ClipData clip=ClipData.newPlainText("Tailcat",secret);
                            PersistableBundle extras=new PersistableBundle();
                            extras.putBoolean("android.content.extra.IS_SENSITIVE",true);
                            clip.getDescription().setExtras(extras);
                            getSystemService(android.content.ClipboardManager.class).setPrimaryClip(clip);copiedInvite=secret;
                            alert("配对码已复制，勿离开小爪机");
                        }).create();
                    showPairDialog();
                }
            }
        }
        main.postDelayed(tailTick,600);
    }
    private void showPairDialog(){
        dialog=pairDialog;
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }
    private boolean copyEndpoint(LanMcp source,String type,String value){
        if(!sharing || source==null || source!=lan || !source.active()){
            alert("地址已失效，请检查网络并重新开启 MCP");
            return false;
        }
        getSystemService(android.content.ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("MCP "+type,value));
        alert("已复制接入"+type+(review!=null?"，请返回取景后再连接":""));
        return true;
    }
    private void restartStandby(){
        suspendShare();clearInvite();
        if(resumed && !requesting && tailMode && !isFinishing())permission(SHARE_GRANT);
    }
    @Override public void disconnected(LanMcp source){
        if(lan==source){
            if(source.tail!=null && source.endedByPeer){restartStandby();return;}
            String reason=source.tail==null?"直连已关闭，请检查所选网络":
                source.endedByPeer?"电脑已结束 Tailcat 连接":"Tailcat 已关闭，请检查网络和中继";
            suspendShare();alert(reason);
        }
    }
    private boolean visibleForAgent(){
        return resumed && hasWindowFocus() && sharing && review==null && !saving &&
            (dialog==null || !dialog.isShowing());
    }
    @Override public boolean allowPrefocus(){
        return visibleForAgent() && !files.busy() && remotePhoto==null && inputRun==null && pending==null &&
            switching==null && hid.idle() && agent.phase().isEmpty();
    }
    @Override public String readiness(String peer){
        boolean visible=visibleForAgent();
        int[] xy=visible?ScreenTracker.imageCorners(camera.screen(),FrameMath.WIDTH,FrameMath.HEIGHT):null;
        return (visible?"1":"0")+" "+(camera.ready()&&(!camera.busy()||camera.prefocusing())&&!observing()?"1":"0")+" "+
            (hid.connected()&&hid.idle()&&!files.busy()&&inputRun==null&&remotePhoto==null&&pending==null?"1":"0")+" "+(camera.front()?"front":"back")+" "+
            (!micGranted()?"permission_required":muted?"muted":intercom.ready()?"ready":"inactive")+" "+agent.capabilities()+" "+(trusted(peer)?"1":"0")+" "+(quiet?"muted":"on")+" "+
            (camera.prefocusing()?"warming":camera.calibrated()?"ready":"idle")+" "+
            (xy==null?"-":java.util.Arrays.toString(xy).replace(" ",""))+" "+camera.captureInfo(files.busy());
    }
    private final class FileHost implements CaptureTasks.Host {
        public String guard(){
            return lan!=null && visibleForAgent() && lan.active() && camera.ready() &&
                !camera.front() && camera.fullFinder() && !camera.busy() && switching==null &&
                inputRun==null && pending==null && remotePhoto==null && hid.connected() && hid.idle()?
                lan.inputs.guard(targetEpoch):null;
        }
        public long previewTime(){return camera.previewTime();}
        public Bitmap finderBuffer(){return camera.finderBuffer();}
        public boolean copy(Bitmap raw,Matrix transform){return camera.copyFinder(raw,transform,1920,1080);}
        public void focusLabel(int x,int y){camera.focusLabel(x,y);}
        public void scroll(int ticks,java.util.function.Consumer<Boolean> done){
            dispatch(InputGesture.scroll(ticks),done);
        }
        public void pageKey(boolean home,java.util.function.Consumer<Boolean> done){
            dispatch(home?InputGesture.key("home",InputReports.CTRL):InputGesture.key("pagedown",0),done);
        }
        private void dispatch(InputGesture gesture,java.util.function.Consumer<Boolean> done){
            LanMcp source=lan;
            LanMcp.Reply reply=new LanMcp.Reply(false);
            reply.thenAccept(bytes->done.accept(bytes!=null));
            startInput(()->files.sending() && lan==source && source.active() && camera.ready(),
                gesture,reply);
        }
        public void changed(){if(!isDestroyed())refreshCamera();}
    }
    @Override public void direct(LanMcp source,String peer,String tool,JSONObject args,byte[] clip,CompletableFuture<JSONObject> result){
        if(result.isDone())return;
        try{
            AgentVoice.require(source==lan && sharing && source.active(),"服务已关闭");
            if(CaptureTools.handles(tool)){
                files.call(source.captureSession,source.capturePeer(peer),tool,args,source.captureReference,result);
                return;
            }
            if(!tool.equals("switch_camera")){
                VoiceSession web=source.viewer();
                boolean control=tool.equals("hangup") || tool.equals("call") && args.has("call_id") && args.length()==2;
                AgentVoice.require(control || visibleForAgent() && camera.ready(),"请在手机返回取景并关闭弹窗");
                agent.run(peer,tool,args,clip,result,web!=null && (web.pending() || web.connected()),muted,trusted(peer));
                return;
            }
            String facing=args.optString("facing");
            AgentVoice.require(args.length()==2 && (facing.equals("front") || facing.equals("back")),"facing 需为 front 或 back");
            AgentVoice.require(visibleForAgent() && !files.busy() && camera.ready() && !camera.busy() && switching==null &&
                inputRun==null && remotePhoto==null && agent.phase().isEmpty(),"请等待取景和当前操作完成");
            boolean front=facing.equals("front");
            if(front==camera.front()){result.complete(AgentVoice.result("facing",facing,"changed",false));return;}
            AgentVoice.require(camera.canSwitch(),"设备不支持该镜头");
            wantFront=front;switching=result;
            main.postDelayed(lensTimeout,19000);
            switchLens();
        }catch(IllegalArgumentException e){result.complete(AgentVoice.result("error",e.getMessage()));}
    }
    private void switchLens(){
        targetEpoch++;
        camera.switchLens();
    }
    private void finishLens(String error){
        if(switching==null)return;
        main.removeCallbacks(lensTimeout);
        switching.complete(error!=null?AgentVoice.result("error",error):
            AgentVoice.result("facing",camera.front()?"front":"back","changed",true));
        switching=null;
    }
    @Override public void requestLanPhoto(LanMcp source,LanMcp.Reply reply){
        schedule(source,null,reply);
    }
    @Override public String copyPreview(LanMcp source, Bitmap buffer, Matrix transform){
        if(source==lan && micPrompt && sharing)return LivePreview.WAIT_FOR_CAMERA;
        if(source!=lan || !visibleForAgent())return null;
        if(camera.active() && !camera.ready())return LivePreview.WAIT_FOR_CAMERA;
        if(!camera.copyFinder(buffer,transform,LivePreview.WIDTH,LivePreview.HEIGHT))return null;
        float[] screen=camera.screen();
        String facing=camera.front()?"X-Lens: front\r\n":"";
        facing+="X-Frame: "+source.inputs.frame(camera.previewTime(),camera.sensorTime(),
            camera.focused(),screen!=null,true,"")+"\r\n";
        if(screen==null)return facing;
        StringBuilder header=new StringBuilder(facing).append("X-Screen: ");
        for(float coordinate:screen)header.append(Math.round(coordinate*2)).append(',');
        return header.append(camera.focused()?1:0).append("\r\n").toString();
    }
    @Override public void previewChanged(LanMcp source){
        if(source==lan && source.previewing())source.inputs.newViewer();
        if(source==lan){showConnection();refreshVoice();}
    }
    private void requestPhoto(CompletableFuture<byte[]> reply){
        if(reply.isDone() || !visibleForAgent() || inputRun!=null || remotePhoto!=null ||
                camera.busy() || !camera.ready()){
            reply.complete(null);
            return;
        }
        remotePhoto=reply;
        alert("智能体请求拍照");
        if(reply instanceof LanMcp.Reply){
            LanMcp.Reply photo=(LanMcp.Reply)reply;
            if(!camera.take(photo.hd,photo.focusX,photo.focusY,photo.zoom,photo.diopters,photo.screenDetail,
                    photo.roi,photo.automatic)){
                remotePhoto=null;reply.complete(null);refreshCamera();
            }
        }else camera.take();
    }
    @Override public void requestLanInput(LanMcp source,InputGesture gesture,LanMcp.Reply reply){
        schedule(source,gesture,reply);
    }
    // A single reservation, never a backlog of speculative inputs. Only an
    // unobserved gesture may overlap encoding, after frame + guard are frozen.
    private void schedule(LanMcp source,InputGesture gesture,LanMcp.Reply reply){
        if(source!=lan || !source.active() || reply.isDone() || !visibleForAgent() || files.busy() || pending!=null ||
                (gesture!=null && inputRun!=null) || (gesture==null && remotePhoto!=null) ||
                (reply.inputGuard!=null && !source.inputs.guard(targetEpoch).equals(reply.inputGuard))){
            reply.complete(null);
            return;
        }
        if(gesture!=null || !reply.hd || !reply.screenDetail || reply.focusX>=0 ||
                reply.diopters>=0 || reply.zoom!=0)camera.interaction();
        pending=new Pending(source,gesture,reply);
        pending.run();
    }
    private void cancelPending(){
        if(pending==null)return;
        Pending old=pending;pending=null;
        main.removeCallbacks(old);old.reply.complete(null);
    }
    private boolean exposed(){
        return remotePhoto instanceof LanMcp.Reply && ((LanMcp.Reply)remotePhoto).frame!=null;
    }
    private final class Pending implements Runnable {
        final LanMcp source;
        final InputGesture gesture;
        final LanMcp.Reply reply;
        final long start=SystemClock.elapsedRealtime();
        final String guard;
        Pending(LanMcp source,InputGesture gesture,LanMcp.Reply reply){
            this.source=source;this.gesture=gesture;this.reply=reply;
            guard=source.inputs.guard(targetEpoch);
        }
        @Override public void run(){
            if(pending!=this)return;
            long elapsed=SystemClock.elapsedRealtime()-start;
            if(source!=lan || !source.active() || reply.isDone() || !visibleForAgent() || !camera.ready() ||
                    elapsed>=7000 || !guard.equals(source.inputs.guard(targetEpoch)) ||
                    (gesture!=null && !hid.connected())){
                cancelPending();return;
            }
            if(inputRun!=null || (reply.observe && SystemClock.elapsedRealtime()-camera.previewTime()>500) ||
                    ((remotePhoto!=null || camera.busy()) &&
                    !(gesture!=null && !reply.observe && exposed()))){
                main.postDelayed(this,24);return;
            }
            pending=null;
            reply.queuedMs=elapsed;
            if(gesture==null)requestPhoto(reply);
            else startInput(()->source==lan && source.active() && camera.ready(),gesture,reply);
        }
    }
    private boolean observing(){
        return (inputRun!=null && inputRun.watch!=null) ||
            (remotePhoto instanceof LanMcp.Reply && ((LanMcp.Reply)remotePhoto).finder);
    }
    private void startInput(java.util.function.BooleanSupplier active,InputGesture gesture,LanMcp.Reply reply){
        if(!active.getAsBoolean() || reply.isDone() || !visibleForAgent() || inputRun!=null ||
                (remotePhoto!=null && (reply.observe || !exposed())) || !hid.beginGesture()){
            reply.complete(null);
            return;
        }
        inputRun=new InputRun(active,gesture,reply);
        if(!inputRun.prepare()){inputRun.finish(false);return;}
        inputRun.run();
    }
    private final class InputRun implements Runnable {
        final java.util.function.BooleanSupplier active;
        final InputGesture gesture;
        final int target=targetEpoch;
        final LanMcp.Reply request;
        final ActionLog log;
        ActionLog.Action action;
        FrameWatch watch;
        long sent,reference;
        int index;

        InputRun(java.util.function.BooleanSupplier active,InputGesture gesture,LanMcp.Reply reply){
            this.active=active;
            this.gesture=gesture;
            request=reply;
            log=lan.inputs;
        }
        boolean prepare(){
            if(request.observe){
                int[] pixels=camera.watchPixels();
                reference=camera.previewTime();
                if(pixels==null || SystemClock.elapsedRealtime()-reference>500)return false;
                watch=new FrameWatch();
                int dx=0,dy=0;
                for(InputGesture.Step step:gesture.steps){dx+=step.dx;dy+=step.dy;}
                boolean idle=lastSent==0 || SystemClock.elapsedRealtime()-lastSent>=1800;
                watch.start(pixels,reference,dx!=0 || dy!=0,FrameWatch.minimumDelay(gesture,idle));
                refreshCamera();
            }
            action=log.begin(gesture,SystemClock.elapsedRealtime());
            request.event=log.latest();
            return true;
        }
        @Override public void run(){
            if(inputRun!=this)return;
            if(request.isDone() || !active.getAsBoolean() || !visibleForAgent() ||
                    target!=targetEpoch || !hid.connected() || (watch!=null && !camera.ready())){
                finish(false);
                return;
            }
            if(sent!=0){
                // Keep this reservation until capture. Manual intervention takes priority.
                if(log.latest()!=request.event){finish(false);return;}
                long wait=SystemClock.elapsedRealtime()-sent;
                int[] pixels=camera.watchPixels();
                boolean stable=pixels!=null && watch.sample(pixels,camera.previewTime(),sent);
                FrameWatch.Tier tier=request.automatic?FrameWatch.tier(gesture,stable):null;
                boolean quick=tier==FrameWatch.Tier.PREVIEW;
                boolean scroll=gesture.steps.get(0).wheel!=0;
                if(!stable && wait<1200 && (!watch.fresh(tier,sent) || (scroll && wait<450))){
                    main.postDelayed(this,quick?20:request.automatic?32:48);return;
                }
                if(pixels==null || camera.previewTime()<=sent ||
                        SystemClock.elapsedRealtime()-camera.previewTime()>500){finish(false);return;}
                request.observation=watch.result(wait);
                if(request.automatic){
                    request.quick=quick;
                    request.hd=tier==FrameWatch.Tier.HD;
                }
                inputRun=null;
                if(request.quick || (tier==FrameWatch.Tier.NORMAL && camera.fullFinder()))quickPhoto(request);
                else requestPhoto(request);
                return;
            }
            if(!hid.idle()){
                main.postDelayed(this,12);
                return;
            }
            if(index==gesture.steps.size()){
                if(watch!=null){
                    sent=SystemClock.elapsedRealtime();
                    lastSent=sent;
                    request.event=log.finish(action,true,sent);
                    hid.finishGesture();
                    main.postDelayed(this,55);
                    return;
                }
                finish(true);
                return;
            }
            InputGesture.Step step=gesture.steps.get(index++);
            long before=SystemClock.uptimeMillis();
            if(!hid.frame(step)){
                finish(false);
                return;
            }
            if(action!=null && inputRun==this)log.buttons(action,step.buttons,SystemClock.elapsedRealtime());
            long delay=step.delayMs;
            if(step.character!=0 && hid.nativeKeyboard()){
                delay+=typingBurst.delay(before);
                // Account for the synchronous HID write without shortening the
                // scheduled release, or catching up a long UI stall.
                if(step.delayMs==16)delay-=Math.min(2,SystemClock.uptimeMillis()-before);
            }
            main.postDelayed(this,delay);
        }
        void finish(boolean success){
            if(inputRun!=this)return;
            inputRun=null;
            main.removeCallbacks(this);
            if(sent==0){
                if(success)lastSent=SystemClock.elapsedRealtime();
                if(action!=null)request.event=log.finish(action,success,SystemClock.elapsedRealtime());
                hid.finishGesture();
            }
            if(watch!=null)refreshCamera();
            request.complete(success?new byte[0]:null);
        }
    }
    @Override public void onWindowFocusChanged(boolean focused){
        super.onWindowFocusChanged(focused);
        if(!focused && files!=null)files.pause("focus_lost");
        if(!focused){targetEpoch++;cancelPending();if(camera!=null)camera.interaction();}
        if(!focused && !micPrompt && intercom!=null)intercom.hangUp();
        refreshVoice();
        if(!focused && inputRun!=null)inputRun.finish(false);
        if(!focused && remotePhoto!=null){
            camera.discardPending();remotePhoto.complete(null);remotePhoto=null;
            refreshCamera();
        }
    }
    private void end(){
        suspendShare();
        mods=0;
        if(dialog!=null && dialog.isShowing())dialog.dismiss();
        hid.stop();review=null;picture=null;savedName=null;
        camera.stop();
    }
    @Override protected void onStart(){
        super.onStart();
        if(!requesting){
            openShareOnResume=tailMode || directEnabled;
            reconnectOnResume=true;
        }
    }
    @Override protected void onResume(){
        super.onResume();resumed=true;batteryTask.run();
        deliverRemoval();
        developer.resume();
        refreshVoice();
        if(pendingGrant!=0){int next=pendingGrant;pendingGrant=0;granted(next);}
        if(pendingPairSeconds>0){int seconds=pendingPairSeconds;pendingPairSeconds=0;hid.waitForPair(seconds);}
        if(openShareOnResume && !sharing && !requesting)permission(SHARE_GRANT);
        openShareOnResume=false;
        if(reconnectOnResume && !requesting && !hid.active()){
            reconnectOnResume=false;
            if(Build.VERSION.SDK_INT<31 || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)==PackageManager.PERMISSION_GRANTED)
                reconnect(true);
        }
    }
    @Override protected void onPause(){
        developer.pause();
        stopNotices();
        openShareOnResume=sharing;
        resumed=false;main.removeCallbacks(batteryTask);refreshVoice();
        if(micPrompt){super.onPause();return;}
        suspendShare();
        if(!requesting && !hid.pairing())end();
        super.onPause();
    }
    @Override protected void onStop(){
        pendingGrant=pendingPairSeconds=0;end();super.onStop();
    }
    @Override protected void onDestroy(){
        files.destroy();
        agent.destroy();intercom.destroy();
        main.removeCallbacksAndMessages(null);worker.shutdown();super.onDestroy();
    }
    @Override public void onCameraChange(){
        if(!camera.ready() && files!=null)files.pause("camera_lost");
        if(!camera.ready())cancelPending();
        if(!camera.ready() && inputRun!=null && inputRun.watch!=null)inputRun.finish(false);
        if(!camera.ready() && remotePhoto!=null){remotePhoto.complete(null);remotePhoto=null;}
        if(!camera.active() && sharing)suspendShare();
        if(camera.ready() && switching!=null)finishLens(camera.front()==wantFront?null:"切换失败，已恢复原镜头");
        refreshCamera();
    }
    @Override public void onCameraError(String message){alert(message);}
    @Override public void onHidChange(){
        if(!hid.connected()){
            if(files!=null)files.pause("hid_disconnected");
            lastSent=0;
            if(pending!=null && pending.gesture!=null)cancelPending();
            typingBurst.reset();
            targetEpoch++;
            if(inputRun!=null)inputRun.finish(false);
            if(remotePhoto instanceof LanMcp.Reply && ((LanMcp.Reply)remotePhoto).observe){
                camera.discardPending();remotePhoto.complete(null);remotePhoto=null;
            }
        }
        refreshHid();refreshCamera();
    }
    @Override public void onProbeComplete(){
        if(!resumed)return;
        show(new AlertDialog.Builder(this).setTitle("键鼠注册通过")
            .setMessage("系统接受了蓝牙键盘和鼠标的注册，自检已结束。没有连接电脑或发送按键。配对后请再检查实际输入。")
            .setPositiveButton("完成",null));
    }
    @Override public void onHidError(String error){
        if(dialog!=null && dialog!=pairDialog && dialog.isShowing())dialog.dismiss();
        alert(error);
    }
    private void quickPhoto(LanMcp.Reply request){
        boolean normal=!request.quick;
        request.finder=true;
        Bitmap buffer=normal?camera.finderBuffer():Bitmap.createBitmap(720,960,Bitmap.Config.ARGB_8888);
        Matrix transform=new Matrix();
        if(!camera.copyFinder(buffer,transform,normal?FrameMath.WIDTH:LivePreview.WIDTH,normal?FrameMath.HEIGHT:LivePreview.HEIGHT)){
            buffer.recycle();request.complete(null);refreshCamera();return;
        }
        remotePhoto=request;
        onExposure(camera.previewTime(),camera.sensorTime());
        worker.execute(()->{
            byte[] jpeg=LivePreview.encode(buffer,transform,normal);
            main.post(()->{
                if(remotePhoto!=request)return;
                remotePhoto=null;
                request.complete(visibleForAgent() && lan!=null && lan.active()?jpeg:null);
                refreshCamera();
            });
        });
    }
    @Override public void onExposure(long time,boolean sensorClock){
        if(lan==null || !(remotePhoto instanceof LanMcp.Reply))return;
        LanMcp.Reply request=(LanMcp.Reply)remotePhoto;
        String extra=",\"detail\":\""+(request.quick?"preview":"photo")+"\"";
        int scale=request.hd?camera.shotScale():1;
        int width=request.quick?LivePreview.WIDTH:FrameMath.WIDTH*scale;
        int height=request.quick?LivePreview.HEIGHT:FrameMath.HEIGHT*scale;
        extra+=",\"tier\":\""+(request.quick?"preview":scale==2?"hd":"normal")+"\",\"automatic\":"+request.automatic+
            ",\"queued_ms\":"+request.queuedMs;
        if(request.roi!=null){
            int[] box=FrameMath.scaleRoi(request.roi,scale);
            extra+=",\"roi\":"+java.util.Arrays.toString(request.roi)+",\"crop\":"+java.util.Arrays.toString(box)+
                ",\"full_width\":"+width+",\"full_height\":"+height+
                ",\"width\":"+(box[2]-box[0])+",\"height\":"+(box[3]-box[1]);
        }else extra+=",\"width\":"+width+",\"height\":"+height;
        float zoomUsed=request.finder?camera.zoom():camera.shotZoom();
        extra+=",\"zoom\":"+zoomUsed+",\"preview_zoom\":"+camera.zoom();
        if(request.focusX>=0)extra+=",\"focus_x\":"+request.focusX+",\"focus_y\":"+request.focusY;
        if(!request.finder)extra+=camera.lensInfo();
        else extra+=",\"source\":\"finder\"";
        if(request.observe){
            extra+=",\"observation\":"+request.observation;
            if(request.event!=lan.inputs.latest())extra+=",\"intervened\":true,\"action\":"+request.event.json;
        }
        int[] xy=FrameMath.zoomedCorners(ScreenTracker.imageCorners(camera.screen(),width,height),
            width,height,zoomUsed/camera.zoom());
        if(xy!=null)extra+=(request.roi==null?",\"screen_corners\":":",\"full_screen_corners\":")+java.util.Arrays.toString(xy);
        extra+=",\"input_guard\":\""+lan.inputs.guard(targetEpoch)+"\"";
        request.frame=lan.inputs.frame(time,sensorClock,camera.focused(),xy!=null,false,extra);
    }
    @Override public void onPhoto(Bitmap bitmap,byte[] jpeg){
        if(remotePhoto!=null){
            CompletableFuture<byte[]> target=remotePhoto;remotePhoto=null;
            bitmap.recycle();
            target.complete(visibleForAgent() && lan!=null && lan.active()?jpeg:null);
            refreshCamera();return;
        }
        review=bitmap;picture=jpeg;savedName=null;refreshCamera();
    }
    private void clearReview(){review=null;picture=null;savedName=null;refreshCamera();}
    private void captureAction(){
        if(files.busy()){files.cancel();return;}
        if(observing())return;
        if(review!=null)save();
        else if(camera.ready())camera.takeLocal();
        else if(!camera.active())permission(CAMERA_GRANT);
    }
    @Override public boolean dispatchTouchEvent(MotionEvent event){
        if(event.getActionMasked()==MotionEvent.ACTION_DOWN && files!=null && files.busy()){
            Rect stop=new Rect();
            if(capture.getGlobalVisibleRect(stop) && stop.contains((int)event.getRawX(),(int)event.getRawY())){
                files.cancel();return true;
            }
            files.pause("manual_input");
        }
        return super.dispatchTouchEvent(event);
    }
    @Override public boolean dispatchKeyEvent(KeyEvent e){
        if(resumed && camera.ready() && review==null && (dialog==null||!dialog.isShowing()) &&
                (e.getKeyCode()==KeyEvent.KEYCODE_VOLUME_DOWN || e.getKeyCode()==KeyEvent.KEYCODE_VOLUME_UP)){
            if(e.getAction()==KeyEvent.ACTION_DOWN && e.getRepeatCount()==0){
                if(files.busy())files.cancel();else camera.takeLocal();
            }
            return true;
        }
        return super.dispatchKeyEvent(e);
    }
    private void save(){
        if(picture==null || saving || savedName!=null)return;
        final byte[] data=picture;
        saving=true;refreshCamera();
        worker.execute(()->{
            ContentResolver cr=getContentResolver();
            String name="Lens_"+new SimpleDateFormat("yyyyMMdd_HHmmss_SSS",Locale.ROOT).format(new Date())+".jpg";
            ContentValues values=new ContentValues();
            values.put(MediaStore.Images.Media.DISPLAY_NAME,name);
            values.put(MediaStore.Images.Media.MIME_TYPE,"image/jpeg");
            values.put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/FieldLens");
            values.put(MediaStore.Images.Media.IS_PENDING,1);
            Uri row=null;boolean ok=false;
            try{
                row=cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values);
                if(row==null)throw new IOException();
                try(OutputStream stream=cr.openOutputStream(row)){
                    if(stream==null)throw new IOException();
                    stream.write(data);
                }
                values.clear();values.put(MediaStore.Images.Media.IS_PENDING,0);
                if(cr.update(row,values,null,null)!=1)throw new IOException();
                ok=true;
            }catch(RuntimeException|IOException e){
                if(row!=null)try{cr.delete(row,null,null);}catch(RuntimeException ignored){}
            }
            final boolean success=ok;
            main.post(()->{
                saving=false;if(isDestroyed())return;
                if(data==picture && success)savedName=name;
                refreshCamera();if(!success)alert("保存失败，请检查手机剩余空间");
            });
        });
    }
    private void permission(int action){
        if(!resumed || requesting)return;
        String permission=action==CAMERA_GRANT || action==SHARE_GRANT?Manifest.permission.CAMERA:
            action==SCAN_GRANT?(Build.VERSION.SDK_INT>=31?Manifest.permission.BLUETOOTH_SCAN:Manifest.permission.ACCESS_FINE_LOCATION):
            action==SHOW_GRANT && Build.VERSION.SDK_INT>=31?Manifest.permission.BLUETOOTH_ADVERTISE:
            Build.VERSION.SDK_INT>=31?Manifest.permission.BLUETOOTH_CONNECT:Manifest.permission.BLUETOOTH;
        if(checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED){granted(action);return;}
        requesting=true;
        requestPermissions(new String[]{permission},action);
    }
    @Override public void onRequestPermissionsResult(int code,String[] names,int[] results){
        super.onRequestPermissionsResult(code,names,results);requesting=false;
        if(code==AUDIO_GRANT){
            if(!micGranted())alert("麦克风未授权，仍可取景。请在应用权限中允许麦克风");
            refreshVoice();return;
        }
        if(code!=CAMERA_GRANT && code!=SHARE_GRANT && code!=BT_GRANT && code!=PROBE_GRANT && code!=SHOW_GRANT && code!=SCAN_GRANT && code!=RECONNECT_GRANT)return;
        boolean ok=results.length>0 && results[0]==PackageManager.PERMISSION_GRANTED;
        root.post(()->{
            if(isFinishing() || isDestroyed())return;
            if(ok){granted(code);return;}
            String title=(code==CAMERA_GRANT || code==SHARE_GRANT)?"需要相机权限":
                code==SCAN_GRANT && Build.VERSION.SDK_INT<31?"旧版安卓扫描接收器需要位置权限":"需要附近设备权限";
            show(new AlertDialog.Builder(this).setTitle(title).setMessage("你可以在应用设置中开启权限。其他功能仍可单独使用。")
                .setNegativeButton("取消",null).setPositiveButton("应用设置",(d,w)->settings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)));
        });
    }
    @android.annotation.SuppressLint("MissingPermission")
    private void granted(int code){
        if(!resumed){pendingGrant=code;return;}
        if(code==SHARE_GRANT){
            if(lan==null){
                try{
                    TailLink link=pausedLink;pausedLink=null;
                    if(tailMode && link==null)link=new TailLink(relayHost,tailMemory);
                    lan=new LanMcp(this,this,link);
                    if(tailMode)tailCode=lan.tail.legacyCode();
                    if(!tailMode && !wifiVoice.isEmpty() && voiceLocal.isEmpty()){
                        voiceLocal=lan.localAddress();preferences.edit().putString("voiceLocal",voiceLocal).apply();
                    }
                }
                catch(IOException e){alert(e.getMessage());return;}
            }
            directEnabled=!tailMode;preferences.edit().putBoolean("directEnabled",directEnabled).apply();
            if(tailMode){showInvite=false;main.post(tailTick);}
            sharing=true;refreshGuidePrompt();camera.start();refreshCamera();return;
        }
        if(code==CAMERA_GRANT){camera.start();return;}
        if(code==BT_GRANT){choose();return;}
        if(code==RECONNECT_GRANT){reconnect(false);return;}
        if(code==SCAN_GRANT){pickReceiver();return;}
        if(code==SHOW_GRANT){makeVisible();return;}
        try{
            if(hid.adapter()==null || !hid.adapter().isEnabled()){alert("请先在系统设置中打开蓝牙");return;}
            hid.probe();
        }catch(SecurityException e){alert("请允许附近设备权限");}
    }
    @SuppressWarnings("deprecation")
    @android.annotation.SuppressLint("MissingPermission")
    private void makeVisible(){
        if(hid.active())return;
        try{
            requesting=true;
            Intent i=new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE);
            i.putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION,90);
            startActivityForResult(i,MAKE_VISIBLE);
        }catch(ActivityNotFoundException|SecurityException e){requesting=false;alert("无法打开系统蓝牙配对窗口");}
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request!=MAKE_VISIBLE)return;
        requesting=false;
        if(result>0){
            if(resumed)hid.waitForPair(result);
            else pendingPairSeconds=result;
        }
    }
    private void settings(String action){
        Intent intent=new Intent(action);
        if(Settings.ACTION_APPLICATION_DETAILS_SETTINGS.equals(action))intent.setData(Uri.parse("package:"+getPackageName()));
        try{startActivity(intent);}catch(ActivityNotFoundException e){alert("请手动打开系统设置");}
    }
    private void show(AlertDialog.Builder builder){
        dialog=builder.create();dialog.setCanceledOnTouchOutside(true);dialog.show();
    }
    private void rememberHost(BluetoothDevice device,String label,boolean receiver){
        preferences.edit().putString("hostAddress",device.getAddress())
            .putString("hostLabel",label).putBoolean("hostReceiver",receiver)
            .putBoolean("restoreLegacyHost",false).apply();
    }
    @android.annotation.SuppressLint("MissingPermission")
    private void reconnect(boolean automatic){
        if(!resumed || hid.active())return;
        String address=preferences.getString("hostAddress",null);
        boolean legacy=preferences.getBoolean("restoreLegacyHost",false);
        if(address==null && !legacy)return;
        BluetoothAdapter adapter=hid.adapter();
        try{
            if(adapter==null || !adapter.isEnabled()){
                if(!automatic)alert("请先打开蓝牙");
                return;
            }
            if(address==null){
                preferences.edit().putBoolean("restoreLegacyHost",false).apply();
                hid.restoreHost((device,name)->rememberHost(device,name,false));
                return;
            }
            BluetoothDevice device=adapter.getRemoteDevice(address);
            String label=preferences.getString("hostLabel","已配对电脑");
            if(preferences.getBoolean("hostReceiver",false)){
                hid.linkReceiver(device,label);
            }else if(device.getBondState()==BluetoothDevice.BOND_BONDED){
                hid.link(device,label);
            }else{
                alert("上次的电脑已解除配对，请点「换电脑」重新选择");
            }
        }catch(SecurityException e){alert("请允许应用使用附近设备");}
        catch(IllegalArgumentException e){alert("蓝牙地址已失效，请点「换电脑」重新选择");}
    }
    @android.annotation.SuppressLint("MissingPermission")
    private void pickReceiver(){
        if(!resumed || hid.active())return;
        try{
            if(Build.VERSION.SDK_INT<31 && !getSystemService(android.location.LocationManager.class).isLocationEnabled()){
                alert("Android 10 和 11 扫描蓝牙时需要打开系统定位");return;
            }
            BluetoothAdapter bt=hid.adapter();
            android.bluetooth.le.BluetoothLeScanner scanner=bt==null?null:bt.getBluetoothLeScanner();
            if(scanner==null){alert("请打开蓝牙并确认手机支持低功耗蓝牙");return;}
            dialog=new EmulPicker(this,scanner,(device,suffix)->{
                if(!resumed || hid.active())return;
                rememberHost(device,suffix,true);
                hid.linkReceiver(device,suffix);
            }).show();
        }catch(SecurityException e){alert("请允许应用扫描附近设备");}
    }
    private void requestReceiver(){
        if(Build.VERSION.SDK_INT<31 && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED){
            show(new AlertDialog.Builder(this).setTitle("查找 EmulStick")
                .setMessage("Android 10 和 11 扫描蓝牙时需要位置权限。仅在本次选择接收器时搜索 10 秒，小爪机不读取位置。")
                .setPositiveButton("继续",(p,w)->permission(SCAN_GRANT)).setNegativeButton("取消",null));
        }else permission(SCAN_GRANT);
    }
    @android.annotation.SuppressLint("MissingPermission")
    private void choose(){
        BluetoothAdapter bt=hid.adapter();
        if(bt==null){alert("本机没有可用的蓝牙适配器");return;}
        try{
            boolean on=bt.isEnabled();
            ArrayList<BluetoothDevice> computers=on?new ArrayList<>(bt.getBondedDevices()):new ArrayList<>();
            boolean allowReceiver=on && !hid.active();
            AlertDialog.Builder d=new AlertDialog.Builder(this).setTitle(allowReceiver?"选择电脑或接收器":"选择已配对的电脑")
                .setNegativeButton("取消",null)
                .setNeutralButton("蓝牙设置",(p,w)->settings(Settings.ACTION_BLUETOOTH_SETTINGS));
            if(on && !hid.pairing())d.setPositiveButton("新配对",(p,w)->permission(SHOW_GRANT));
            if(!on)d.setMessage("请先在系统设置中打开蓝牙。返回后重新选择电脑。");
            else if(computers.isEmpty() && !allowReceiver)d.setMessage("还没有配对完成的电脑。请在电脑端添加这部手机，再回来选择。");
            else{
                String[] labels=new String[computers.size()+(allowReceiver?1:0)];
                String[] names=new String[computers.size()];
                for(int i=0;i<names.length;i++){
                    BluetoothDevice dev=computers.get(i);
                    String address=dev.getAddress(),name=dev.getName();
                    names[i]=name==null||name.trim().isEmpty()?"未命名设备":name;
                    labels[i]=names[i]+"   ·   "+address.substring(Math.max(0,address.length()-5));
                }
                if(allowReceiver)labels[names.length]="EmulStick   ·   搜索 USB 接收器";
                d.setItems(labels,(p,i)->{
                    if(!resumed)return;
                    if(allowReceiver && i==names.length)requestReceiver();
                    else{
                        rememberHost(computers.get(i),names[i],false);
                        hid.link(computers.get(i),names[i]);
                    }
                });
            }
            show(d);
        }catch(SecurityException e){alert("请允许附近设备权限");}
    }
    private void letters(){
        if(!hid.connected())return;
        LinearLayout chars=box(false);chars.setPadding(dp(10),dp(6),dp(10),dp(6));
        String[] rows={"1234567890","QWERTYUIOP","ASDFGHJKL","ZXCVBNM","-=[]\\;'`,./"};
        for(int j=0;j<rows.length;j++){
            LinearLayout line=box(true);
            for(int i=0;i<rows[j].length();i++){
                char c=rows[j].charAt(i);
                final int code=j==0?30+i:j==4?InputReports.character(c,false)[2]:c-'A'+4;
                Button b=button(String.valueOf(c),v->{hit(code);dialog.dismiss();});
                add(line,b,0,42,1,i==0?0:3);
            }
            add(chars,line,-1,-2,0,4);
        }
        ScrollView scroll=new ScrollView(this);scroll.addView(chars);
        show(new AlertDialog.Builder(this).setView(scroll).setNegativeButton("取消",null));
    }
    private void showText(){
        if(!hid.connected())return;
        mods=0;refreshHid();
        EditText field=new EditText(this);field.setSingleLine();field.setHint("最多 48 个英文字符");
        field.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS|InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(48)});
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        LinearLayout frame=box(false);frame.setPadding(dp(18),0,dp(18),0);add(frame,field,-1,54,0,0);
        show(new AlertDialog.Builder(this).setTitle("在电脑上输入").setMessage("使用美式英文键盘布局，不自动回车。请先确认输入位置。")
            .setView(frame).setNegativeButton("取消",null).setPositiveButton("发送",null));
        AlertDialog visible=dialog;
        visible.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
            if(!hid.connected()){visible.dismiss();return;}
            if(!hid.idle()){field.setError("请等上一条输入发送完成");return;}
            if(!hid.typeLine(field.getText().toString()))field.setError("请输入 1 至 48 个可打印英文字符");
            else visible.dismiss();
        });
    }
    private static final String[][] GUIDE={
        {"快速上手",
         "1   对准屏幕","小爪机用手机看屏幕、用蓝牙操作电脑。横向固定手机，四角外留出边框。稳定约一秒，绿框出现后等「已合焦」。",
         "2   连接智能体","首次点上方「复制给 Agent」，把完整信息粘贴给可信的智能体。以后在同一电脑和 Windows 用户下启动连接器会自动重连。使用时让小爪机保持前台。",
         "3   添加 MCP","电脑使用 0.16.4 或更新的 xiaozhuaji-mcp.exe。智能体用复制内容调用 devices 后直接工作。只给一台电脑使用，勿发到群聊。若使用局域网，同一网段可直接接入。",
         "4   试拍一张","让智能体调用 devices，确认 camera 就绪。设备 ID 为 phone。用 live_preview 获取预览链接，或用 take_photo 拍照。只看画面无需配对蓝牙。",
         "5   连接键鼠","点「选择电脑」，按「拍照与键鼠」里的步骤配对。设备名旁显示「已连接」后，可用触控板和键盘。Wi-Fi 下使用键鼠无需填写电脑地址。",
         "让智能体用键盘","保持小爪机在前台取景。用 devices 确认 keyboard 就绪后，可用 act_and_observe 发送按键、组合键或短文本。",
         "操作后核对画面","智能体可移动、点击、拖动或滚动鼠标。发键前先确认输入框焦点。已发送只表示手机发出了动作。按键和文本只记录类型，画面仍可能显示输入内容。"},
        {"镜头与对讲",
         "切换镜头","取景时点「切前置」或「切后置」，电脑画面随之切换。切换时请稍候，屏幕文字方向保持正常。",
         "收听与对讲","通过帮助接入的智能体可直接发起语音。智能体用 speak 播放音频、listen 收听回答，或用 call 持续通话，结束用 hangup。闭麦和系统麦克风权限仍然生效。",
         "浏览器通话","电脑打开连接器返回的 live_preview 页面，点「发起对讲」。手机核对来电地址和核对码后点「接听」，首次允许麦克风。电脑点「打开麦克风」即可回话。普通局域网页可申请收听。",
         "静音与挂断","麦克风随相机启停。「闭麦」停止采集，「静音」停止手机播报和对讲播放，两项都会记住。挂断结束本次通话，防止再次收音请闭麦。小爪机不保存录音。"},
        {"拍照与键鼠",
         "拍照和保存","点「拍照」或按音量键。双指放大检查，点「保存到相册」才会保存。预览照片期间暂停远程操作，返回取景会丢弃未保存的照片。",
         "调支架和焦点","点倍率切换远近，用「网格」对齐。移动支架后自动重新框选。四角缺失或边框太暗时，调亮屏幕并把手机移远。手动锁焦后点「解锁」恢复自动。",
         "首次蓝牙直连","打开两端蓝牙，点「选择电脑 → 新配对」，允许手机可见。电脑添加这部手机，两端核对配对码。回到小爪机，再点「选择电脑」选中它。已配对可直接选。",
         "触控板和键盘","单指滑动移动指针，轻点左击，双指滚动。Ctrl、Shift、Alt 只作用于下一次按键。「短文本」最多 48 个英文字符，使用美式键盘布局，不自动回车。",
         "使用 EmulStick","把接收器插入电脑，选择原生组合键鼠模式。点「选择电脑 → EmulStick」，核对地址末四位后连接。"},
        {"停止与排查",
         "关闭 MCP","停止共享和视频，同时关闭相机，蓝牙键鼠保持连接。保留 Tailcat 配对，电脑只能查到关闭状态。重新开启 MCP 或重新打开应用可自动重连。",
         "移除连接","在下方「连接管理」点「移除连接」。原电脑立即失去访问权限，收到移除通知后会停止重试。再次连接需重新复制。",
         "断开键鼠","停止向电脑发送输入，保留画面和 MCP。可点「重连」或「换电脑」。若要自检，先断开键鼠。自检只检查原生蓝牙注册。",
         "暂时离开","退到手机桌面会停止相机、网络服务和键鼠。回来后自动恢复原配对。",
         "预览打不开","关闭手机弹窗并返回取景。一次只能打开一个预览窗口。开启 MCP 后点网页「重新连接」。手机地址变化时重新调用 live_preview 或重开对讲入口。",
         "Tailcat 自动重连","等待和共享均不限时。电脑断网、EXE 退出或重启后，同一 Windows 用户会自动恢复原配对，无需重新复制。切回 Tailcat 也会恢复连接。"}
    };
    private void sizeGuide(){
        int width=root.getWidth()-root.getPaddingLeft()-root.getPaddingRight();
        int height=root.getHeight()-root.getPaddingTop()-root.getPaddingBottom();
        guide.getWindow().setLayout(Math.min(dp(570),width-dp(28)),Math.min(dp(580),height-dp(18)));
    }
    private void copyAgentConnection(LanMcp source){
        if(!resumed || !sharing || lan!=source || !source.active() || developer.verifying()){
            refreshGuidePrompt();return;
        }
        try{
            String invite=source.tail.agentInvite();
            if(invite.isEmpty()){alert("已有连接请到连接管理查看，旧版扫码可关闭后重开 MCP");refreshGuidePrompt();return;}
            String prompt=AgentConnection.prompt(relayHost,invite);
            ClipData clip=ClipData.newPlainText("小爪机连接信息",prompt);
            PersistableBundle extras=new PersistableBundle();
            extras.putBoolean("android.content.extra.IS_SENSITIVE",true);
            clip.getDescription().setExtras(extras);
            getSystemService(android.content.ClipboardManager.class).setPrimaryClip(clip);
            copiedInvite=prompt;
        }catch(IOException | SecurityException | IllegalArgumentException e){
            restartStandby();alert("复制失败，请在连接管理中检查连接");return;
        }
        guide.dismiss();
        alert("已复制完整连接信息，请粘贴给可信智能体");
    }
    private void refreshGuidePrompt(){
        if(guidePrompt==null)return;
        LanMcp source=lan;
        boolean ready=sharing && source!=null && source.active();
        if(ready && source.tail!=null){
            String state=source.tail.status();
            boolean waiting="waiting".equals(state) && !developer.verifying();
            enable(guideCopy,waiting);
            guidePrompt.setText(waiting?"只粘贴给可信智能体。首台接入电脑能自动重连，使用相机、已连接的键鼠和语音。要撤销请在连接管理中移除。":
                "starting".equals(state)?"正在连接 Tailcat，准备好后即可复制。":
                "reconnecting".equals(state)?"正在等待原连接器自动重连，无需重新复制。":"当前连接正在使用。要换电脑，请先在连接管理中移除连接。");
            guideCopy.setOnClickListener(v->copyAgentConnection(source));
            return;
        }
        enable(guideCopy,ready);
        String text=ready?getString(R.string.agent_prompt,getString(R.string.app_name),source.url()):
            "请先连接可信网络，点下方「连接设置」开启 MCP，再回到这里复制提示词。";
        guidePrompt.setText(text);
        guideCopy.setOnClickListener(v->{
            // Return to the viewfinder so devices() can see foreground sharing.
            if(copyEndpoint(source,"提示词",text))guide.dismiss();
            else refreshGuidePrompt();
        });
    }
    private void addAgentSetup(LinearLayout content){
        LinearLayout row=box(true);
        TextView heading=label("智能体连接信息",15,INK,true);
        heading.setAccessibilityHeading(true);
        add(row,heading,0,-2,1,0);
        guideCopy=button("复制给 Agent",null);
        color(guideCopy,MINT,DARK,0);
        add(row,guideCopy,114,42,0,8);
        add(content,row,-1,-2,0,10);
        guidePrompt=label("",14,0xffbdcbd6,false);
        guidePrompt.setLineSpacing(dp(3),1);
        guidePrompt.setPadding(dp(12),dp(10),dp(12),dp(10));
        guidePrompt.setBackground(surface(BG,10,0));
        add(content,guidePrompt,-1,-2,0,7);
        refreshGuidePrompt();
    }
    private void showHelp(){
        LinearLayout shell=box(false),bar=box(true),sections=box(true),content=box(false),footer=box(true);
        shell.setPadding(dp(16),dp(8),dp(16),dp(12));
        add(bar,label(getString(R.string.app_name)+"使用帮助",18,INK,true),0,40,1,0);
        Button done=button("完成",v->guide.dismiss());color(done,PANEL,MINT,0);
        add(bar,done,54,42,0,0);
        add(shell,bar,-1,-2,0,0);
        sections.setBackground(surface(BG,10,0));sections.setPadding(dp(3),dp(3),dp(3),dp(3));
        add(shell,sections,-1,-2,0,5);
        ScrollView pages=new ScrollView(this);
        pages.addView(content,new ScrollView.LayoutParams(-1,-2));
        content.setPadding(dp(3),0,dp(10),dp(14));
        add(shell,pages,-1,0,1,4);
        for(int i=0;i<GUIDE.length;i++){
            final String[] page=GUIDE[i];
            Button tab=button(page[0],v->{
                for(int j=0;j<sections.getChildCount();j++){
                    Button b=(Button)sections.getChildAt(j);
                    b.setSelected(b==v);
                    color(b,b==v?0xff1b3e3e:BG,b==v?MINT:SOFT,0);
                }
                content.removeAllViews();
                if(page==GUIDE[0])addAgentSetup(content);
                for(int k=1;k<page.length;k+=2){
                    TextView heading=label(page[k],15,INK,true);
                    heading.setAccessibilityHeading(true);
                    add(content,heading,-1,-2,0,14);
                    TextView body=label(page[k+1],14,0xffbdcbd6,false);
                    body.setLineSpacing(dp(3),1);
                    add(content,body,-1,-2,0,5);
                }
                pages.scrollTo(0,0);
            });
            add(sections,tab,0,37,1,i==0?0:3);
        }
        sections.getChildAt(0).performClick();
        Button settings=button("连接设置",v->{guide.dismiss();chooseService();});
        add(footer,settings,0,42,1,0);
        Button manage=button("连接管理",v->{guide.dismiss();manageConnection();});
        add(footer,manage,0,42,1,8);
        Button probe=button("键鼠自检",v->{
            if(hid.active()){alert("请先断开键鼠再自检");return;}
            guide.dismiss();permission(PROBE_GRANT);
        });
        add(footer,probe,0,42,1,8);
        add(shell,footer,-1,-2,0,7);
        show(new AlertDialog.Builder(this).setView(shell));
        guide=dialog;
        guide.getWindow().setBackgroundDrawable(surface(PANEL,16,0));
        sizeGuide();
        guide.setOnDismissListener(d->{
            if(guide==d){guide=null;guidePrompt=null;guideCopy=null;}
        });
    }
}
