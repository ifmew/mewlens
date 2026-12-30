package cn.fieldlens.mobile;

import android.media.*;
import android.os.*;
import java.util.Arrays;
import static cn.fieldlens.mobile.VoiceSession.*;

/** Foreground microphone and speaker. Only the audio thread touches Android audio devices. */
final class Intercom {
    private final HandlerThread thread=new HandlerThread("FieldLens-voice",android.os.Process.THREAD_PRIORITY_AUDIO);
    private final Handler audio,main=new Handler(Looper.getMainLooper());
    private final Runnable changed;
    private volatile VoiceSession viewer;
    private volatile boolean enabled,ready;
    private volatile int generation;
    private AudioRecord mic;
    private AudioTrack speaker;
    private volatile boolean quiet;
    void quiet(boolean value){
        quiet=value;
        if(value)audio.post(this::stopSpeaker);
    }
    private final byte[] buffer=new byte[4096];
    private VoiceSession capturing;
    private int captureEpoch;
    private boolean failed;

    Intercom(Runnable changed){
        this.changed=changed;thread.start();audio=new Handler(thread.getLooper());
    }
    boolean ready(){return enabled && ready;}
    boolean failed(){return failed;}
    void configure(VoiceSession next,boolean record){
        if(viewer!=next){
            // A browser can keep watching while an MCP call owns the microphone.
            // The video owner revokes its token when the actual stream closes.
            if(viewer!=null)viewer.end();
            viewer=next;audio.post(this::stopSpeaker);
        }
        if(enabled==record)return;
        enabled=record;ready=failed=false;
        int ticket=++generation;
        if(viewer!=null)viewer.clear();
        audio.post(()->{
            releaseMic();
            if(enabled && ticket==generation)startMic(ticket);
        });
    }
    void hangUp(){
        if(viewer!=null)viewer.end();
        audio.post(this::stopSpeaker);
    }
    void destroy(){
        configure(null,false);
        audio.post(()->{releaseMic();stopSpeaker();thread.quitSafely();});
    }
    @android.annotation.SuppressLint("MissingPermission")
    private void startMic(int ticket){
        try{
            int min=AudioRecord.getMinBufferSize(RATE,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT);
            if(min<=0)throw new IllegalStateException();
            mic=new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION,RATE,
                AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,Math.max(min,LIMIT));
            mic.startRecording();
            if(mic.getRecordingState()!=AudioRecord.RECORDSTATE_RECORDING)throw new IllegalStateException();
            if(ticket==generation){ready=true;main.post(changed);pump.run();}
        }catch(RuntimeException e){unavailable(ticket);}
    }
    private void unavailable(int ticket){
        releaseMic();
        main.post(()->{if(ticket==generation){failed=true;ready=false;changed.run();}});
    }
    private void releaseMic(){
        audio.removeCallbacks(pump);
        if(mic!=null){mic.release();mic=null;}
        Arrays.fill(buffer,(byte)0);capturing=null;
    }
    private final Runnable pump=new Runnable(){
        @Override public void run(){
            int ticket=generation;
            if(!enabled || mic==null)return;
            VoiceSession s=viewer;
            int epoch=s==null?0:s.epoch();
            boolean send=s!=null && s.connected() && s==capturing && epoch==captureEpoch;
            try{
                int n=mic.read(buffer,0,buffer.length,AudioRecord.READ_NON_BLOCKING);
                if(n<0)throw new IllegalStateException();
                if(send && enabled && ticket==generation)s.offer(epoch,buffer,n);
                Arrays.fill(buffer,(byte)0);
                // Discard the backlog spanning the moment of consent.
                if(n<buffer.length){capturing=s!=null && s.connected()?s:null;captureEpoch=epoch;}
                audio.postDelayed(this,20);
            }catch(RuntimeException e){unavailable(ticket);}
        }
    };
    private static AudioTrack newTrack(int size,int mode){
        return new AudioTrack.Builder().setAudioAttributes(new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(mode).setBufferSizeInBytes(size).build();
    }
    // One bounded clip. Keep the audio thread free for mic capture, mute and hangup.
    void playClip(VoiceSession s,byte[] pcm,java.util.function.Consumer<Boolean> done){
        int epoch=s.epoch(), frames=pcm.length/2;
        audio.post(new Runnable(){
            AudioTrack track;
            @Override public void run(){
                boolean success=false;
                try{
                    if(!quiet && viewer==s && s.connected() && s.epoch()==epoch){
                        if(track==null){
                            stopSpeaker();
                            speaker=track=newTrack(pcm.length,AudioTrack.MODE_STATIC);
                            if(track.write(pcm,0,pcm.length)!=pcm.length)throw new IllegalStateException();
                            Arrays.fill(pcm,(byte)0);
                            track.play();
                        }
                        if(speaker==track){
                            if(track.getPlaybackHeadPosition()<frames){
                                audio.postDelayed(this,25);
                                return;
                            }
                            success=true;
                        }
                    }
                }catch(RuntimeException ignored){}
                if(track==null)Arrays.fill(pcm,(byte)0);
                else if(speaker==track)stopSpeaker();
                boolean played=success;
                main.post(()->done.accept(played));
            }
        });
    }
    void cancelPlayback(){audio.post(this::stopSpeaker);}
    void play(VoiceSession s,int epoch,byte[] pcm){
        if(quiet || pcm.length==0)return;
        long sent=SystemClock.elapsedRealtime();
        audio.post(()->{
            if(quiet || viewer!=s || !s.connected() || s.epoch()!=epoch || SystemClock.elapsedRealtime()-sent>250)return;
            try{
                if(speaker==null){
                    int min=AudioTrack.getMinBufferSize(RATE,AudioFormat.CHANNEL_OUT_MONO,AudioFormat.ENCODING_PCM_16BIT);
                    speaker=newTrack(Math.max(min,LIMIT),AudioTrack.MODE_STREAM);
                    speaker.play();
                }
                if(speaker.write(pcm,0,pcm.length,AudioTrack.WRITE_NON_BLOCKING)<0)throw new IllegalStateException();
            }catch(RuntimeException e){
                stopSpeaker();
                main.post(()->{if(viewer==s && epoch==s.epoch()){hangUp();changed.run();}});
            }finally{Arrays.fill(pcm,(byte)0);}
        });
    }
    private void stopSpeaker(){
        if(speaker!=null){speaker.release();speaker=null;}
    }
}
