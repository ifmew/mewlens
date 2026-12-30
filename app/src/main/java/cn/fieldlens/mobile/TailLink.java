package cn.fieldlens.mobile;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

/** No loopback listener. Only an approved Tailcat TCP stream can become a Peer. */
final class TailLink implements Closeable {
    static final String AUTHORITY="phone.tailcat.invalid:47843";
    private final long handle;
    private TailMemory memory;
    private volatile boolean closed,agent;
    private boolean pinned,started;
    private LanMcp service;
    private Consumer<TailLink> delivered;
    private long noticeClient;
    TailLink(String host,TailMemory memory) throws IOException {
        this.memory=memory;
        handle=load(host,memory.read());
        agent="agent".equals(info(handle,4));
        pinned="pinned".equals(info(handle,5));
    }
    // A stored removal can never be attached to LanMcp.
    private TailLink(byte[] removed) throws IOException {
        if(removed==null)throw new IOException("没有待送达的移除通知");
        handle=load("",removed);
    }
    private static long load(String host,byte[] saved) throws IOException {
        try{
            System.loadLibrary("fieldtail");
            long id=start(host,saved);
            if(id==0)throw new IOException("无法启动 Tailcat");
            return id;
        }catch(LinkageError err){throw new IOException("此系统无法加载 Tailcat");}
        finally{if(saved!=null)java.util.Arrays.fill(saved,(byte)0);}
    }
    synchronized boolean active(){return !closed && service!=null;}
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
        if(!active() || memory==null)throw new EOFException();
        if(pinned)return;
        try{memory.write(snapshot(handle));pinned=true;}
        catch(IOException e){
            // A failed first pin must not reopen the unclaimed invitation.
            memory.remove();
            throw e;
        }
    }
    // Keep the authenticated transport across an explicit pause, but tear
    // down the entire MCP service and every accepted client on each toggle.
    synchronized void attach(LanMcp owner) throws IOException {
        if(closed || memory==null || service!=null)throw new IOException("该连接已结束");
        service=owner;
        listen();
    }
    synchronized boolean pause(){
        if(!active() || !memory.present())return false;
        service=null;
        return true;
    }
    synchronized void detach(LanMcp owner){
        if(service==owner)close();
    }
    static TailLink notifyRemoval(TailMemory memory,TailLink paused,Consumer<TailLink> delivered) throws IOException {
        TailLink link=paused!=null && !paused.closed?paused:new TailLink(memory.removalNotice());
        synchronized(link){
            if(link.service!=null || link.closed)throw new IOException("连接状态已变更");
            link.memory=null;
            link.delivered=delivered;
            link.listen();
        }
        return link;
    }
    private void listen(){
        if(started)return;
        started=true;
        new Thread(this::receive,"FieldLens-Tailcat").start();
    }
    private void receive(){
        try{
            while(!closed){
                long stream=next(handle);
                if(stream==0)return;
                LanMcp owner;
                Consumer<TailLink> ack;
                synchronized(this){
                    if(closed){drop(stream);return;}
                    owner=service;
                    ack=delivered;
                    if(owner!=null){
                        try{persistPeer();}catch(IOException e){drop(stream);return;}
                    }else noticeClient=stream;
                }
                // Never route a request to a new service after a pause.
                // Do not hold the link lock when calling back into LanMcp.
                if(owner!=null){
                    owner.dispatch(new Peer(stream));
                    continue;
                }
                try(Peer socket=new Peer(stream)){
                    if(reply(socket,ack!=null)){
                        ack.accept(this);
                        return;
                    }
                }catch(IOException | NumberFormatException ignored){}
                finally{synchronized(this){noticeClient=0;}}
            }
        }finally{
            LanMcp owner;
            synchronized(this){owner=service;close();}
            if(owner!=null)owner.stop();
        }
    }
    @Override public synchronized void close(){
        if(closed)return;
        closed=true;
        service=null;
        if(noticeClient!=0)drop(noticeClient);
        stop(handle);
    }

    private static native long start(String host,byte[] state);
    private static native byte[] snapshot(long handle);
    private static native long next(long handle);
    private static native void stop(long handle);
    private static native String info(long handle,int what);
    private static native boolean approve(long handle,String code);
    private static native int transfer(long stream,byte[] data,int off,int len,boolean send);
    private static native void drop(long stream);

    // Status replies cannot dispatch tools, access the camera or persist a grant.
    private static boolean reply(Peer socket,boolean removed) throws IOException {
        BufferedInputStream in=new BufferedInputStream(socket.getInputStream());
        String request=LanMcp.line(in);
        boolean ack=removed && "POST /session/removed HTTP/1.1".equals(request);
        if(!ack && !"POST /mcp HTTP/1.1".equals(request))return false;
        java.util.Map<String,String> headers=LanMcp.headers(in);
        if(!AUTHORITY.equals(headers.get("host")) || headers.containsKey("origin") ||
                headers.containsKey("transfer-encoding"))return false;
        int size=Integer.parseInt(headers.getOrDefault("content-length","-1"));
        if(ack){
            if(size!=0 || !"removed".equals(headers.get("x-fieldlens-session")))return false;
        }else{
            if(size<1 || size>512*1024)return false;
            // Drain the bounded request without interpreting or storing it.
            if(new DataInputStream(in).skipBytes(size)!=size)return false;
        }
        String status=ack?"204 No Content":removed?"410 Gone":"503 Service Unavailable";
        String head="HTTP/1.1 "+status+"\r\nConnection: close\r\nCache-Control: no-store\r\nContent-Length: 0\r\n"+
            "X-FieldLens-Session: "+(removed?"removed":"suspended")+"\r\n\r\n";
        socket.getOutputStream().write(head.getBytes(StandardCharsets.US_ASCII));
        return ack;
    }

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
