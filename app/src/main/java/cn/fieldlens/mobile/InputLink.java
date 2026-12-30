package cn.fieldlens.mobile;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import java.util.function.BiConsumer;

/** Single foreground target shared by the manual controls and MCP. */
final class InputLink {
    private final LocalHid direct;
    private final EmulStick stick;
    private boolean gesturing, directHeld;
    interface Manual { void input(ActionLog.Kind kind,int x,int y,int button); }
    Manual manual;

    InputLink(Context context,LocalHid.Listener listener){
        direct=new LocalHid(context,listener);
        stick=new EmulStick(context,listener);
    }
    BluetoothAdapter adapter(){return direct.adapter();}
    boolean active(){return direct.active() || stick.active();}
    boolean connected(){return direct.connected() || stick.connected();}
    boolean pairing(){return direct.pairing();}
    boolean busy(){return gesturing || (stick.active()?stick.typing():direct.busy());}
    boolean idle(){return stick.active()?stick.idle():!direct.busy();}
    boolean nativeKeyboard(){return !stick.active() && direct.connected();}
    String state(){return stick.active()?stick.state():direct.state();}

    void probe(){if(!active())direct.probe();}
    void restoreHost(BiConsumer<BluetoothDevice,String> remember){if(!active())direct.restoreHost(remember);}
    void waitForPair(int seconds){if(!active())direct.waitForPair(seconds);}
    void link(BluetoothDevice device,String name){if(!stick.active())direct.link(device,name);}
    void linkReceiver(BluetoothDevice device,String suffix){if(!active())stick.connect(device,suffix);}

    void move(int x,int y,int wheel){
        if(busy() || !connected())return;
        if(manual!=null)manual.input(wheel==0?ActionLog.Kind.move:ActionLog.Kind.scroll,x,wheel==0?y:wheel,0);
        if(stick.active())stick.move(x,y,wheel);else direct.move(x,y,wheel);
    }
    void click(int button){
        if(busy() || !connected())return;
        if(manual!=null)manual.input(ActionLog.Kind.click,0,0,button);
        if(stick.active())stick.click(button);else direct.click(button);
    }
    void key(int usage,int modifiers){
        if(busy() || !connected())return;
        if(manual!=null)manual.input(ActionLog.Kind.key,0,0,0);
        if(stick.active())stick.key(usage,modifiers);else direct.key(usage,modifiers);
    }
    boolean typeLine(String text){
        boolean accepted=!gesturing && (stick.active()?stick.typeLine(text):direct.typeLine(text));
        if(accepted && manual!=null)manual.input(ActionLog.Kind.text,0,0,0);
        return accepted;
    }
    boolean beginGesture(){
        if(!connected() || !idle() || gesturing)return false;
        gesturing=true;
        return true;
    }
    boolean frame(InputGesture.Step step){
        if(!gesturing || !connected() || !idle())return false;
        if(step.key!=null)return stick.active()?stick.stroke(step):direct.stroke(step);
        if(stick.active())return stick.pointerFrame(step.buttons,step.dx,step.dy,step.wheel);
        if(!direct.pointerFrame(step.buttons,step.dx,step.dy,step.wheel))return false;
        directHeld=step.buttons!=0;
        return true;
    }
    void finishGesture(){
        gesturing=false;
        direct.releaseKey();
        if(directHeld && direct.connected())direct.pointerFrame(0,0,0,0);
        directHeld=false;
        stick.releasePointer();
    }
    void stop(){
        finishGesture();
        if(stick.active())stick.stop();else direct.stop();
    }
}
