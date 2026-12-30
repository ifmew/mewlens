package cn.fieldlens.mobile;

import android.annotation.SuppressLint;
import android.bluetooth.*;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import java.util.ArrayDeque;
import java.util.UUID;

/** Foreground BLE central for the documented EmulStick composite keyboard and mouse.
 *  https://www.emulstick.com/files/emulstick_ble_v0.93.pdf
 *  All callbacks and calls run on the main looper. Only one GATT operation at a time.
 */
@SuppressLint("MissingPermission")
@SuppressWarnings("deprecation")
final class EmulStick extends BluetoothGattCallback {
    private static UUID uuid(String id){return UUID.fromString("0000"+id+"-0000-1000-8000-00805f9b34fb");}
    static final UUID SERVICE=uuid("f800"), KEYBOARD=uuid("f801"), MOUSE=uuid("f803");
    private static final UUID CCCD=uuid("2902");
    private enum Phase { OFF, LINK, DISCOVER, SUBSCRIBE, READ_LED, READY, CLOSING }
    private final Context context;
    private final LocalHid.Listener listener;
    private final Handler main=new Handler(Looper.getMainLooper());
    private Phase phase=Phase.OFF;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic keyboard,mouse;
    private String suffix;
    private boolean caps,typing,spacing;
    private final ArrayDeque<Stroke> queue=new ArrayDeque<>();
    private BluetoothGattCharacteristic held,inFlight;
    private boolean releasing, pointerHeld;
    private final Runnable timeout=()->fail(connected()?"接收器发送超时，请核对电脑上的输入":"连接超时，请确认接收器已插好");
    private static final int INTERVAL_MS=InputGesture.NORMAL_MS/2;
    private int dwellMs=INTERVAL_MS;

    EmulStick(Context context,LocalHid.Listener listener){this.context=context;this.listener=listener;}
    boolean active(){return phase!=Phase.OFF;}
    boolean connected(){return phase==Phase.READY;}
    boolean typing(){return typing;}
    boolean idle(){return connected() && inFlight==null && held==null && queue.isEmpty() && !spacing && !typing;}
    String state(){
        switch(phase){
            case READY:return "EmulStick · "+suffix;
            case CLOSING:return "断开中…";
            case LINK:return "正在连接接收器…";
            default:return "正在核对键鼠服务…";
        }
    }

