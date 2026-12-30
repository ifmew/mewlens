package cn.fieldlens.mobile;

import java.util.Arrays;
import java.util.UUID;

/** One browser viewer or MCP conversation. No microphone samples are queued until this specific call is accepted. */
final class VoiceSession {
    static final int RATE=16000, LIMIT=RATE*2/4; // mono PCM16, at most 250 ms
    final String token=UUID.randomUUID().toString(), peer;
    final boolean agent;
    private final byte[] samples=new byte[LIMIT];
    private int count;
    private boolean pending,connected,closed;
    private long started,lastPacket;
    private int epoch;
    static final class Reply {
        final String state;
        final int id;
        final byte[] data;
        Reply(String state,int id,byte[] data){this.state=state;this.id=id;this.data=data;}
    }
    VoiceSession(String peer){this(peer,false);}
    VoiceSession(String peer,boolean agent){this.peer=peer;this.agent=agent;}
    synchronized boolean matches(String ip,String key){return !closed && peer.equals(ip) && token.equals(key);}
    synchronized boolean pending(){return pending;}
    synchronized boolean connected(){return connected;}
    synchronized int epoch(){return epoch;}
    synchronized boolean join(long now){
        if(closed || pending || connected)return false;
        epoch++;pending=true;started=lastPacket=now;return true;
    }
    synchronized boolean accept(int request,long now){
        if(request!=epoch || expire(now) || !pending)return false;
        pending=false;connected=true;lastPacket=now;return true;
    }
    synchronized boolean expire(long now){
        if((pending || connected) && (now-lastPacket>=(agent?90000:5000) || pending && now-started>=30000)){
            end();return true;
        }
        return false;
    }
    synchronized boolean poll(int request,long now){
        if(request!=epoch || expire(now) || !(pending || connected))return false;
        lastPacket=now;return true;
    }
    synchronized void clear(){Arrays.fill(samples,(byte)0);count=0;}
    synchronized void end(){epoch++;pending=connected=false;clear();}
    synchronized void close(){closed=true;end();}
    synchronized void offer(int request,byte[] bytes,int size){
        if(!connected || epoch!=request || size<1 || size>LIMIT)return;
        int drop=Math.max(0,count+size-LIMIT);
        if(drop>0){System.arraycopy(samples,drop,samples,0,count-drop);count-=drop;}
        System.arraycopy(bytes,0,samples,count,size);count+=size;
    }
    synchronized byte[] drain(int request){
        if(!connected || epoch!=request)return new byte[0];
        byte[] result=Arrays.copyOf(samples,count);clear();return result;
    }
}
