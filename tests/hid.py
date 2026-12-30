"""Exercise both production transports with a controlled clock, without a radio or SDK."""
from gatt_stubs import STUBS
from pathlib import Path
from subprocess import run
from tempfile import TemporaryDirectory

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / "app/src/main/java/cn/fieldlens/mobile"
stubs = {
    'annotation.SuppressLint': 'public @interface SuppressLint {String[] value();}',
    'util.Log': 'public class Log {public static int i(String tag,String text){return 0;}}',
    'content.Context': '''public class Context {
        public static final String BLUETOOTH_SERVICE="bluetooth";
        public Object getSystemService(String name){return new android.bluetooth.BluetoothManager();}
        public java.util.concurrent.Executor getMainExecutor(){return Runnable::run;}
    }''',
    'os.Looper': 'public class Looper {public static Looper getMainLooper(){return new Looper();}}',
    'os.Handler': '''public class Handler {
        static long now;
        static java.util.Map<Runnable,Long> jobs=new java.util.LinkedHashMap<>();
        public Handler(Looper loop){}
        public void postDelayed(Runnable task,long millis){jobs.put(task,now+millis);}
        public void removeCallbacks(Runnable task){jobs.remove(task);}
        public void removeCallbacksAndMessages(Object token){jobs.clear();}
        public static void tick(long millis){
            now+=millis;
            for(Runnable r:new java.util.ArrayList<>(jobs.keySet()))
                if(jobs.containsKey(r) && jobs.get(r)<=now){jobs.remove(r);r.run();}
        }
    }''',
    'bluetooth.BluetoothManager': 'public class BluetoothManager {public BluetoothAdapter getAdapter(){return new BluetoothAdapter();}}',
    'bluetooth.BluetoothAdapter': '''public class BluetoothAdapter {
        public static final BluetoothHidDevice api=new BluetoothHidDevice();
        public boolean getProfileProxy(Object c,BluetoothProfile.ServiceListener l,int type){
            l.onServiceConnected(type,api);return true;
        }
        public void closeProfileProxy(int type,BluetoothProfile service){}
    }''',
    'bluetooth.BluetoothProfile': '''public interface BluetoothProfile {
        int STATE_CONNECTED=2,STATE_CONNECTING=1,STATE_DISCONNECTED=0,HID_DEVICE=19;
        interface ServiceListener {
            void onServiceConnected(int type,BluetoothProfile service);
            void onServiceDisconnected(int type);
        }
    }''',
    **STUBS,
    'bluetooth.BluetoothHidDeviceAppSdpSettings': '''public class BluetoothHidDeviceAppSdpSettings {
        public BluetoothHidDeviceAppSdpSettings(String a,String b,String c,int type,byte[] descriptor){}
    }''',
    'bluetooth.BluetoothHidDevice': '''public class BluetoothHidDevice implements BluetoothProfile {
        public static final int SUBCLASS1_COMBO=192,REPORT_TYPE_INPUT=1,REPORT_TYPE_OUTPUT=2,
            PROTOCOL_REPORT_MODE=1,ERROR_RSP_INVALID_RPT_ID=2,ERROR_RSP_SUCCESS=0,ERROR_RSP_UNSUPPORTED_REQ=3;
        public int requests,unregisters,connects,reports;
        public byte[] report;
        public Callback last;
        public boolean registerApp(Object settings,Object in,Object out,Object executor,Callback cb){
            last=cb;requests++;return false;
        }
        public boolean unregisterApp(){unregisters++;return true;}
        public boolean connect(BluetoothDevice target){connects++;return false;}
        public boolean disconnect(BluetoothDevice target){return true;}
        public int state=STATE_DISCONNECTED;
        public int getConnectionState(BluetoothDevice target){return state;}
        public java.util.List<BluetoothDevice> getConnectedDevices(){return java.util.Collections.emptyList();}
        public boolean sendReport(BluetoothDevice target,int type,byte[] bytes){reports++;report=bytes;return true;}
        public void replyReport(BluetoothDevice device,byte type,byte id,byte[] report){}
        public void reportError(BluetoothDevice device,int error){}
        public abstract static class Callback {
            public abstract void onAppStatusChanged(BluetoothDevice d,boolean result);
            public abstract void onConnectionStateChanged(BluetoothDevice d,int state);
            public abstract void onVirtualCableUnplug(BluetoothDevice d);
            public abstract void onGetReport(BluetoothDevice d,byte type,byte id,int size);
            public abstract void onSetReport(BluetoothDevice d,byte type,byte id,byte[] report);
            public abstract void onInterruptData(BluetoothDevice d,byte id,byte[] report);
            public abstract void onSetProtocol(BluetoothDevice d,byte protocol);
        }
    }'''
}
with TemporaryDirectory() as work:
    files = [SRC / name for name in ("LocalHid.java", "InputReports.java", "EmulStick.java", "InputLink.java", "InputGesture.java", "ActionLog.java")]
    files += [ROOT / "tests" / name for name in ("HidRegistrationTest.java", "EmulStickTest.java")]
    for name, body in stubs.items():
        package, _, cls = name.partition(".")
        file = Path(work) / (cls + ".java")
        file.write_text("package android." + package + ";\n" + body, encoding="utf-8")
        files.append(file)
    run(["javac", "--release", "8", "-Xlint:-options", "-encoding", "UTF-8", "-d", work, *files], check=True)
    run(["java", "-ea", "-cp", work, "cn.fieldlens.mobile.HidRegistrationTest"], check=True)
    run(["java", "-ea", "-cp", work, "cn.fieldlens.mobile.EmulStickTest"], check=True)
