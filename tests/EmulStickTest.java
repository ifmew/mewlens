package cn.fieldlens.mobile;

import android.bluetooth.*;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import java.util.Arrays;

/** Drive the production GATT callback through the deterministic platform in tests/hid.py. */
public final class EmulStickTest implements LocalHid.Listener {
    private int errors;
    private final InputLink input=new InputLink(new Context(),this);
    public void onHidChange(){}
    public void onHidError(String message){errors++;}
    public void onProbeComplete(){throw new AssertionError();}
    private BluetoothGatt begin(){
        input.linkReceiver(new BluetoothDevice(),"AB:CD");
        BluetoothGatt g=BluetoothDevice.latest;
        assert input.active() && !input.connected() && !g.closed;
        input.link(new BluetoothDevice(),"Laptop");input.probe();
        assert BluetoothAdapter.api.requests==0;
        g.cb.onConnectionStateChange(g,0,BluetoothProfile.STATE_CONNECTED);
        assert g.discovery;
        return g;
    }
    private BluetoothGatt ready(){
        BluetoothGatt g=begin();
        g.cb.onServicesDiscovered(g,0);
        assert g.notify && g.configured && !input.connected();
        g.cb.onDescriptorWrite(g,g.keyboard.desc,0);
        assert g.read && !input.connected();
        if(Build.VERSION.SDK_INT>=33)g.cb.onCharacteristicRead(g,g.keyboard,new byte[]{2},0);
        else{g.keyboard.setValue(new byte[]{2});g.cb.onCharacteristicRead(g,g.keyboard,0);}
        assert input.connected() && input.idle() && g.writes==0;
        return g;
    }
    private void run(){
        BluetoothGatt missing=begin();
        missing.mouse=null;
        missing.cb.onServicesDiscovered(missing,0);
        assert errors==1 && missing.closed && !input.active() && missing.writes==0;
        BluetoothGatt timeout=begin();
        Handler.tick(15001);
        assert errors==2 && timeout.closed && !input.active();
        BluetoothGatt g=ready();
        timeout.cb.onConnectionStateChange(timeout,0,BluetoothProfile.STATE_DISCONNECTED);
        assert input.connected();
        assert !input.typeLine("Hello\n") && !input.typeLine("") && !input.typeLine("中文");
        assert input.typeLine("a");
        assert g.sent==g.keyboard && Arrays.equals(g.last,InputReports.key(4,2));
        input.click(1);input.key(79,0);
        assert g.writes==1 && input.busy();
        g.ack(0);Handler.tick(26);
        assert Arrays.equals(g.last,new byte[8]);g.ack(0);Handler.tick(26);
        assert input.idle() && !input.busy();
        g.cb.onCharacteristicChanged(g,g.keyboard,new byte[]{0});
        assert input.typeLine("a") && g.last[0]==0;
        g.ack(0);Handler.tick(26);g.ack(0);Handler.tick(26);
        input.move(500,-300,1);
        assert g.sent==g.mouse && Arrays.equals(g.last,new byte[]{0,-12,1,-44,-2,1});
        input.move(20,0,1);input.move(15,-3,-2);input.click(2);
        assert !input.idle() && g.writes==5;
        g.ack(0);assert Arrays.equals(g.last,new byte[]{0,35,0,-3,-1,-1});
        g.ack(0);assert Arrays.equals(g.last,new byte[]{2,0,0,0,0,0});
        input.key(80,0);
        input.stop();
        assert !input.connected() && !g.closed;
        g.ack(0);assert g.sent==g.mouse && Arrays.equals(g.last,new byte[6]);g.ack(0);
        Handler.tick(3000);assert g.closed && g.writes==8 && !input.active();
        g=ready();input.key(82,0);g.ack(0);input.stop();
        assert g.writes==2 && Arrays.equals(g.last,new byte[8]);
        Handler.tick(351);assert g.closed && !input.active();
        g=ready();g.refuse=true;input.click(1);
        assert g.closed && errors==3 && !input.active();
        g=ready();input.typeLine("Lens42");Handler.tick(1501);Handler.tick(351);
        assert errors==4 && g.writes==1 && g.closed && !input.active();
        g=ready();input.key(79,0);g.ack(133);
        assert g.writes==2 && Arrays.equals(g.last,new byte[8]);g.ack(0);
        assert g.closed && errors==5;
        g=ready();input.typeLine("abc");
        g.cb.onConnectionStateChange(g,0,BluetoothProfile.STATE_DISCONNECTED);
        Handler.tick(5000);
        assert g.closed && errors==6 && g.writes==1 && !input.active();
        g=ready();assert g.writes==0;
        assert input.beginGesture();
        assert !input.beginGesture();
        InputGesture drag=InputGesture.move(-42,9,true);
        assert input.frame(drag.steps.get(0));
        assert g.last[0]==1;
        g.ack(0);
        assert input.frame(drag.steps.get(1));
        assert Arrays.equals(g.last,InputReports.stickPointer(1,-42,9,0));
        input.finishGesture();
        g.ack(0);Handler.tick(26);
        assert Arrays.equals(g.last,new byte[6]);
        g.ack(0);Handler.tick(26);
        assert input.idle() && g.writes==3;
        assert input.beginGesture();
        InputGesture line=InputGesture.text("aB");
        assert input.frame(line.steps.get(0));
        assert !input.frame(line.steps.get(1));
        assert g.sent==g.keyboard && Arrays.equals(g.last,InputReports.key(4,2));
        g.ack(0);Handler.tick(26);
        assert Arrays.equals(g.last,new byte[8]);g.ack(0);Handler.tick(26);
        assert input.idle() && input.frame(line.steps.get(1));
        assert Arrays.equals(g.last,InputReports.key(5,0));
        input.finishGesture();
        g.ack(0);Handler.tick(26);
        assert Arrays.equals(g.last,new byte[8]);g.ack(0);Handler.tick(26);
        assert input.idle() && g.writes==7;
        for(String speed:new String[]{"normal","fast","turbo"}){
            int dwell=speed.equals("normal")?26:speed.equals("fast")?12:8;
            InputGesture typed=InputGesture.text("xx",speed);
            int before=g.writes;
            assert input.beginGesture() && input.frame(typed.steps.get(0));
            Handler.tick(52); // Never outrun a delayed GATT write, even in turbo.
            assert !input.idle() && !input.frame(typed.steps.get(1)) && g.writes==before+1;
            g.ack(0);Handler.tick(dwell-1);
            assert g.writes==before+1 && !input.idle();
            Handler.tick(1);
            assert g.writes==before+2 && Arrays.equals(g.last,new byte[8]);
            g.ack(0);Handler.tick(dwell-1);
            assert !input.idle();
            Handler.tick(1);
            assert input.frame(typed.steps.get(1));
            input.finishGesture();
            g.ack(0);Handler.tick(dwell);
            assert g.writes==before+4 && Arrays.equals(g.last,new byte[8]);
            g.ack(0);Handler.tick(dwell);
            assert input.idle();
        }
        // A quick MCP call must never accelerate subsequent manual keys.
        input.key(80,0);g.ack(0);Handler.tick(25);
        assert g.last[2]==80;
        Handler.tick(1);assert Arrays.equals(g.last,new byte[8]);g.ack(0);Handler.tick(26);
        assert input.idle();
        input.stop();
        assert g.closed;
        System.out.println("EmulStick API "+Build.VERSION.SDK_INT+": setup, routing, keyboard, mouse, cancellation and errors OK");
    }
    public static void main(String[] args){
        for(int api:new int[]{29,33,35}){Build.VERSION.SDK_INT=api;new EmulStickTest().run();}
    }
}
