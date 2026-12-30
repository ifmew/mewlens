"""Small deterministic Android GATT surface used only by tests/hid.py."""
STUBS = {
    'os.Build': 'public class Build {public static class VERSION {public static int SDK_INT;}}',
    'bluetooth.BluetoothStatusCodes': 'public class BluetoothStatusCodes {public static final int SUCCESS=0;}',
    'bluetooth.BluetoothDevice': '''public class BluetoothDevice {
        public static final int TRANSPORT_LE=2,PHY_LE_1M_MASK=1;
        public static final int BOND_BONDED=12;
        public int bondState=BOND_BONDED;
        public int getBondState(){return bondState;}
        public String getName(){return "Laptop";}
        public static BluetoothGatt latest;
        public BluetoothGatt connectGatt(android.content.Context c,boolean auto,BluetoothGattCallback cb,
                int transport,int phy,android.os.Handler handler){
            assert !auto && transport==TRANSPORT_LE;
            return latest=new BluetoothGatt(cb);
        }
    }''',
    'bluetooth.BluetoothGattCallback': '''public class BluetoothGattCallback {
        public void onConnectionStateChange(BluetoothGatt g,int status,int state){}
        public void onServiceChanged(BluetoothGatt g){}
        public void onServicesDiscovered(BluetoothGatt g,int status){}
        public void onDescriptorWrite(BluetoothGatt g,BluetoothGattDescriptor d,int status){}
        public void onCharacteristicRead(BluetoothGatt g,BluetoothGattCharacteristic c,int status){}
        public void onCharacteristicRead(BluetoothGatt g,BluetoothGattCharacteristic c,byte[] data,int status){}
        public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic c){}
        public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic c,byte[] data){}
        public void onCharacteristicWrite(BluetoothGatt g,BluetoothGattCharacteristic c,int status){}
    }''',
    'bluetooth.BluetoothGattCharacteristic': '''public class BluetoothGattCharacteristic {
        public static final int PROPERTY_WRITE_NO_RESPONSE=4,PROPERTY_READ=2,PROPERTY_NOTIFY=16,WRITE_TYPE_NO_RESPONSE=1;
        public final BluetoothGattDescriptor desc=new BluetoothGattDescriptor(this);
        private byte[] value;
        public boolean setValue(byte[] b){value=b;return true;}
        public byte[] getValue(){return value;}
        public void setWriteType(int type){assert type==1;}
        public BluetoothGattDescriptor getDescriptor(java.util.UUID id){return id.equals(desc.getUuid())?desc:null;}
        public int getProperties(){return 22;}
    }''',
    'bluetooth.BluetoothGattDescriptor': '''public class BluetoothGattDescriptor {
        public static final byte[] ENABLE_NOTIFICATION_VALUE={1,0};
        final BluetoothGattCharacteristic c;
        BluetoothGattDescriptor(BluetoothGattCharacteristic ch){c=ch;}
        public boolean setValue(byte[] b){return java.util.Arrays.equals(b,ENABLE_NOTIFICATION_VALUE);}
        public BluetoothGattCharacteristic getCharacteristic(){return c;}
        public java.util.UUID getUuid(){return java.util.UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");}
    }''',
    'bluetooth.BluetoothGattService': '''public class BluetoothGattService {
        public BluetoothGattCharacteristic keyboard=new BluetoothGattCharacteristic(),mouse=new BluetoothGattCharacteristic();
        public BluetoothGattCharacteristic getCharacteristic(java.util.UUID id){
            switch(id.toString().substring(4,8)){case "f801":return keyboard;case "f803":return mouse;
                default:throw new AssertionError("unexpected channel "+id);}
        }
    }''',
    'bluetooth.BluetoothGatt': '''public class BluetoothGatt extends BluetoothGattService {
        public static final int GATT_SUCCESS=0;
        public BluetoothGattCallback cb;
        public BluetoothGattCharacteristic sent;
        public boolean discovery,configured,notify,read,refuse,closed,pending;
        public int writes;
        public byte[] last;
        BluetoothGatt(BluetoothGattCallback c){cb=c;}
        public boolean discoverServices(){return discovery=true;}
        public BluetoothGattService getService(java.util.UUID id){
            assert id.toString().equals("0000f800-0000-1000-8000-00805f9b34fb");
            return this;
        }
        public boolean setCharacteristicNotification(BluetoothGattCharacteristic c,boolean b){return notify=c==keyboard && b;}
        public boolean writeDescriptor(BluetoothGattDescriptor d){return configured=d==keyboard.desc;}
        public int writeDescriptor(BluetoothGattDescriptor d,byte[] b){return d.setValue(b)&&writeDescriptor(d)?0:1;}
        public boolean readCharacteristic(BluetoothGattCharacteristic c){return read=c==keyboard;}
        public boolean writeCharacteristic(BluetoothGattCharacteristic c){return writeCharacteristic(c,c.getValue(),1)==0;}
        public int writeCharacteristic(BluetoothGattCharacteristic c,byte[] b,int mode){
            assert !closed && !pending && mode==1;
            assert c==keyboard && b.length==8 || c==mouse && b.length==6;
            if(refuse)return 1;
            pending=true;sent=c;last=b.clone();writes++;return 0;
        }
        public void ack(int status){assert pending;pending=false;cb.onCharacteristicWrite(this,sent,status);}
        public void disconnect(){}
        public void close(){closed=true;}
    }'''
}
