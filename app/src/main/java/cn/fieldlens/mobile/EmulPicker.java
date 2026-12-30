package cn.fieldlens.mobile;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.le.*;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.widget.ArrayAdapter;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Locale;
import java.util.function.BiConsumer;

/** One explicit, time-limited search. No background scans, bonding, or address history. */
@SuppressLint("MissingPermission")
final class EmulPicker extends ScanCallback {
    private final BluetoothLeScanner scanner;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ArrayList<BluetoothDevice> found=new ArrayList<>();
    private final ArrayAdapter<String> rows;
    private final AlertDialog dialog;
    private final TextView status;
    private boolean scanning;

    EmulPicker(Activity activity,BluetoothLeScanner scanner,BiConsumer<BluetoothDevice,String> select){
        this.scanner=scanner;
        rows=new ArrayAdapter<>(activity,android.R.layout.simple_list_item_1);
        status=new TextView(activity);
        int pad=(int)(20*activity.getResources().getDisplayMetrics().density);
        status.setPadding(pad,pad,pad,pad/2);status.setTextSize(16);
        status.setText("正在查找 EmulStick…\n请插入接收器，暂时关闭其他连接它的应用。");
        dialog=new AlertDialog.Builder(activity).setCustomTitle(status)
            .setAdapter(rows,(d,i)->{
                stop();
                if(i>=0 && i<found.size()){
                    BluetoothDevice device=found.get(i);
                    select.accept(device,suffix(device));
                }
            }).setNegativeButton("取消",null).create();
        dialog.setOnDismissListener(d->stop());
    }
    AlertDialog show(){
        dialog.show();
        scanning=true;
        main.postDelayed(()->{
            stop();
            status.setText(found.isEmpty()?"没有找到 EmulStick\n请检查 USB 供电和蓝牙，关闭其他连接后重试。":"请选择自己的 EmulStick，核对地址末尾四位");
        },10000);
        try{scanner.startScan(this);}catch(RuntimeException e){onScanFailed(-1);}
        return dialog;
    }
    private void stop(){
        if(!scanning)return;
        scanning=false;main.removeCallbacksAndMessages(null);
        try{scanner.stopScan(this);}catch(RuntimeException ignored){}
    }
    private static String suffix(BluetoothDevice device){
        String address=device.getAddress();
        return address.substring(Math.max(0,address.length()-5));
    }
    @Override public void onScanFailed(int code){
        if(!scanning)return;
        stop();
        status.setText("搜索失败（"+code+"）\n请检查蓝牙和扫描权限，稍后再试。");
    }
    @Override public void onScanResult(int type,ScanResult result){
        if(!scanning || !dialog.isShowing() || result==null || !result.isConnectable())return;
        BluetoothDevice device=result.getDevice();
        ScanRecord record=result.getScanRecord();
        if(record==null || device==null || found.contains(device))return;
        try{
            String name=record.getDeviceName();
            if(name==null)name=device.getName();
            boolean branded=name!=null && name.toLowerCase(Locale.ROOT).contains("emulstick");
            boolean service=record.getServiceUuids()!=null &&
                record.getServiceUuids().contains(new ParcelUuid(EmulStick.SERVICE));
            if(!branded && !service)return;
            found.add(device);
            rows.add("EmulStick   ·   "+suffix(device));
            status.setText("请选择自己的 EmulStick\n核对地址末尾四位，连接后不会自动发键。");
        }catch(SecurityException e){onScanFailed(-1);}
    }
}
