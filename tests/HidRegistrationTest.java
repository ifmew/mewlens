package cn.fieldlens.mobile;

import android.bluetooth.*;
import android.content.Context;
import android.os.Handler;

/** Compile against small, deterministic platform fakes with tests/hid.py. */
public final class HidRegistrationTest implements LocalHid.Listener {
    private int passed,errors;
    public void onHidChange(){}
    public void onHidError(String error){errors++;}
    public void onProbeComplete(){passed++;}
    public static void main(String[] args){
        HidRegistrationTest ui=new HidRegistrationTest();
        LocalHid hid=new LocalHid(new Context(),ui);
        BluetoothHidDevice api=BluetoothAdapter.api;
        BluetoothDevice host=new BluetoothDevice();
        // Android 13 trace: method returns false but callback succeeds 24 ms later.
        hid.probe();
        Handler.tick(23);
        assert ui.errors==0 && ui.passed==0 && api.unregisters==0 && hid.active();
        Handler.tick(1);
        api.last.onAppStatusChanged(null,true);
        assert ui.passed==1 && api.unregisters==1 && api.connects==0 && !hid.active();
        System.out.println("Delayed 24ms registration after false return: OK");

        // Simulate an orphaned native registration, followed by a delayed stale callback.
        hid.link(host,"Test");
        BluetoothHidDevice.Callback first=api.last;
        Handler.tick(2201);
        assert api.unregisters==2 && api.connects==0;
        first.onAppStatusChanged(null,true);
        Handler.tick(901);
        assert api.last!=first && api.connects==0;
        api.last.onAppStatusChanged(null,true);
        api.last.onAppStatusChanged(null,true);
        assert api.connects==1 && !hid.connected();
        first.onConnectionStateChanged(host,BluetoothProfile.STATE_CONNECTED);
        assert !hid.connected();
        api.last.onConnectionStateChanged(host,BluetoothProfile.STATE_CONNECTED);
        assert hid.connected() && api.reports==0;
        Handler.tick(20000);
        assert hid.connected() && api.reports==0;
        InputGesture.Step shortcut=InputGesture.key("f",InputReports.CTRL).steps.get(0);
        assert hid.stroke(shortcut) && hid.busy() && api.report[0]==1 && api.report[2]==9;
        assert !hid.stroke(shortcut);
        Handler.tick(26);
        assert !hid.busy() && java.util.Arrays.equals(api.report,new byte[8]);
        assert hid.stroke(shortcut);
        hid.releaseKey();
        Handler.tick(200);
        assert !hid.busy() && api.reports==4 && java.util.Arrays.equals(api.report,new byte[8]);
        System.out.println("MCP keyboard press, release and cancellation: OK");
        for(String speed:new String[]{"normal","fast","turbo"}){
            int dwell=speed.equals("normal")?26:speed.equals("fast")?12:8;
            InputGesture line=InputGesture.text("aA!!",speed);
            int start=api.reports;
            for(InputGesture.Step step:line.steps){
                assert hid.stroke(step);
                Handler.tick(dwell-1);
                assert hid.busy() && !hid.stroke(step) && java.util.Arrays.equals(api.report,step.report(false));
                Handler.tick(1);
                assert !hid.busy() && java.util.Arrays.equals(api.report,new byte[8]);
                Handler.tick(dwell);
            }
            assert api.reports==start+8;
            // Cancel a pending release. A stale timer must not release the following key early.
            assert hid.stroke(line.steps.get(0));
            Handler.tick(3);hid.releaseKey();
            assert hid.stroke(shortcut);
            Handler.tick(25);
            assert hid.busy() && api.report[2]==9;
            Handler.tick(1);
            assert api.reports==start+12 && !hid.busy();
        }
        System.out.println("Native HID normal, fast and turbo timing, repeated characters and interrupted release: OK");
        hid.stop();
        System.out.println("One retry, stale callback, negative connect result: OK");

        int count=api.requests;
        hid.probe();
        Handler.tick(2201);
        hid.stop();
        Handler.tick(30000);
        assert api.requests==count+1 && ui.errors==0 && !hid.active();
        hid.probe();
        Handler.tick(2201);Handler.tick(901);Handler.tick(2300);
        assert ui.errors==1 && !hid.active() && api.requests==count+3;
        api.last.onAppStatusChanged(null,true);
        assert !hid.active() && ui.passed==1;
        System.out.println("Cancellation and bounded timeout: OK");

        int connects=api.connects,reports=api.reports;
        BluetoothDevice[] restored={null};
        hid.restoreHost((device,name)->restored[0]=device);
        api.last.onAppStatusChanged(null,true);
        assert !hid.active() && restored[0]==null && api.connects==connects;
        host.bondState=10;
        hid.restoreHost((device,name)->restored[0]=device);
        api.last.onAppStatusChanged(host,true);
        assert !hid.active() && restored[0]==null && api.connects==connects;
        host.bondState=BluetoothDevice.BOND_BONDED;
        hid.restoreHost((device,name)->restored[0]=device);
        api.last.onAppStatusChanged(host,true);
        assert restored[0]==host && api.connects==connects+1;
        api.last.onConnectionStateChanged(host,BluetoothProfile.STATE_CONNECTED);
        assert hid.connected() && api.reports==reports;
        hid.stop();
        api.last.onConnectionStateChanged(host,BluetoothProfile.STATE_CONNECTED);
        Handler.tick(20000);
        assert !hid.active() && api.connects==connects+1;
        System.out.println("Previous bonded host only, no input or reconnect after stop: OK");
        api.state=BluetoothProfile.STATE_CONNECTING;
        hid.link(host,"Test");
        api.last.onAppStatusChanged(null,true);
        connects=api.connects;reports=api.reports;
        Handler.tick(800);Handler.tick(800);
        assert api.connects==connects && !hid.connected();
        Handler.tick(800);Handler.tick(800);
        assert api.connects==connects+1 && !hid.connected();
        api.state=BluetoothProfile.STATE_CONNECTED;
        Handler.tick(800);
        assert hid.connected() && api.reports==reports;
        hid.stop();
        api.state=BluetoothProfile.STATE_CONNECTING;
        hid.link(host,"Test");
        api.last.onAppStatusChanged(null,true);
        hid.stop();
        Handler.tick(8000);
        assert !hid.connected() && api.connects==connects+1;
        System.out.println("Stale connecting state and missing callback, no replay: OK");
    }
}
