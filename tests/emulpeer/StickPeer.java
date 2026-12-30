package cn.fieldlens.fixture;

import android.app.Activity;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.os.*;
import android.util.Log;
import android.widget.TextView;
import java.util.*;

/** Test-only GATT peripheral for a second, disposable emulator. Counts test events only. */
public final class StickPeer extends Activity {
    private static final String TAG="LensStickPeer";
    private static UUID id(String n){return UUID.fromString("0000"+n+"-0000-1000-8000-00805f9b34fb");}
    private static final UUID SERVICE=id("f800"),KEY=id("f801"),MOUSE=id("f803"),LED=id("2902");
    private BluetoothGattServer server;
    private BluetoothLeAdvertiser radio;
    private int keys,keyUps,left,right,buttonUps,moves,wheels,invalid,letters;
    private boolean keyDown,buttonDown;
    private TextView view;
    private void status(String state){
        String msg=state+" keys="+keys+"/"+keyUps+" Lens42="+letters+" clicks="+left+"/"+right+
            " ups="+buttonUps+" move="+moves+" wheel="+wheels+" invalid="+invalid;
        Log.i(TAG,msg);runOnUiThread(()->view.setText(msg));
    }
    private final AdvertiseCallback advertising=new AdvertiseCallback(){
        @Override public void onStartSuccess(AdvertiseSettings config){status("Advertising");}
        @Override public void onStartFailure(int error){status("Advertising error "+error);}
    };
    private final BluetoothGattServerCallback events=new BluetoothGattServerCallback(){
        @Override public void onServiceAdded(int code,BluetoothGattService service){
            if(code!=0 || radio==null){status("Service error "+code);return;}
            radio.startAdvertising(new AdvertiseSettings.Builder().setConnectable(true)
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY).build(),
                new AdvertiseData.Builder().addServiceUuid(new ParcelUuid(SERVICE)).build(),advertising);
        }
        @Override public void onConnectionStateChange(BluetoothDevice dev,int code,int state){
            status(state==BluetoothProfile.STATE_CONNECTED?"Connected":"Disconnected");
        }
        @Override public void onCharacteristicReadRequest(BluetoothDevice d,int req,int off,BluetoothGattCharacteristic c){
            server.sendResponse(d,req,0,0,new byte[]{0});status("LED read");
        }
        @Override public void onDescriptorWriteRequest(BluetoothDevice d,int req,BluetoothGattDescriptor desc,
                boolean prepared,boolean respond,int off,byte[] value){
            if(respond)server.sendResponse(d,req,0,0,value);
            if(!Arrays.equals(value,BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE))invalid++;
            status("Subscribed");
        }
        @Override public void onCharacteristicWriteRequest(BluetoothDevice d,int req,BluetoothGattCharacteristic c,
                boolean prepared,boolean respond,int off,byte[] v){
            if(respond)server.sendResponse(d,req,0,0,null);
            if(prepared || off!=0 || respond)invalid++;
            if(KEY.equals(c.getUuid()) && v.length==8){
                if(Arrays.equals(v,new byte[8])){if(!keyDown)invalid++;keyDown=false;keyUps++;}
                else{
                    if(keyDown)invalid++;
                    keys++;keyDown=true;
                    int[] test={15,8,17,22,33,31};
                    if(letters<6 && v[2]==test[letters] && v[0]==(letters==0?2:0))letters++;
                }
            }else if(MOUSE.equals(c.getUuid()) && v.length==6){
                if(v[0]!=0){
                    if(buttonDown)invalid++;
                    buttonDown=true;
                    if(v[0]==1)left++;else if(v[0]==2)right++;else invalid++;
                }else if(buttonDown){buttonDown=false;buttonUps++;}
                if(v[1]!=0 || v[2]!=0 || v[3]!=0 || v[4]!=0)moves++;
                if(v[5]!=0)wheels++;
            }else invalid++;
            status("Report");
        }
    };
    @Override public void onCreate(Bundle state){
        super.onCreate(state);view=new TextView(this);view.setTextSize(22);setContentView(view);
        BluetoothManager manager=getSystemService(BluetoothManager.class);
        radio=manager.getAdapter().getBluetoothLeAdvertiser();
        server=manager.openGattServer(this,events);
        if(server==null || radio==null){status("Bluetooth unavailable");return;}
        BluetoothGattService s=new BluetoothGattService(SERVICE,BluetoothGattService.SERVICE_TYPE_PRIMARY);
        BluetoothGattCharacteristic key=new BluetoothGattCharacteristic(KEY,
            BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE|BluetoothGattCharacteristic.PROPERTY_NOTIFY|
            BluetoothGattCharacteristic.PROPERTY_READ,BluetoothGattCharacteristic.PERMISSION_READ|BluetoothGattCharacteristic.PERMISSION_WRITE);
        key.addDescriptor(new BluetoothGattDescriptor(LED,BluetoothGattDescriptor.PERMISSION_READ|BluetoothGattDescriptor.PERMISSION_WRITE));s.addCharacteristic(key);
        if(!getIntent().getBooleanExtra("missingMouse",false))
            s.addCharacteristic(new BluetoothGattCharacteristic(MOUSE,
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,BluetoothGattCharacteristic.PERMISSION_WRITE));
        if(!server.addService(s))status("Add service failed");
    }
    @Override public void onStop(){
        if(radio!=null)radio.stopAdvertising(advertising);
        if(server!=null)server.close();
        super.onStop();finish();
    }
}