    void connect(BluetoothDevice device,String label){
        if(active() || device==null)return;
        suffix=label;phase=Phase.LINK;
        try{
            // autoConnect=false. No silent reconnect to a receiver after stopping.
            gatt=device.connectGatt(context,false,this,BluetoothDevice.TRANSPORT_LE,
                BluetoothDevice.PHY_LE_1M_MASK,new Handler(Looper.getMainLooper()));
            if(gatt==null){fail("无法打开接收器连接");return;}
            main.postDelayed(timeout,15000);
            listener.onHidChange();
        }catch(RuntimeException e){fail("无法连接接收器，请检查蓝牙及附近设备权限");}
    }
    @Override public void onConnectionStateChange(BluetoothGatt g,int status,int state){
        if(g!=gatt)return;
        if(status!=BluetoothGatt.GATT_SUCCESS || state==BluetoothProfile.STATE_DISCONNECTED){
            boolean stopping=phase==Phase.CLOSING;
            close();
            if(!stopping)listener.onHidError("EmulStick 连接断开，已丢弃待发输入");
        }else if(phase==Phase.LINK && state==BluetoothProfile.STATE_CONNECTED){
            phase=Phase.DISCOVER;
            try{if(g.discoverServices())return;}catch(RuntimeException ignored){}
            fail("无法查询接收器服务");
        }
    }
    @Override public void onServiceChanged(BluetoothGatt g){
        if(g==gatt && phase!=Phase.CLOSING)fail("接收器服务发生变化，请重新选择设备");
    }
    private static boolean has(BluetoothGattCharacteristic c,int property){
        return c!=null && (c.getProperties()&property)!=0;
    }
    @Override public void onServicesDiscovered(BluetoothGatt g,int status){
        if(g!=gatt || phase!=Phase.DISCOVER)return;
        BluetoothGattService service=status==BluetoothGatt.GATT_SUCCESS?g.getService(SERVICE):null;
        if(service!=null){
            keyboard=service.getCharacteristic(KEYBOARD);
            mouse=service.getCharacteristic(MOUSE);
        }
        if(!has(keyboard,BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) ||
           !has(mouse,BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)){
            fail("未找到 EmulStick 键鼠服务，请确认接收器处于组合键鼠模式");return;
        }
        // F801 also carries the host's keyboard LED byte. Subscribe before the initial read.
        BluetoothGattDescriptor config=keyboard.getDescriptor(CCCD);
        if(config!=null && has(keyboard,BluetoothGattCharacteristic.PROPERTY_NOTIFY)){
            phase=Phase.SUBSCRIBE;
            try{
                if(g.setCharacteristicNotification(keyboard,true)){
                    byte[] value=BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE;
                    if(Build.VERSION.SDK_INT>=33){
                        if(g.writeDescriptor(config,value)==BluetoothStatusCodes.SUCCESS)return;
                    }else if(config.setValue(value) && g.writeDescriptor(config))return;
                }
            }catch(RuntimeException e){fail("无法订阅接收器键盘状态");return;}
        }
        readLeds();
    }
    @Override public void onDescriptorWrite(BluetoothGatt g,BluetoothGattDescriptor d,int status){
        if(g==gatt && phase==Phase.SUBSCRIBE && d.getCharacteristic()==keyboard && CCCD.equals(d.getUuid())){
            if(status!=BluetoothGatt.GATT_SUCCESS){fail("接收器键盘状态订阅失败");return;}
            readLeds();
        }
    }
    private void readLeds(){
        if(has(keyboard,BluetoothGattCharacteristic.PROPERTY_READ)){
            phase=Phase.READ_LED;
            try{if(gatt.readCharacteristic(keyboard))return;}catch(RuntimeException ignored){}
            fail("无法读取接收器键盘状态");return;
        }
        ready();
    }
    @Override public void onCharacteristicRead(BluetoothGatt g,BluetoothGattCharacteristic c,int status){
        onCharacteristicRead(g,c,c.getValue(),status);
    }
    @Override public void onCharacteristicRead(BluetoothGatt g,BluetoothGattCharacteristic c,byte[] data,int status){
        if(g!=gatt || phase!=Phase.READ_LED || c!=keyboard)return;
        if(status!=BluetoothGatt.GATT_SUCCESS){fail("接收器键盘状态读取失败");return;}
        updateLeds(data);ready();
    }
    @Override public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic c){
        onCharacteristicChanged(g,c,c.getValue());
    }
    @Override public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic c,byte[] data){
        if(g==gatt && c==keyboard && phase!=Phase.CLOSING)updateLeds(data);
    }
    private void updateLeds(byte[] data){if(data!=null && data.length==1)caps=(data[0]&2)!=0;}
    private void ready(){main.removeCallbacks(timeout);phase=Phase.READY;listener.onHidChange();}

    private static final class Stroke {
        final byte[] key;
        final int button,dwellMs;
        int x,y,scroll;
        Stroke(byte[] key,int button){this(key,button,INTERVAL_MS);}
        Stroke(byte[] key,int button,int dwellMs){this.key=key;this.button=button;this.dwellMs=dwellMs;}
        boolean motion(){return key==null && button==0;}
    }
    void move(int x,int y,int wheel){
        if(!connected() || typing)return;
        Stroke last=queue.peekLast();
        // Combine only adjacent motion. Never coalesce across a click or key.
        if(last==null || !last.motion()){last=new Stroke(null,0);queue.addLast(last);}
        last.x+=x;last.y+=y;last.scroll+=wheel;
        pump();
    }
    void click(int button){
        if(connected() && !typing && (button==1 || button==2))enqueue(new Stroke(null,button));
    }
    // Gesture frames include their own releases. Wait for each GATT callback before
    // accepting the next frame, without combining motion or synthesizing a click.
    boolean pointerFrame(int buttons,int dx,int dy,int wheel){
        if(!idle())return false;
        dwellMs=INTERVAL_MS;
        if(buttons!=0)pointerHeld=true;
        send(mouse,InputReports.stickPointer(buttons,dx,dy,wheel),false);
        if(connected() && buttons==0)pointerHeld=false;
        return connected();
    }
    void releasePointer(){
        if(!pointerHeld || !connected())return;
        pointerHeld=false;
        held=mouse;
        pump();
    }
    void key(int usage,int modifiers){
        if(connected() && !typing)enqueue(new Stroke(InputReports.key(usage,modifiers),0));
    }
    boolean stroke(InputGesture.Step step){
        if(!idle())return false;
        enqueue(new Stroke(step.report(caps),0,step.delayMs/2));
        return connected();
    }
    private void enqueue(Stroke event){
        if(queue.size()>=16){fail("接收器忙，已停止发送，请检查电脑上的输入");return;}
        queue.addLast(event);pump();
    }
    boolean typeLine(String text){
        if(!idle() || text==null || text.isEmpty() || text.length()>InputReports.MAX_TEXT)return false;
        for(int i=0;i<text.length();i++)if(InputReports.character(text.charAt(i),caps)==null)return false;
        for(int i=0;i<text.length();i++)queue.addLast(new Stroke(InputReports.character(text.charAt(i),caps),0));
        typing=true;listener.onHidChange();pump();return true;
    }
    private void pump(){
        if(inFlight!=null || spacing)return;
        if(held!=null){
            send(held,new byte[held==keyboard?8:6],true);
        }else if(phase==Phase.CLOSING){
            close();
        }else if(connected()){
            Stroke event=queue.pollFirst();
            if(event==null){
                if(typing){typing=false;listener.onHidChange();}
                return;
            }
            BluetoothGattCharacteristic c=event.key==null?mouse:keyboard;
            dwellMs=event.dwellMs;
            if(!event.motion())held=c;
            send(c,event.key!=null?event.key:InputReports.stickPointer(event.button,event.x,event.y,event.scroll),false);
        }
    }
    private void send(BluetoothGattCharacteristic c,byte[] data,boolean release){
        int mode=BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE;
        boolean accepted=false;
        inFlight=c;releasing=release;
        try{
            if(Build.VERSION.SDK_INT>=33)accepted=gatt.writeCharacteristic(c,data,mode)==BluetoothStatusCodes.SUCCESS;
            else{
                c.setWriteType(mode);
                accepted=c.setValue(data) && gatt.writeCharacteristic(c);
            }
        }catch(RuntimeException ignored){}
        if(!accepted){
            held=null;inFlight=null;
            if(phase==Phase.CLOSING)close();else fail("接收器拒绝写入，已停止发送");
        }else if(connected())main.postDelayed(timeout,1500);
    }
    @Override public void onCharacteristicWrite(BluetoothGatt g,BluetoothGattCharacteristic c,int status){
        if(g!=gatt || c!=inFlight || inFlight==null)return;
        main.removeCallbacks(timeout);inFlight=null;
        boolean wasRelease=releasing;
        if(wasRelease)held=null;
        if(phase==Phase.CLOSING){pump();return;}
        if(status!=BluetoothGatt.GATT_SUCCESS){fail("接收器发送失败，请检查电脑上的输入");return;}
        // A write callback acknowledges local transmission only. Leave a short dwell before release.
        if(held!=null || wasRelease){
            spacing=true;
            main.postDelayed(()->{spacing=false;pump();},dwellMs);
        }else pump();
    }
    private void fail(String reason){stop();listener.onHidError(reason);}
    void stop(){
        if(!active() || phase==Phase.CLOSING)return;
        phase=Phase.CLOSING;main.removeCallbacksAndMessages(null);
        queue.clear();typing=spacing=false;
        if(pointerHeld){held=mouse;pointerHeld=false;}
        if(held==null){close();return;}
        // If a press is already on the wire only its matching all-up may still be sent.
        main.postDelayed(this::close,350);listener.onHidChange();pump();
    }
    private void close(){
        main.removeCallbacksAndMessages(null);
        BluetoothGatt old=gatt;gatt=null;
        phase=Phase.OFF;keyboard=mouse=held=inFlight=null;
        queue.clear();caps=typing=spacing=releasing=pointerHeld=false;suffix=null;
        if(old!=null){
            try{old.disconnect();}catch(RuntimeException ignored){}
            try{old.close();}catch(RuntimeException ignored){}
        }
        listener.onHidChange();
    }
}
