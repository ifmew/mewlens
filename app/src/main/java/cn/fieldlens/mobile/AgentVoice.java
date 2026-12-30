package cn.fieldlens.mobile;

import android.content.Context;
import android.content.Intent;
import android.os.*;
import android.speech.*;
import android.speech.tts.*;
import android.util.Base64;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import org.json.*;

/** Main-thread MCP conversation. No browser, file system, or network recognition service. */
final class AgentVoice {
    private final Context context;
    private final Intercom intercom;
    private final Runnable changed;
    private final Handler main=new Handler(Looper.getMainLooper());
    private TextToSpeech tts;
    private String engine="idle";
    private boolean quiet;
    private SpeechRecognizer recognizer;
    private VoiceSession session;
    private CompletableFuture<JSONObject> task;
    private String phase="",utterance;
    private int seconds;
    private String format;
    private byte[] pcm;
    private int used;
    private final boolean offline;
    private final Runnable timeout=()->fail("语音操作超时，已停止");
    AgentVoice(Context context,Intercom intercom,Runnable changed){
        this.context=context;this.intercom=intercom;this.changed=changed;
        boolean local=false;
        try{local=Build.VERSION.SDK_INT>=31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context);}
        catch(RuntimeException ignored){}
        offline=local;
    }
    static boolean isTool(String name){
        return name.equals("call") || name.equals("hangup") || name.equals("speak") || name.equals("listen");
    }
    static JSONObject result(Object... pairs){
        JSONObject out=new JSONObject();
        try{for(int i=0;i<pairs.length;i+=2)out.put((String)pairs[i],pairs[i+1]);}
        catch(JSONException e){throw new IllegalArgumentException(e);}
        return out;
    }
    static void require(boolean ok,String message){if(!ok)throw new IllegalArgumentException(message);}
    VoiceSession session(){return session;}
    boolean recognizing(){return recognizer!=null;}
    String phase(){return phase;}
    String capabilities(){
        return (offline?"1":"0")+" "+engine+" "+(session==null?"idle":session.pending()?"pending":"connected");
    }
    void setQuiet(boolean value){
        quiet=value;
        intercom.quiet(value);
        if(value && task!=null && !phase.equals("正在收听"))fail("手机扬声器已静音");
    }
    void prepare(){
        if(engine.equals("idle"))initSpeech();
    }
    void sync(boolean muted){
        if(session==null)return;
        if(!session.pending() && !session.connected()){end();return;}
        if(session.connected() && engine.equals("idle"))initSpeech();
        if(task!=null && (muted || !intercom.ready() && !recognizing()) && phase.equals("正在收听"))fail("手机已静音或麦克风不可用");
    }
    void end(){
        if(session==null)return;
        session.close();session=null;
        intercom.hangUp();
        fail("通话已结束");
    }
    void destroy(){
        end();
        main.removeCallbacksAndMessages(null);
        if(tts!=null){tts.shutdown();tts=null;}
    }
    private void initSpeech(){
        engine="starting";
        try{
            tts=new TextToSpeech(context,status->main.post(()->{
                if(tts==null)return;
                engine="unavailable";
                if(status!=TextToSpeech.SUCCESS)return;
                try{
                    if(tts.setLanguage(Locale.CHINA)<0)return;
                    Voice voice=tts.getVoice();
                    if(voice==null || voice.isNetworkConnectionRequired()){
                        Set<Voice> voices=tts.getVoices();
                        if(voices==null)return;
                        voice=null;
                        for(Voice v:voices)if(v.getLocale().getLanguage().equals("zh") && !v.isNetworkConnectionRequired()){
                            voice=v;break;
                        }
                        if(voice==null || tts.setVoice(voice)!=TextToSpeech.SUCCESS)return;
                    }
                    tts.setOnUtteranceProgressListener(new UtteranceProgressListener(){
                        public void onStart(String id){}
                        public void onDone(String id){main.post(()->spoken(id,true));}
                        @SuppressWarnings("deprecation") public void onError(String id){main.post(()->spoken(id,false));}
                    });
                    engine="ready";
                }catch(RuntimeException ignored){}
            }));
        }catch(RuntimeException e){engine="unavailable";}
    }
    void run(String peer,String tool,JSONObject args,byte[] clip,CompletableFuture<JSONObject> op,boolean webBusy,boolean muted,boolean automatic){
        // A trusted client can do a single turn without maintaining a call handle.
        if(automatic && !tool.equals("call") && !tool.equals("hangup") && !args.has("call_id")){
            require(!webBusy && session==null,"已有通话，请使用本次通话的 call_id");
            begin(peer,true);
            VoiceSession once=session;
            try{
                args.put("call_id",once.token);
                execute(peer,tool,args,clip,op,false,muted,true);
            }catch(JSONException e){throw new IllegalArgumentException(e);}
            finally{
                if(task!=op){if(session==once){end();changed.run();}}
                else op.whenComplete((value,error)->main.post(()->{
                    if(session==once){end();changed.run();}
                }));
            }
            return;
        }
        execute(peer,tool,args,clip,op,webBusy,muted,automatic);
    }
    private void begin(String peer,boolean automatic){
        session=new VoiceSession(peer,true);
        long now=SystemClock.elapsedRealtime();
        session.join(now);
        if(automatic)session.accept(session.epoch(),now);
        changed.run();
    }
    private void execute(String peer,String tool,JSONObject args,byte[] clip,CompletableFuture<JSONObject> op,
                         boolean webBusy,boolean muted,boolean automatic){
        boolean call=tool.equals("call");
        if(call && !args.has("call_id")){
            require(args.length()==1,"新通话只需 device_id");
            require(!webBusy && session==null,"已有通话或待接听请求");
            begin(peer,automatic);
            op.complete(result("state",automatic?"connected":"pending","call_id",session.token,"code",session.token.substring(0,4)));
            return;
        }
        require(session!=null && session.matches(peer,args.optString("call_id")),"请从同一设备先调用 call 并等待手机接听");
        Set<String> keys=new HashSet<>(Arrays.asList("device_id","call_id"));
        if(call){keys.add("pcm16");keys.add("receive");}
        if(tool.equals("listen")){keys.add("format");keys.add("seconds");}
        if(tool.equals("speak") && clip==null)keys.add("text");
        for(Iterator<String> i=args.keys();i.hasNext();)require(keys.contains(i.next()),"存在不支持的参数");
        if(!session.poll(session.epoch(),SystemClock.elapsedRealtime())){
            end();changed.run();throw new IllegalArgumentException("通话超时");
        }
        if(tool.equals("hangup")){
            end();changed.run();op.complete(result("state","ended"));return;
        }
        if(call){
            require(!args.has("receive") || args.opt("receive") instanceof Boolean,"receive 必须为布尔值");
            boolean receive=args.optBoolean("receive");
            require(!receive && !args.has("pcm16") || session.connected() && task==null,"手机尚未接听或正在处理其他语音请求");
            if(args.has("pcm16")){
                require(!quiet,"手机扬声器已静音");
                byte[] data=AudioClip.decode(args.opt("pcm16"),false,VoiceSession.LIMIT);
                intercom.play(session,session.epoch(),data);
            }
            boolean live=intercom.ready() && !muted;
            JSONObject answer=result("state",session.pending()?"pending":"connected","microphone",live?"on":"muted",
                "tts",engine,"speaker",quiet?"muted":"on","on_device_asr",offline,"busy",task!=null);
            if(receive)try{answer.put("pcm16",live?Base64.encodeToString(session.drain(session.epoch()),Base64.NO_WRAP):"");}
            catch(JSONException e){throw new IllegalArgumentException(e);}
            op.complete(answer);return;
        }
        require(session.connected(),"请等待手机接听");
        require(task==null,"正在处理另一条语音请求");
        require(!args.has("seconds") || args.opt("seconds") instanceof Integer,"seconds 必须为整数");
        seconds=args.optInt("seconds",5);
        require(seconds>=1 && seconds<=12,"收听时长为 1 至 12 秒");
        format=args.optString("format","auto");
        require(Arrays.asList("auto","audio","text").contains(format),"无效的 format");
        if(tool.equals("listen")){
            require(!muted && intercom.ready(),"手机麦克风未就绪或已静音");
            require(offline || !format.equals("text"),"本机没有离线识别服务，请使用 audio 由调用端识别");
            task=op;listen();return;
        }
        require(!quiet,"手机扬声器已静音");
        String text=args.optString("text","").trim();
        require(clip!=null || args.opt("text") instanceof String && !text.isEmpty() && text.length()<=160,
            "请提供一段音频或 1 至 160 个字符");
        task=op;phase="正在播报";changed.run();
        if(task!=op)return;
        main.postDelayed(timeout,24000);
        if(clip==null)speak(op,text);
        else intercom.playClip(session,clip,ok->{
            if(task!=op)return;
            if(ok)finish(result("state","spoken","duration_ms",clip.length/32));
            else fail("音频未播放完成");
        });
    }
    private void speak(CompletableFuture<JSONObject> op,String text){
        if(task!=op)return;
        if(engine.equals("starting")){main.postDelayed(()->speak(op,text),100);return;}
        if(engine.equals("ready")){
            utterance=UUID.randomUUID().toString();
            try{if(tts.speak(text,TextToSpeech.QUEUE_FLUSH,null,utterance)==TextToSpeech.SUCCESS)return;}
            catch(RuntimeException ignored){}
        }
        fail("本机没有离线中文语音，请通过 speak 传入 wav 或 pcm16");
    }
    private void spoken(String id,boolean ok){
        if(!id.equals(utterance) || task==null)return;
        utterance=null;
        if(!ok){fail("手机语音播放失败，请传入 wav 或 pcm16");return;}
        finish(result("state","spoken"));
    }
    private void listen(){
        if(!intercom.ready()){fail("麦克风未就绪或已静音");return;}
        main.removeCallbacks(timeout);
        phase="正在收听";
        session.clear();
        if(offline && !format.equals("audio")){
            try{
                recognizer=SpeechRecognizer.createOnDeviceSpeechRecognizer(context);
                recognizer.setRecognitionListener(new LocalListener(task));
                changed.run();
                SpeechRecognizer current=recognizer;
                main.postDelayed(()->{
                    if(current!=recognizer)return;
                    try{
                        current.startListening(new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                            .putExtra(RecognizerIntent.EXTRA_LANGUAGE,"zh-CN")
                            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE,true));
                    }catch(RuntimeException e){fail("离线识别启动失败，可用 audio 由调用端识别");}
                },180);
                main.postDelayed(()->{if(current==recognizer)current.stopListening();},seconds*1000L+180);
                main.postDelayed(timeout,seconds*1000L+2400);
                return;
            }catch(RuntimeException ignored){
                releaseRecognizer();
                if(format.equals("text")){fail("设备离线识别不可用");return;}
            }
        }
        changed.run();
        if(task==null)return;
        pcm=new byte[AudioClip.HEADER+AudioClip.BYTES_PER_SECOND*seconds];
        used=AudioClip.HEADER;main.postDelayed(collect,40);main.postDelayed(finishAudio,seconds*1000L);
    }
    private final Runnable collect=new Runnable(){
        public void run(){
            if(pcm==null)return;
            if(!intercom.ready() || !session.connected()){fail("收听已停止");return;}
            byte[] part=session.drain(session.epoch());
            int n=Math.min(part.length,pcm.length-used);
            System.arraycopy(part,0,pcm,used,n);used+=n;Arrays.fill(part,(byte)0);
            if(used<pcm.length)main.postDelayed(this,40);
        }
    };
    private final Runnable finishAudio=()->{
        collect.run();
        if(pcm==null)return;
        if(used<=AudioClip.HEADER){fail("没有收到声音数据");return;}
        AudioClip.header(pcm,used);
        finish(result("state","audio","duration_ms",(used-AudioClip.HEADER)/32,"wav",Base64.encodeToString(pcm,0,used,Base64.NO_WRAP)));
    };
    private final class LocalListener implements RecognitionListener {
        final CompletableFuture<JSONObject> op;
        LocalListener(CompletableFuture<JSONObject> op){this.op=op;}
        public void onResults(Bundle b){
            if(task!=op)return;
            List<String> words=b==null?null:b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            if(words==null || words.isEmpty())fail("没有听清");
            else finish(result("state","text","text",words.get(0)));
        }
        public void onError(int code){if(task==op)fail("离线识别未完成 ("+code+")，可重试或改用 audio");}
        public void onReadyForSpeech(Bundle b){}
        public void onBeginningOfSpeech(){}
        public void onRmsChanged(float f){}
        public void onBufferReceived(byte[] b){}
        public void onEndOfSpeech(){}
        public void onPartialResults(Bundle b){}
        public void onEvent(int e,Bundle b){}
    }
    private void releaseRecognizer(){
        if(recognizer!=null){recognizer.destroy();recognizer=null;}
    }
    private void fail(String reason){
        if(task==null)return;
        if(phase.equals("正在播报"))intercom.cancelPlayback();
        finish(result("error",reason));
    }
    private void finish(JSONObject response){
        CompletableFuture<JSONObject> done=task;
        task=null;phase="";
        main.removeCallbacks(timeout);main.removeCallbacks(collect);main.removeCallbacks(finishAudio);
        if(utterance!=null && tts!=null){utterance=null;tts.stop();}
        releaseRecognizer();
        if(pcm!=null){Arrays.fill(pcm,(byte)0);pcm=null;}
        if(session!=null)session.clear();
        changed.run();done.complete(response);
    }
}
