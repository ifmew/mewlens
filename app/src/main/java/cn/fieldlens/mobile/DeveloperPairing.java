package cn.fieldlens.mobile;

import android.app.KeyguardManager;
import android.content.*;
import android.os.Build;
import android.os.SystemClock;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.cert.CertificateFactory;

/** One delivery to a developer's local connector. Only the workstation build
 * accepts a signed, one-shot verification on this same outgoing socket. */
final class DeveloperPairing extends BroadcastReceiver {
    static final String ACTION="cn.fieldlens.mobile.PAIR_DEVELOPER";
    private final MainActivity activity;
    private Request request;
    private boolean registered;
    private static final class Request {
        final int port;
        final String challenge;
        final WorkstationProof proof;
        final long deadline=SystemClock.elapsedRealtime()+45000;
        volatile boolean cancelled;
        volatile String verified;
        boolean sent;
        Request(int port,String challenge,WorkstationProof proof){
            this.port=port;this.challenge=challenge;this.proof=proof;
        }
    }
    DeveloperPairing(MainActivity activity){this.activity=activity;}
    void resume(){
        if(registered)return;
        IntentFilter filter=new IntentFilter(ACTION);
        // DUMP is a sender permission held by adb shell, not a permission of our app.
        if(Build.VERSION.SDK_INT>=33)
            activity.registerReceiver(this,filter,android.Manifest.permission.DUMP,null,Context.RECEIVER_EXPORTED);
        else activity.registerReceiver(this,filter,android.Manifest.permission.DUMP,null);
        registered=true;
    }
    void pause(){
        clear();
        if(registered){activity.unregisterReceiver(this);registered=false;}
    }
    void clear(){
        if(request!=null)request.cancelled=true;
        request=null;
    }
    @Override public void onReceive(Context c,Intent i){
        if(!registered || !ACTION.equals(i.getAction()) || !activity.getPackageName().equals(i.getPackage()) ||
            activity.getSystemService(KeyguardManager.class).isKeyguardLocked())return;
        int port=i.getIntExtra("port",0);
        String challenge=i.getStringExtra("challenge");
        if(port<1024 || port>65535 || challenge==null || !challenge.matches("[a-f0-9]{64}"))return;
        if(request!=null && (request.proof!=null || !request.sent && request.deadline>SystemClock.elapsedRealtime()))return;
        WorkstationProof proof=null;
        if(i.getBooleanExtra("workstation",false)){
            // Only build.ps1 -Developer provisions this certificate. An adb
            // request cannot enroll, replace, or choose the workstation key.
            try(InputStream in=activity.getAssets().open("workstation.cer")){
                proof=new WorkstationProof(CertificateFactory.getInstance("X.509").generateCertificate(in).getPublicKey());
            }catch(IOException | GeneralSecurityException e){return;}
        }
        if(!activity.startDeveloperPairing(proof!=null))return;
        clear();
        request=new Request(port,challenge,proof);
        if(isOrderedBroadcast())setResultCode(proof==null?1:2);
    }
    boolean verifying(){return request!=null && request.proof!=null;}
    // Main thread. No fallback to a tappable grant on malformed or stale input.
    int verify(TailLink link,String state){
        Request r=request;
        if(!registered || r==null || r.proof==null || r.cancelled || !activity.hasWindowFocus() ||
            activity.getSystemService(KeyguardManager.class).isKeyguardLocked() ||
            SystemClock.elapsedRealtime()>=r.deadline)return -1;
        if("starting".equals(state) || "waiting".equals(state))return 0;
        if(!state.startsWith("check:"))return -1;
        String code=r.verified;
        if(code==null)return 0;
        if(!state.equals("check:"+code) || !link.confirm(code))return -1;
        clear();
        return 1;
    }
    void waiting(TailLink link){
        Request r=request;
        if(r==null || r.sent || r.deadline<=SystemClock.elapsedRealtime())return;
        r.sent=true;
        new Thread(()->{
            try(Socket s=new Socket()){
                s.connect(new InetSocketAddress("127.0.0.1",r.port),3000);
                s.setSoTimeout(r.proof==null?3000:20000);
                if(r.proof!=null)s.getOutputStream().write((r.challenge+"\n").getBytes(StandardCharsets.US_ASCII));
                byte[] proof=new byte[64];
                new DataInputStream(s.getInputStream()).readFully(proof);
                if(!r.challenge.equals(new String(proof,StandardCharsets.US_ASCII)) || r.cancelled ||
                    SystemClock.elapsedRealtime()>=r.deadline || !"waiting".equals(link.status()))return;
                String invite=link.invite();
                if(!r.cancelled && !invite.isEmpty()){
                    String data=invite+"\n"+(r.proof==null?"":r.proof.nonce()+"\n");
                    s.getOutputStream().write(data.getBytes(StandardCharsets.US_ASCII));
                    if(r.proof!=null){
                        byte[] answer=new byte[15+512];
                        new DataInputStream(s.getInputStream()).readFully(answer);
                        r.verified=r.proof.verify(new String(answer,StandardCharsets.US_ASCII));
                    }
                }
            }catch(IOException | GeneralSecurityException ignored){ /* fail closed below */ }
            finally{if(r.proof!=null && r.verified==null)r.cancelled=true;}
        },"FieldLens-DeveloperPairing").start();
    }
}
