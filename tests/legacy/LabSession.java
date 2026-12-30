package cn.fieldlens.mobile;

import android.graphics.Bitmap;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Handler;
import android.os.Looper;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.concurrent.*;

/** One foreground lab session, either TLS over Wi-Fi or the original local ADB socket. */
final class LabSession implements LabProtocol.Device {
    interface Listener {
        boolean foreground();
        void updateLab(String value);
        void finishLab(String value);
    }
    private final Listener owner;
    private final StillCamera camera;
    private final InputLink hid;
    private final LabLan lan;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Thread thread=new Thread(this::serve,"FieldLens-lab");
    private final String pin;
    private volatile boolean closed;
    private volatile LocalSocket client;
    private CompletableFuture<Bitmap> pending;
    private String boardHint;
    private final Runnable expire=()->finish("实验超时，请重新开启");
    private static final String ENDPOINT="cn.fieldlens.mobile.lab2";

    LabSession(StillCamera camera,InputLink hid,Listener owner,LabLan lan){
        this.camera=camera;this.hid=hid;this.owner=owner;this.lan=lan;
        pin=lan==null?String.format(Locale.ROOT,"%06d",new SecureRandom().nextInt(1000000)):null;
    }
    void start(){
        main.postDelayed(expire,180000);
        thread.start();
    }
    void stop(){
        closed=true;main.removeCallbacks(expire);thread.interrupt();
        if(lan!=null && thread.isAlive())new Thread(lan::close,"FieldLens-close").start();
        if(pending!=null){pending.cancel(false);pending=null;}
        LocalSocket s=client;
        if(s!=null){
            try{s.shutdownInput();}catch(IOException ignored){}
            try{s.shutdownOutput();}catch(IOException ignored){}
        }
    }
    private void finish(String message){
        if(!closed){stop();owner.finishLab(message);}
    }
    @Override public void status(String message){
        main.post(()->{if(!closed)owner.updateLab(message);});
    }
    void receive(Bitmap bitmap){
        if(pending!=null && pending.complete(bitmap)){pending=null;return;}
        bitmap.recycle();
    }
    private static String explain(String code){
        if(code==null)return "连接已结束";
        switch(code){
            case "PASS":return "3 / 3 轮通过，已结束实验";
            case "WRONG":return "选择不符，已结束实验";
            case "STOP":return "台式机已结束实验";
            case "PIN":return "连接码不匹配，请重新开启";
            case "BOARD":return "未认出测试页。请检查四角、对焦和鼠标位置";
            case "RESTART":return "请重新开始笔记本上的第一轮";
            case "STALE":return "题目或照片编号已变化，实验停止";
            case "SELECT":return "没有看见预期选项高亮，未点击";
            case "SUBMIT":return "未看见提交结果，已停止";
            case "SERVICE":return "无法开启实验，请稍后重试";
            case "WIFI":return "请连上家中 Wi-Fi，确认手机有局域网 IPv4 地址";
            case "TLS":return "未能验证台式机，请使用与此安装包配套的客户端和证书";
            case "PEER":return "仅接受同一局域网的台式机";
            default:return "连接中断或超时，实验停止";
        }
    }
    private void serve(){
        String outcome="SERVICE";
        try{
            if(lan==null)outcome=serveUsb();
            else try(java.net.Socket socket=lan.connect(this)){
                if(!closed)outcome=exchange(socket.getInputStream(),socket.getOutputStream());
            }
        }catch(IOException e){
            String why=e.getMessage();
            outcome=why!=null && why.matches("[A-Z]{2,12}")?why:"LINK";
        }catch(android.system.ErrnoException|RuntimeException e){
            outcome="SERVICE";
        }finally{
            if(lan!=null)lan.close();
            client=null;
            String note=boardHint==null?explain(outcome):boardHint;
            main.post(()->finish(note));
        }
    }
    private String serveUsb() throws IOException,android.system.ErrnoException {
        try(LocalServerSocket server=new LocalServerSocket(ENDPOINT)){
            StructPollfd fd=new StructPollfd();
            fd.fd=server.getFileDescriptor();fd.events=(short)OsConstants.POLLIN;
            status("连接码   "+pin+"\n等待台式机接入，3 分钟内有效");
            while(!closed && Os.poll(new StructPollfd[]{fd},250)==0){ /* check cancellation */ }
            if(closed)return "STOP";
            try(LocalSocket peer=server.accept()){
                client=peer;
                if(closed)return "STOP";
                int uid=peer.getPeerCredentials().getUid();
                if(uid!=2000 && uid!=0)throw new IOException("PEER");
                peer.setSoTimeout(120000);
                return exchange(peer.getInputStream(),peer.getOutputStream());
            }
        }
    }
    @Override public void authenticated(){
        main.post(()->{
            if(!closed){
                main.removeCallbacks(expire);main.postDelayed(expire,600000);
            }
        });
    }
    private String exchange(InputStream in,OutputStream out) throws IOException {
        String result;
        try{
            LabProtocol protocol=new LabProtocol(in,out,this);
            result=lan==null?protocol.run(pin):protocol.runVerifiedLan();
        }catch(IOException e){
            String why=e.getMessage();
            String code=why!=null && why.matches("[A-Z]{2,12}")?why:"LINK";
            if(e instanceof LabBoard.Unreadable){
                String check=((LabBoard.Unreadable)e).check;
                boardHint=((LabBoard.Unreadable)e).instructions();
                if(lan!=null)code=check;
            }
            out.write(("ERROR "+code+"\n").getBytes(StandardCharsets.US_ASCII));out.flush();
            return code;
        }
        out.write(("END "+result+"\n").getBytes(StandardCharsets.US_ASCII));out.flush();
        return result;
    }
    private void checkUi() throws IOException {
        if(closed || !owner.foreground() || !camera.ready() || camera.busy() ||
                !hid.connected() || !hid.idle())throw new IOException("LINK");
    }
    private void dispatch(Callable<Void> action) throws IOException {
        if(lan!=null && !lan.online())throw new IOException("WIFI");
        FutureTask<Void> job=new FutureTask<>(()->{checkUi();return action.call();});
        main.post(job);
        try{job.get(600,TimeUnit.MILLISECONDS);}
        catch(ExecutionException|InterruptedException|TimeoutException|CancellationException e){
            job.cancel(false);
            throw new IOException("LINK",e);
        }
    }
    private void settle() throws IOException {
        try{Thread.sleep(480);}catch(InterruptedException e){throw new IOException("LINK",e);}
    }
    @Override public void choose(int position) throws IOException {
        if(position<1 || position>3)throw new IOException("SELECT");
        dispatch(()->{hid.key(position==1?80:position==2?82:79,0);return null;});
        settle();
    }
    @Override public void confirm() throws IOException {
        dispatch(()->{hid.click(1);return null;});
        settle();
    }
    @Override public LabProtocol.Frame capture(String message,boolean transmit) throws IOException {
        CompletableFuture<Bitmap> shot=new CompletableFuture<>();
        dispatch(()->{
            owner.updateLab(message);pending=shot;
            camera.take();
            return null;
        });
        Bitmap bitmap;
        try{bitmap=shot.get(11,TimeUnit.SECONDS);}
        catch(InterruptedException|TimeoutException|ExecutionException|CancellationException e){
            throw new IOException("CAMERA",e);
        }
        int w=LabBoard.W,h=LabBoard.H;
        try{
            if(closed || bitmap.getWidth()!=w || bitmap.getHeight()!=h)throw new IOException("BOARD");
            int[] pixels=new int[w*h];
            bitmap.getPixels(pixels,0,w,0,0,w,h);
            LabBoard board=LabBoard.read(pixels);
            if(closed)throw new IOException("LINK");
            byte[] data=null;
            if(transmit){
                Bitmap result=Bitmap.createBitmap(pixels,w,h,Bitmap.Config.ARGB_8888);
                try{
                    ByteArrayOutputStream out=new ByteArrayOutputStream();
                    if(!result.compress(Bitmap.CompressFormat.JPEG,88,out))throw new IOException("CAMERA");
                    data=out.toByteArray();
                }finally{result.recycle();}
            }
            return new LabProtocol.Frame(board,data);
        }finally{bitmap.recycle();}
    }
}
