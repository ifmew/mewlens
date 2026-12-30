package cn.fieldlens.mobile;

import android.annotation.SuppressLint;
import android.bluetooth.*;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.util.List;
import java.util.function.BiConsumer;

/** A foreground accessory. A connection always starts with one selected bonded host. */
@SuppressLint("MissingPermission")
final class LocalHid {
    interface Listener {
        void onHidChange();
        void onHidError(String error);
        void onProbeComplete();
    }
    private final Context context;
    private final Listener listener;
    private final Handler queue=new Handler(Looper.getMainLooper());
    private final BluetoothAdapter adapter;
    private BluetoothHidDevice profile;
    private BluetoothDevice target;
    private BiConsumer<BluetoothDevice,String> restore;
    private Events registration;
    private int revision;
    private byte leds;
    private String label="";
    private boolean registered,linked,typing,probing,pairing;
    private final Runnable timeout=()->fail(pairing?"已结束等待配对":probing?"系统未响应键鼠自检，请检查蓝牙服务":"连接超时，请在电脑上确认配对和键鼠支持");
    LocalHid(Context c, Listener l){
        context=c;listener=l;
        BluetoothManager manager=(BluetoothManager)c.getSystemService(Context.BLUETOOTH_SERVICE);
        adapter=manager==null?null:manager.getAdapter();
    }
    BluetoothAdapter adapter(){return adapter;}
    boolean active(){return target!=null || probing || pairing || restore!=null;}
    boolean pairing(){return pairing;}
    boolean connected(){return linked;}
    boolean busy(){return typing || keyHeld;}
    String state(){
        if(registration!=null && registration.retry && !registered)return "正在重试注册…";
        if(probing)return "检测中…";
        if(pairing)return registered?"等待电脑配对":"正在准备…";
        if(linked)return label;
        if(active())return registered?"正在连接电脑…":"正在启动键鼠…";
        return "未连接";
    }
    void probe(){ if(!active())begin(null,"",0); }
    // Earlier builds left the last HID virtual cable with Android only.
    void restoreHost(BiConsumer<BluetoothDevice,String> remember){
        if(active())return;
        restore=remember;
        begin(null,"",0);
    }
    void waitForPair(int seconds){if(!active() && seconds>0)begin(null,"",Math.min(seconds,120));}
    void link(BluetoothDevice selected,String name){
        if(selected==null)return;
        if(pairing){
            // A system bond does not arm input. Require an explicit selection in this app.
            pairing=false;target=selected;label=name;
            queue.removeCallbacks(timeout);queue.postDelayed(timeout,16000);
            listener.onHidChange();if(registered)connectSelected();
        }else if(!active())begin(selected,name,0);
    }
    private void begin(BluetoothDevice selected,String name,int pairingSeconds){
        pairing=pairingSeconds>0; probing=selected==null && !pairing && restore==null;
        target=selected; label=name; final int ticket=++revision;
        listener.onHidChange();
        queue.postDelayed(timeout,pairing?pairingSeconds*1000L:16000);
        try{
            boolean ok=adapter.getProfileProxy(context,new BluetoothProfile.ServiceListener(){
                @Override public void onServiceConnected(int type,BluetoothProfile service){
                    if(ticket!=revision){adapter.closeProfileProxy(type,service);return;}
                    if(profile==service)return;
                    profile=(BluetoothHidDevice)service;
                    requestRegistration(ticket,false);
                }
                @Override public void onServiceDisconnected(int type){
                    if(ticket==revision)fail("蓝牙键鼠服务已中断");
                }
            },BluetoothProfile.HID_DEVICE);
            if(!ok)fail("本机不支持蓝牙 HID Device");
        }catch(RuntimeException e){fail("无法启动蓝牙键鼠，请确认附近设备权限");}
    }
    private void requestRegistration(int ticket,boolean retry){
        if(ticket!=revision || !active() || profile==null || registered)return;
        Events attempt=new Events(ticket,retry);
        registration=attempt;listener.onHidChange();
        try{
            BluetoothHidDeviceAppSdpSettings settings=new BluetoothHidDeviceAppSdpSettings(
                "Field Lens","Local keyboard & touchpad","Field Lens",
                BluetoothHidDevice.SUBCLASS1_COMBO,InputReports.descriptor());
            // On Android 13 the binder result may be false even when native registration
            // was queued. Only onAppStatusChanged(true) can arm the accessory.
            boolean sent=profile.registerApp(settings,null,null,context.getMainExecutor(),attempt);
            android.util.Log.i("FieldLensHid","Request "+(retry?2:1)+" accepted="+sent);
            queue.postDelayed(()->{
                if(!attempt.valid() || registered)return;
                if(retry){
                    fail("未收到系统的键鼠注册回调，请检查蓝牙服务和其他键鼠应用");
                    return;
                }
                // A previous timed-out registration can still hold the native profile.
                // Retire this callback before releasing it. Never retry reports or clicks.
                registration=null;
                try{profile.unregisterApp();}catch(RuntimeException ignored){}
                queue.postDelayed(()->requestRegistration(ticket,true),900);
            },sent?4200:2200);
        }catch(SecurityException e){fail("请允许应用使用附近设备");}
        catch(RuntimeException e){fail("系统未能启动蓝牙键鼠设备服务");}
    }
    private void connectSelected(){
        if(target==null || !registered || profile==null)return;
        try{
            List<BluetoothDevice> peers=profile.getConnectedDevices();
            for(BluetoothDevice d:peers)if(!target.equals(d))profile.disconnect(d);
            checkSelected(revision,0,false);
        }catch(RuntimeException e){fail("无法连接已选电脑");}
    }
    // On some hosts the profile is already CONNECTING at registration and
    // transitions without another callback. Only inspect the selected HID
    // device, never send test reports. The original connection deadline applies.
    private void checkSelected(int ticket,int poll,boolean sent){
        if(ticket!=revision || linked || target==null || !registered || profile==null)return;
        try{
            int state=profile.getConnectionState(target);
            if(poll==0 || poll==3 || poll==10)
                android.util.Log.i("FieldLensHid","Selected HID state="+state);
            if(state==BluetoothProfile.STATE_CONNECTED){established();return;}
            boolean ask=!sent && (state==BluetoothProfile.STATE_DISCONNECTED ||
                state==BluetoothProfile.STATE_CONNECTING && poll>=3);
            if(ask){
                boolean accepted=profile.connect(target);
                android.util.Log.i("FieldLensHid","Connect accepted="+accepted);
            }
            if(!linked && ticket==revision)
                queue.postDelayed(()->checkSelected(ticket,poll+1,sent||ask),800);
        }catch(RuntimeException e){fail("无法连接已选电脑");}
    }
    private final class Events extends BluetoothHidDevice.Callback {
        final int ticket;
        final boolean retry;
        Events(int n,boolean retry){ticket=n;this.retry=retry;}
        private boolean valid(){return this==registration && ticket==revision && active() && profile!=null;}
        private boolean isHost(BluetoothDevice d){return valid() && target!=null && target.equals(d);}
        @Override public void onAppStatusChanged(BluetoothDevice last,boolean ok){
            if(!valid())return;
            android.util.Log.i("FieldLensHid","Registration callback="+ok);
            if(!ok){fail("系统已停用蓝牙键鼠，请保持应用在前台");return;}
            if(registered)return;
            if(probing){stop();listener.onProbeComplete();return;}
            registered=true;
            if(restore!=null){
                try{
                    if(last==null || last.getBondState()!=BluetoothDevice.BOND_BONDED){stop();return;}
                    target=last;
                    label=last.getName();
                    if(label==null || label.trim().isEmpty())label="已配对电脑";
                    restore.accept(target,label);
                    restore=null;
                }catch(SecurityException e){fail("请允许应用使用附近设备");return;}
            }
            listener.onHidChange();
            if(!pairing)connectSelected();
        }
        @Override public void onConnectionStateChanged(BluetoothDevice d,int state){
            if(!valid() || d==null || probing || pairing || restore!=null)return;
            android.util.Log.i("FieldLensHid","Connection state="+state);
            if(!isHost(d)){
                if(state==BluetoothProfile.STATE_CONNECTED){
                    try{profile.disconnect(d);}catch(RuntimeException e){fail("蓝牙目标发生变化");}
                }
                return;
            }
            if(state==BluetoothProfile.STATE_CONNECTED && registered)established();
            else if(state==BluetoothProfile.STATE_DISCONNECTED && (linked||registered))
                fail("蓝牙连接已断开，未发送的按键已丢弃");
        }
        @Override public void onVirtualCableUnplug(BluetoothDevice d){
            if(isHost(d))fail("电脑已解除键鼠关联");
        }
        @Override public void onGetReport(BluetoothDevice d,byte type,byte id,int size){
            if(!isHost(d))return;
            byte[] data=null;
            if(type==BluetoothHidDevice.REPORT_TYPE_INPUT){
                if(id==InputReports.KEYBOARD)data=new byte[8];
                if(id==InputReports.POINTER)data=new byte[4];
            }else if(type==BluetoothHidDevice.REPORT_TYPE_OUTPUT && id==InputReports.KEYBOARD)data=new byte[]{leds};
            try{
                if(data!=null && (size==0||size>=data.length))profile.replyReport(d,type,id,data);
                else profile.reportError(d,BluetoothHidDevice.ERROR_RSP_INVALID_RPT_ID);
            }catch(RuntimeException e){fail("蓝牙报告失败");}
        }
        @Override public void onSetReport(BluetoothDevice d,byte type,byte id,byte[] bytes){
            if(!isHost(d))return;
            boolean good=type==BluetoothHidDevice.REPORT_TYPE_OUTPUT && id==InputReports.KEYBOARD && bytes!=null && bytes.length>0;
            if(good)leds=bytes[0];
            try{profile.reportError(d,good?BluetoothHidDevice.ERROR_RSP_SUCCESS:BluetoothHidDevice.ERROR_RSP_UNSUPPORTED_REQ);}
            catch(RuntimeException e){fail("蓝牙状态同步失败");}
        }
        @Override public void onInterruptData(BluetoothDevice d,byte id,byte[] data){
            if(isHost(d) && id==InputReports.KEYBOARD && data!=null && data.length>0)leds=data[0];
        }
        @Override public void onSetProtocol(BluetoothDevice d,byte protocol){
            if(isHost(d) && protocol!=BluetoothHidDevice.PROTOCOL_REPORT_MODE)fail("电脑要求不支持的启动键盘模式");
        }
    }
    private void established(){
        if(linked)return;
        queue.removeCallbacks(timeout);linked=true;listener.onHidChange();
    }
    private boolean write(int kind,byte[] report){
        if(!linked || profile==null || target==null)return false;
        try{if(profile.sendReport(target,kind,report))return true;}catch(RuntimeException ignored){}
        fail("蓝牙发送失败，已停止。请核对电脑上的实际输入");
        return false;
    }
    void move(int x,int y,int wheel){
        if(!typing)write(InputReports.POINTER,InputReports.pointer(0,x,y,wheel));
    }
    boolean pointerFrame(int buttons,int dx,int dy,int wheel){
        return !typing && write(InputReports.POINTER,InputReports.pointer(buttons,dx,dy,wheel));
    }
    void click(int button){
        if(!typing && write(InputReports.POINTER,InputReports.pointer(button,0,0,0)))
            write(InputReports.POINTER,new byte[4]);
    }
    void key(int usage,int modifiers){
        if(!typing && write(InputReports.KEYBOARD,InputReports.key(usage,modifiers)))
            write(InputReports.KEYBOARD,new byte[8]);
    }
    private boolean keyHeld;
    private final Runnable releaseStroke=this::releaseKey;
    boolean stroke(InputGesture.Step step){
        if(busy() || !write(InputReports.KEYBOARD,step.report((leds&2)!=0)))return false;
        keyHeld=true;
        queue.postDelayed(releaseStroke,step.delayMs/2);
        return true;
    }
    void releaseKey(){
        if(!keyHeld)return;
        queue.removeCallbacks(releaseStroke);
        keyHeld=false;
        write(InputReports.KEYBOARD,new byte[8]);
    }
    // Only a short printable line from the local editor. No automatic return or retries.
    boolean typeLine(String line){
        if(!linked || busy() || line.length()<1 || line.length()>InputReports.MAX_TEXT)return false;
        for(int i=0;i<line.length();i++)if(InputReports.character(line.charAt(i),false)==null)return false;
        typing=true;listener.onHidChange(); next(line,0,revision);return true;
    }
    private void next(String text,int n,int ticket){
        if(ticket!=revision || !linked)return;
        if(n==text.length()){typing=false;listener.onHidChange();return;}
        if(!write(InputReports.KEYBOARD,InputReports.character(text.charAt(n),(leds&2)!=0)))return;
        queue.postDelayed(()->{
            if(ticket==revision && write(InputReports.KEYBOARD,new byte[8]))
                queue.postDelayed(()->next(text,n+1,ticket),26);
        },26);
    }
    private void fail(String message){stop();listener.onHidError(message);}
    void stop(){
        revision++; queue.removeCallbacksAndMessages(null);keyHeld=false;
        BluetoothHidDevice old=profile; BluetoothDevice peer=target;
        boolean wasLinked=linked,wasRegistered=registered;
        registration=null;profile=null;target=null;restore=null;linked=typing=registered=probing=pairing=false;leds=0;label="";
        if(old!=null){
            if(peer!=null && wasLinked){
                try{old.sendReport(peer,InputReports.KEYBOARD,new byte[8]);}catch(RuntimeException ignored){}
                try{old.sendReport(peer,InputReports.POINTER,new byte[4]);}catch(RuntimeException ignored){}
            }
            if(peer!=null && wasRegistered)try{old.disconnect(peer);}catch(RuntimeException ignored){}
            try{old.unregisterApp();}catch(RuntimeException ignored){}
            try{adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE,old);}catch(RuntimeException ignored){}
        }
        listener.onHidChange();
    }
}
