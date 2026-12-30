package cn.fieldlens.mobile;

import java.io.*;
import java.net.*;

/** No loopback listener. Only an approved Tailcat TCP stream can become a Peer. */
final class TailLink implements Closeable {
    static final String AUTHORITY="phone.tailcat.invalid:47843";
    private final long handle;
    private final TailMemory memory;
    private volatile boolean closed,agent;
    private boolean pinned;
    TailLink(String host,TailMemory memory) throws IOException {
        this.memory=memory;
        byte[] saved=memory.read();
        try{
            System.loadLibrary("fieldtail");
            handle=start(host,saved);
        }catch(LinkageError err){throw new IOException("此系统无法加载 Tailcat");}
        finally{if(saved!=null)java.util.Arrays.fill(saved,(byte)0);}
        if(handle==0)throw new IOException("无法启动 Tailcat");
        agent="agent".equals(info(handle,4));
    }
    boolean active(){return !closed;}
    String status(){return active()?info(handle,0):"closed";}
    boolean agent(){return agent;}
    String legacyCode(){return agent?"":info(handle,4);}
    synchronized String agentInvite() throws IOException {
        String code=active()?info(handle,3):"";
        if(!code.isEmpty()){
            agent=true;
            memory.write(snapshot(handle));
        }
        return code;
    }
    String invite(){return active()?info(handle,1):"";}
    String qr(){return active()?info(handle,2):"";}
    synchronized boolean confirm(String code){
        if(!active() || !approve(handle,code))return false;
        try{persistPeer();return true;}catch(IOException e){return false;}
    }
    // Do not expose even the first stream until the exact peer is durable.
    // close() serializes with the write so a late accept cannot undo revocation.
    private synchronized void persistPeer() throws IOException {
        if(closed)throw new EOFException();
        if(pinned)return;
        try{memory.write(snapshot(handle));pinned=true;}
        catch(IOException e){memory.forget();throw e;}
    }
    Socket accept() throws IOException {
        long stream=next(handle);
        if(stream==0)throw new EOFException();
        try{persistPeer();}catch(IOException e){drop(stream);throw e;}
        return new Peer(stream);
    }
    @Override public synchronized void close(){closed=true;stop(handle);}

    private static native long start(String host,byte[] state);
    private static native byte[] snapshot(long handle);
    private static native long next(long handle);
    private static native void stop(long handle);
    private static native String info(long handle,int what);
    private static native boolean approve(long handle,String code);
    private static native int transfer(long stream,byte[] data,int off,int len,boolean send);
    private static native void drop(long stream);

    private static final class Peer extends Socket {
        final long id;
        Peer(long id){this.id=id;}
        // Used solely as the per-session VoiceSession identity. No IP-based auto-answer.
        @Override public InetAddress getInetAddress(){return InetAddress.getLoopbackAddress();}
        @Override public void setTcpNoDelay(boolean on){}
        @Override public void setSendBufferSize(int size){}
        @Override public void setSoTimeout(int ms){} // StreamIO enforces a five second read timeout.
        @Override public void close(){drop(id);}
        @Override public InputStream getInputStream(){
            return new InputStream(){
                @Override public int read(){
                    byte[] b=new byte[1];
                    return read(b,0,1)==1?b[0]&255:-1;
                }
                @Override public int read(byte[] b,int off,int len){
                    return len==0?0:transfer(id,b,off,len,false);
                }
            };
        }
        @Override public OutputStream getOutputStream(){
            return new OutputStream(){
                @Override public void write(int b) throws IOException {write(new byte[]{(byte)b});}
                @Override public void write(byte[] b,int off,int len) throws IOException {
                    while(len>0){
                        int n=transfer(id,b,off,len,true);
                        if(n<=0)throw new EOFException();
                        off+=n;len-=n;
                    }
                }
            };
        }
    }
}
