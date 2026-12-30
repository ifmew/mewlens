package cn.fieldlens.mobile;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

public final class LogicTest {
    private static int checks;
    private static void check(boolean b){checks++; if(!b) throw new AssertionError("Failed check "+checks);}
    private static void framing(){
        ScreenTracker tracker=new ScreenTracker();
        int[] pixels=new int[ScreenTracker.WIDTH*ScreenTracker.HEIGHT];
        check(tracker.detect(pixels)==null);
        for(int y=30;y<241;y++)Arrays.fill(pixels,480*y+60+y/20,480*y+420-y/40,0xffeeeeee);
        float[] target=tracker.detect(pixels);
        check(target!=null && target[0]<61 && target[1]<30 && target[4]>414 && target[5]>240);
        check(tracker.track(target,0)==null);
        check(tracker.track(target,300)==null);
        check(tracker.track(target,600)==null);
        check(tracker.track(target,900)==target);
        float[] shifted=target.clone();
        shifted[0]+=2;
        check(tracker.track(shifted,1200)==target);
        check(tracker.track(null,1450)==target);
        shifted[0]+=10;
        check(tracker.track(shifted,1700)==null);
        check(tracker.track(null,2600)==null);
        for(int y=240;y<270;y++)Arrays.fill(pixels,480*y+72,480*y+414,0xffeeeeee);
        check(tracker.detect(pixels)==null);
        // A dark maximized window leaves a narrow strip of desktop next to the bezel.
        Arrays.fill(pixels,0xff101010);
        for(int y=19;y<231;y++){
            int start=y*480+51+y/20;
            Arrays.fill(pixels,start,y*480+400-y/50,0xffaaaaaa);
            if(y>=38 && y<221)Arrays.fill(pixels,start+1,y*480+315,0xff12161a);
        }
        float[] narrow=tracker.detect(pixels);
        check(narrow!=null && narrow[0]<52 && narrow[2]>399 && narrow[6]<63);
        check(tracker.track(narrow,2800)==null);
        check(tracker.track(narrow,3400)==null);
        check(tracker.track(narrow,3650)==narrow);
        check(tracker.track(null,4450)==null);
    }
    private static void direct() throws Exception {
        java.net.InetAddress wifi=java.net.InetAddress.getByName("192.168.123.10");
        java.net.InetAddress tail=java.net.InetAddress.getByName("100.64.1.25");
        java.net.InetAddress computer=java.net.InetAddress.getByName("100.64.2.35");
        java.net.InetAddress zero=java.net.InetAddress.getByName("10.33.44.55");
        check(DirectAccess.eligible(false,true,wifi));
        check(!DirectAccess.eligible(false,false,wifi));
        check(!DirectAccess.eligible(true,true,zero));
        check(!DirectAccess.eligible(true,true,tail));
        check(!DirectAccess.eligible(true,false,zero));
        check(!DirectAccess.eligible(false,true,tail));
        check(DirectAccess.allows(wifi,24,java.net.InetAddress.getByName("192.168.123.20")));
        check(!DirectAccess.allows(wifi,24,java.net.InetAddress.getByName("192.168.124.20")));
        check(!DirectAccess.allows(wifi,0,wifi));
        check(!DirectAccess.allows(wifi,24,computer));
        check(!DirectAccess.allows(tail,32,computer));
        for(String bad:new String[]{"localhost","0.0.0.0","224.0.0.1","100.64.1.256","1.2.3","1.02.3.4","127.0.0.1","169.254.1.2"})check(!DirectAccess.validPeer(bad));
        VoiceSession agent=new VoiceSession("pc",true);
        check(agent.join(0) && agent.pending() && !agent.matches("other",agent.token));
        check(!agent.expire(15000) && agent.expire(30000));
        check(agent.join(30001) && agent.accept(agent.epoch(),30002));
        check(!agent.expire(110000) && agent.expire(120002));
        agent.close();
        check(!agent.matches("pc",agent.token) && !agent.join(130000));
    }

    private static String encode(byte[] samples){
        return java.util.Base64.getEncoder().encodeToString(samples);
    }
    private static void invalidClip(Object audio,boolean wave,int max){
        try{AudioClip.decode(audio,wave,max);check(false);}
        catch(IllegalArgumentException expected){check(true);}
    }
    private static void clips(){
        byte[] wav=new byte[44+AudioClip.MAX];
        AudioClip.header(wav,wav.length);
        wav[44]=19;wav[wav.length-1]=-27;
        byte[] pcm=Arrays.copyOfRange(wav,44,wav.length);
        check(Arrays.equals(pcm,AudioClip.decode(encode(wav),true,AudioClip.MAX)));
        check(Arrays.equals(pcm,AudioClip.decode(encode(pcm),false,AudioClip.MAX)));
        check(AudioClip.decode(encode(new byte[8000]),false,VoiceSession.LIMIT).length==8000);
        invalidClip(encode(new byte[8002]),false,VoiceSession.LIMIT);
        invalidClip(encode(new byte[AudioClip.MAX+2]),false,AudioClip.MAX);
        invalidClip("",false,AudioClip.MAX);
        invalidClip(null,false,AudioClip.MAX);
        invalidClip("AA==",false,AudioClip.MAX);
        invalidClip("xx^^",false,AudioClip.MAX);
        invalidClip("AAAA",true,AudioClip.MAX);
        for(int pos:new int[]{0,4,8,12,16,20,22,24,28,32,34,36,40,43}){
            wav[pos]^=1;
            invalidClip(encode(wav),true,AudioClip.MAX);
            wav[pos]^=1;
        }
        // A padded metadata chunk can precede the sample data.
        byte[] padded=new byte[56];
        AudioClip.header(padded,padded.length);
        System.arraycopy(padded,36,padded,46,8);
        padded[36]='J';padded[40]=1;padded[50]=2;padded[54]=3;
        check(Arrays.equals(new byte[]{3,0},AudioClip.decode(encode(padded),true,AudioClip.MAX)));
    }
    private static void voice(){
        VoiceSession v=new VoiceSession("peer");
        check(!v.matches("other",v.token) && !v.matches("peer","x"));
        check(v.join(0) && !v.join(1));
        int id=v.epoch();
        byte[] samples={1,2,3,4};
        v.offer(id,samples,4);
        check(v.drain(id).length==0 && !v.connected());
        check(!v.accept(id+1,5) && v.accept(id,5));
        v.offer(id,samples,4);
        check(Arrays.equals(samples,v.drain(id)) && v.drain(id).length==0);
        v.offer(id,new byte[VoiceSession.LIMIT],VoiceSession.LIMIT);
        v.offer(id,samples,4);
        byte[] data=v.drain(id);
        check(data.length==VoiceSession.LIMIT && data[data.length-1]==4);
        v.offer(id,samples,4);v.clear();
        check(v.drain(id).length==0);
        check(v.poll(id,2000) && v.expire(7001) && !v.connected());
        check(v.join(7002) && !v.accept(id,7003));
        int second=v.epoch();
        check(!v.poll(id,7004) && v.accept(second,7010));
        v.offer(id,samples,4);
        check(v.drain(second).length==0);
        v.close();
        check(!v.matches("peer",v.token) && !v.join(9000) && !v.connected());
        VoiceSession wait=new VoiceSession("two");
        check(wait.join(0));
        for(int i=1000;i<30000;i+=1000)check(wait.poll(wait.epoch(),i));
        check(!wait.accept(wait.epoch(),30000));
    }
    private static void events(){
        ActionLog log=new ActionLog();
        ActionLog.Action drag=log.begin(InputGesture.move(405,-40,true),1000);
        log.buttons(drag,1,1010);
        log.finish(drag,true,1170);
        check(!log.frame(999,true,false,false,false,"").contains("input"));
        String active=log.frame(1050,true,true,true,false,"");
        check(active.contains("\"buttons\":1") && active.contains("\"type\":\"drag\"") &&
            active.contains("\"dx\":405") && !active.contains("sent"));
        String header=log.frame(1180,true,true,true,true,"");
        check(header.contains("running") && header.contains("sent") && header.contains("\"elapsed_ms\":10"));
        check(!log.frame(1190,true,true,true,true,"").contains("events"));
        log.newViewer();
        check(log.frame(1200,true,true,true,true,"").contains("sent"));
        log.manual(ActionLog.Kind.key,66,88,9,1240);
        String key=log.frame(1250,false,false,true,false,"");
        check(key.contains("\"type\":\"key\"") && key.contains("\"source\":\"phone\"") &&
            !key.contains("66") && !key.contains("88") && !key.contains("\"button\":"));
        check(!log.frame(6300,true,false,false,false,"").contains("\"action_id\""));
        for(int i=0;i<150;i++)log.manual(ActionLog.Kind.move,40,15,0,6400+i);
        String limit=log.frame(6700,true,false,false,true,"");
        check(limit.length()<7500 && limit.split("\"type\"").length==25);
        log.clear();
        check(log.latest()==null);
        ActionLog.Action click=log.begin(InputGesture.click("right",2),6800);
        String failed=log.finish(click,false,6810).json;
        check(failed.contains("\"count\":2") && failed.contains("right") && failed.contains("interrupted"));
        InputGesture line=InputGesture.text("Lens42!");
        check(line.keyboard() && line.steps.size()==7);
        check(line.steps.get(0).delayMs==52);
        for(String speed:new String[]{"normal","fast","turbo"}){
            int period=speed.equals("normal")?52:speed.equals("fast")?24:16;
            InputGesture paced=InputGesture.text("Lens42!",speed);
            for(int i=0;i<paced.steps.size();i++){
                InputGesture.Step stroke=paced.steps.get(i);
                check(stroke.delayMs==period);
                check(Arrays.equals(stroke.report(false),line.steps.get(i).report(false)));
                check(Arrays.equals(stroke.report(true),line.steps.get(i).report(true)));
            }
            check(InputGesture.text(new String(new char[48]).replace('\0','a'),speed).steps.size()==48);
            String stopped=log.finish(log.begin(paced,6810),false,6900).json;
            check(stopped.contains("interrupted") && !stopped.contains("Lens") && !stopped.contains("42!"));
        }
        for(String invalid:new String[]{"", "Fast", "turbo ", "26", null}){
            try{InputGesture.text("abc",invalid);throw new AssertionError();}
            catch(IllegalArgumentException expected){check(true);}
        }
        check(Arrays.equals(line.steps.get(0).report(false),InputReports.key(15,2)));
        check(Arrays.equals(line.steps.get(0).report(true),InputReports.key(15,0)));
        check(Arrays.equals(line.steps.get(6).report(true),InputReports.key(30,2)));
        String typed=log.finish(log.begin(line,7000),true,7400).json;
        check(typed.contains("\"type\":\"text\"") && typed.contains("\"source\":\"agent\"") && !typed.contains("Lens"));
        InputGesture chord=InputGesture.key("F",InputReports.CTRL|InputReports.SHIFT);
        check(chord.steps.get(0).delayMs==52);
        check(Arrays.equals(chord.steps.get(0).report(true),InputReports.key(9,3)));
        String pressed=log.finish(log.begin(chord,7600),true,7700).json;
        check(pressed.contains("\"type\":\"key\"") && !pressed.contains("modifiers") && !pressed.contains("usage"));
        check(Arrays.equals(InputGesture.key("A",1).steps.get(0).key,InputReports.key(4,1)));
        check(InputGesture.key("F12",0).steps.get(0).key[2]==69);
        check(InputGesture.key("Enter",0).steps.get(0).key[2]==40);
        check(InputGesture.key("Meta",0).steps.get(0).key[0]==8);
        check(InputGesture.key("ArrowRight",0).steps.get(0).key[2]==79);
        for(String invalid:new String[]{"", "Ctrl+F", "F13", "中文", "\n"}){
            try{InputGesture.key(invalid,0);throw new AssertionError();}
            catch(IllegalArgumentException expected){check(true);}
        }
        for(String invalid:new String[]{"", "abc\n", "a中", new String(new char[49]).replace('\0','a')}){
            for(String speed:new String[]{"normal","fast","turbo"}){
                try{InputGesture.text(invalid,speed);throw new AssertionError();}
                catch(IllegalArgumentException expected){check(true);}
            }
        }
        FrameWatch watch=new FrameWatch();
        check(FrameWatch.tier(InputGesture.move(10,0,false),false)==FrameWatch.Tier.PREVIEW);
        check(FrameWatch.tier(InputGesture.move(10,0,true),true)==FrameWatch.Tier.NORMAL);
        check(FrameWatch.tier(InputGesture.click("left",1),true)==FrameWatch.Tier.NORMAL);
        check(FrameWatch.tier(InputGesture.key("Tab",0),true)==FrameWatch.Tier.NORMAL);
        check(FrameWatch.tier(InputGesture.scroll(-1),false)==FrameWatch.Tier.PREVIEW);
        check(FrameWatch.tier(InputGesture.scroll(-1),true)==FrameWatch.Tier.NORMAL);
        check(FrameWatch.tier(InputGesture.text("a"),false)==FrameWatch.Tier.HD);
        int[] image=new int[FrameWatch.WIDTH*FrameWatch.HEIGHT];
        watch.start(image,0,false,FrameWatch.minimumDelay(InputGesture.text("2031"),true));
        check(!watch.sample(image,145,100));
        check(!watch.sample(image,200,100));
        check(!watch.sample(image,265,100)); // delayed final character used to pass as settled
        check(!watch.sample(image,540,100));
        check(watch.sample(image,640,100));
        watch.start(image,0,true,FrameWatch.minimumDelay(InputGesture.move(20,0,false),true));
        check(!watch.sample(image,180,100));
        check(!watch.fresh(FrameWatch.Tier.PREVIEW,100));
        check(!watch.sample(image,355,100));
        check(!watch.fresh(FrameWatch.Tier.PREVIEW,100));
        check(!watch.sample(image,625,100));
        check(watch.fresh(FrameWatch.Tier.PREVIEW,100));
        Arrays.fill(image,0xffc0c0c0);
        watch.start(image,0,true,520);
        Arrays.fill(image,0,6,0xffa8a8a8);
        check(!watch.sample(image,180,100));
        check(!watch.fresh(FrameWatch.Tier.PREVIEW,100));
        Arrays.fill(image,32,38,0xffd8d8d8);
        check(!watch.sample(image,215,100));
        check(watch.fresh(FrameWatch.Tier.PREVIEW,100));
        check(watch.result(115).contains("\"changed_pixels\":12"));
        Arrays.fill(image,0);
        watch.start(image,0,false,FrameWatch.minimumDelay(InputGesture.key("Esc",0),true));
        check(!watch.sample(image,160,100));
        check(!watch.sample(image,220,100));
        check(!watch.sample(image,380,100));
        check(watch.sample(image,680,100));
        watch.start(image,100,true);
        check(!watch.sample(image,100,120));
        check(!watch.fresh(FrameWatch.Tier.PREVIEW,120));
        Arrays.fill(image,0,4000,-1);
        check(!watch.sample(image,180,120));
        check(watch.fresh(FrameWatch.Tier.PREVIEW,120));
        check(!watch.fresh(FrameWatch.Tier.NORMAL,120));
        check(!watch.sample(image,180,120));
        check(!watch.sample(image,230,120));
        Arrays.fill(image,0,3000,0);
        check(!watch.sample(image,290,120));
        check(!watch.sample(image,350,120));
        check(watch.sample(image,400,120));
        check(watch.fresh(FrameWatch.Tier.NORMAL,120));
        check(!watch.fresh(FrameWatch.Tier.HD,120));
        check(!watch.fresh(null,120));
        check(watch.result(280).contains("\"changed_pixels\":1000"));
        watch.start(image,500,true);
        check(!watch.sample(image,520,550));
        check(watch.result(1200).contains("\"change_detected\":null"));
        check(!watch.sample(image,600,550));
        check(!watch.sample(image,680,550));
        check(!watch.sample(image,850,550)); // No visible response yet.
        Arrays.fill(image,0,6,-1);
        check(!watch.sample(image,910,550));
        Arrays.fill(image,0,5,0);
        check(!watch.sample(image,975,550)); // Ghost disappeared, wait for a quiet interval.
        Arrays.fill(image,6,12,-1);
        check(!watch.sample(image,1025,550));
        check(!watch.sample(image,1090,550));
        check(watch.sample(image,1150,550));
        watch.start(image,1200,false);
        check(!watch.sample(image,1260,1230));
        check(!watch.sample(image,1320,1230));
        check(watch.sample(image,1410,1230)); // A click can leave the screen unchanged.
    }
    public static void main(String[] args) throws Exception{
        float[] bezel={7,17,473,17,473,253,7,253};
        check(Arrays.equals(ScreenTracker.imageCorners(bezel,1920,1080),new int[]{40,80,1880,80,1880,1000,40,1000}));
        check(Arrays.equals(ScreenTracker.imageCorners(bezel,960,540),new int[]{20,40,940,40,940,500,20,500}));
        check(ScreenTracker.imageCorners(null,960,540)==null);
        ActionLog guards=new ActionLog();
        String beforeGuard=guards.guard(3);
        check(!beforeGuard.equals(new ActionLog().guard(3)) && !beforeGuard.equals(guards.guard(4)));
        guards.manual(ActionLog.Kind.key,0,0,0,10);
        String afterGuard=guards.guard(3);
        guards.clear();
        check(!beforeGuard.equals(afterGuard) && afterGuard.equals(guards.guard(3)));
        guards.begin(InputGesture.key("Tab",0),23);
        check(!afterGuard.equals(guards.guard(3)));
        direct();
        events();
        clips();
        voice();
        framing();
        for(int[] vector:new int[][]{{120,0},{-120,8},{0,-90},{4096,-1321},{-514,3200},{128,-127}}){
            int dx=0,dy=0;
            for(InputGesture.Step step:InputGesture.move(vector[0],vector[1],false).steps){
                check(step.buttons==0 && step.wheel==0 && Math.abs(step.dx)<=127 && Math.abs(step.dy)<=127);
                dx+=step.dx;dy+=step.dy;
            }
            check(dx==vector[0] && dy==vector[1]);
        }
        InputGesture drag=InputGesture.move(-258,115,true);
        check(drag.steps.size()==5 && drag.steps.get(0).buttons==1 && drag.steps.get(4).buttons==0);
        for(int i=1;i<=3;i++)check(drag.steps.get(i).buttons==1);
        InputGesture twice=InputGesture.click("right",2);
        check(twice.steps.size()==4 && twice.steps.get(0).buttons==2 && twice.steps.get(1).buttons==0 &&
              twice.steps.get(2).buttons==2 && twice.steps.get(3).buttons==0);
        check(InputGesture.click("middle",1).steps.get(0).buttons==4);
        check(InputGesture.scroll(-3).steps.get(0).wheel==-3);
        try{InputGesture.move(Integer.MIN_VALUE,0,false);throw new AssertionError();}
        catch(IllegalArgumentException expected){check(true);}
        Set<String> encodings=new HashSet<>();
        for(char c=32;c<=126;c++){
            byte[] key=InputReports.character(c,false);
            check(key!=null && key.length==8 && key[2]!=0);
            check(encodings.add(Arrays.toString(key)));
        }
        check(InputReports.character('\n',false)==null);
        check(InputReports.character('中',false)==null);
        check(InputReports.character('a',true)[0]==2);
        check(InputReports.character('A',true)[0]==0);
        check(InputReports.character('@',false)[2]==31);
        check(Arrays.equals(InputReports.key(0,0),new byte[8]));
        check(Arrays.equals(InputReports.pointer(2,500,-300,1),new byte[]{2,127,-127,1}));
        check(Arrays.equals(InputReports.stickPointer(2,500,-300,1),new byte[]{2,-12,1,-44,-2,1}));
        check(Arrays.equals(InputReports.stickPointer(0,-2048,2048,-128),new byte[]{0,1,-8,-1,7,-127}));
        check(Arrays.equals(InputReports.stickPointer(0,0,0,0),new byte[6]));
        check(Arrays.equals(InputReports.stickPointer(1,-1,256,128),new byte[]{1,-1,-1,0,1,127}));
        int bits=0,count=0,id=0,depth=0; int[] inputs=new int[3];
        int outputs=0;
        byte[] bytes=InputReports.descriptor();
        for(int i=0;i<bytes.length;){
            int tag=bytes[i++]&255; int n=tag&3; if(n==3)n=4;
            int val=n>0?bytes[i]&255:0; i+=n;
            if(tag==0xa1) depth++;
            if(tag==0xc0) depth--;
            if(tag==0x85) id=val;
            if(tag==0x95) count=val;
            if(tag==0x75) bits=val;
            if(tag==0x81) inputs[id]+=count*bits;
            if(tag==0x91) outputs+=count*bits;
        }
        check(depth==0 && inputs[1]==64 && inputs[2]==32 && outputs==8);
        check(FrameMath.rotation(90,270)==180);
        InputGesture.Burst burst=new InputGesture.Burst();
        for(int i=1;i<=96;i++)check(burst.delay(i*25L+(i>8?700:0))==(i==8?700:0));
        for(int i=1;i<=10;i++)check(burst.delay(5000L+i*25)==(i==8?700:0));
        burst.reset();
        for(int i=1;i<=8;i++)check(burst.delay(5300L+i*25)==(i==8?700:0));
        check(FrameMath.validFocus(0,0) && FrameMath.validFocus(1919,1079));
        check(FrameMath.validRoi(new int[]{0,0,1920,1080}));
        check(!FrameMath.validRoi(new int[]{0,0,1921,1080}));
        check(!FrameMath.validRoi(new int[]{0,0,0,44}));
        check(!FrameMath.validRoi(new int[]{2,22,88,21}));
        check(!FrameMath.validRoi(new int[]{0,22,33}));
        check(java.util.Arrays.equals(FrameMath.scaleRoi(new int[]{1919,1079,1920,1080},2),
            new int[]{3838,2158,3840,2160}));
        check(!FrameMath.validFocus(-1,0) && !FrameMath.validFocus(0,-1));
        check(!FrameMath.validFocus(1920,5) && !FrameMath.validFocus(5,1080));
        check(FrameMath.photoScale(false,3840,2160,0)==1);
        check(FrameMath.photoScale(true,3840,2160,180)==2);
        check(FrameMath.photoScale(true,2160,3840,90)==2);
        check(FrameMath.photoScale(true,3840,2160,270)==1);
        check(FrameMath.photoScale(true,2560,1920,0)==1);
        int[] k40={188,176,1496,176,1504,983,197,996};
        check(FrameMath.fitZoom(k40,1f,2f)==1.13f);
        check(FrameMath.fitZoom(k40,1f,1f)==1f);
        check(FrameMath.fitZoom(null,1.5f,2f)==1.5f);
        check(FrameMath.zoomedCorners(k40,1920,1080,1.13f)[7]==1055);
        check(FrameMath.zoomedCorners(k40,1920,1080,1.5f)==null);
        check(FrameMath.zoomedCorners(k40,1920,1080,1f)==k40);
        check(FrameMath.zoomedCorners(null,1920,1080,2f)==null);
        check(FrameMath.rotation(90,90)==0);
        check(FrameMath.rotation(270,0)==270);
        check(FrameMath.rotation(270,90,true)==0);
        check(FrameMath.rotation(270,270,true)==180);
        check(FrameMath.rotation(270,180,true)==90);
        check(FrameMath.rotation(90,90,false)==0);
        check(FrameMath.scale(2560,1920,90,1920,1080)==1f);
        check(FrameMath.scale(2560,1920,0,1920,1080)==0.75f);
        check(FrameMath.stillScore(2560,1920) < FrameMath.stillScore(1920,1080));
        check(FrameMath.stillScore(3264,2448) < FrameMath.stillScore(8000,6000));
        check(FrameMath.stillScore(3840,2160) < FrameMath.stillScore(4000,3000));
        check(FrameMath.stillScore(4000,3000) < FrameMath.stillScore(2560,1920));
        check(FrameMath.stillScore(4000,3000) < FrameMath.stillScore(8000,6000));
        check(FrameMath.stillScore(3840,2160) < FrameMath.stillScore(3264,2448));
        check(FrameMath.stillScore(0,2160)==Long.MAX_VALUE);
        check(FrameMath.stillScore(3264,2448)<FrameMath.stillScore(2560,1920));
        check(FrameMath.compatibilityScore(2560,1920)<FrameMath.compatibilityScore(3840,2160));
        check(FrameMath.compatibilityScore(1920,1080)<FrameMath.compatibilityScore(4000,3000));
        check(FrameMath.compatibilityScore(0,1080)==Long.MAX_VALUE);
        check(ScreenDetail.positions(0,10,true).length==0);
        check(ScreenDetail.positions(2,0,false).length==0);
        check(ScreenDetail.positions(2,10,true).length==5);
        check(ScreenDetail.positions(2,2,true).length==3);
        check(ScreenDetail.positions(2,10,false)[4]>ScreenDetail.positions(2,10,true)[4]);
        check(ScreenDetail.positions(Float.NaN,10,false).length==0);
        check(ScreenDetail.positions(2,2,false).length==3);
        float[] focusSteps={2,1,3,0,4};
        check(ScreenDetail.balance(focusSteps,new float[][]{{.1f,.1f,.1f,.1f},{.2f,.2f,.2f,.2f}},2)==-1);
        check(ScreenDetail.balance(focusSteps,new float[][]{{10,10,10,10,1},{8,8,8,8,2}},2)==2);
        float between=ScreenDetail.balance(focusSteps,new float[][]{{8,17,7,16,4},{9,16,3,16,7},{6,11,10,14,2}},3);
        check(between>1 && between<3);
        check(ScreenDetail.balance(focusSteps,new float[][]{{1,1,1,1},{1,1,1,1}},2)==2);
        check(ScreenDetail.balance(focusSteps,new float[][]{{1,1,1,1},{2,2,2,2}},2)==1);
        check(ScreenDetail.balance(focusSteps,new float[][]{{1,0,0,1},{2,0,0,2}},2)==-1);
        check(ScreenDetail.balance(focusSteps,new float[][]{{1,5,1,1},{2,3,2,2}},2)==1);
        check(ScreenDetail.balance(focusSteps,new float[][]{{1,1,1,1}},1)==-1);
        check(ScreenDetail.balance(focusSteps,new float[][]{{5,5,5,5},{5,5,5,5},{1,1,1,1}},3)==1.5f);
        check(ScreenDetail.balance(focusSteps,new float[][]{{1,1,1,1},{6,6,6,6},{6,6,6,6}},3)==1);
        int[] stripes=new int[64*64],soft=new int[stripes.length];
        java.util.Arrays.fill(stripes,0xffc0c0c0);
        check(ScreenDetail.measure(stripes,64,64)==0);
        int[] sums=new int[65*65];
        ScreenDetail.enhance(stripes,sums,64,64,2);
        check(stripes[1360]==0xffc0c0c0);
        for(int i=0;i<stripes.length;i++){
            int x=i%8;
            stripes[i]=x>=3 && x<=4?0xff606060:0xffc0c0c0;
            soft[i]=x>=3 && x<=4?0xff969696:x==2 || x==5?0xffababab:0xffc0c0c0;
        }
        check(ScreenDetail.measure(stripes,64,64)>ScreenDetail.measure(soft,64,64));
        int[] boundary=new int[64*64];
        for(int i=0;i<boundary.length;i++)boundary[i]=i%64<32?0xff202020:0xffeeeeee;
        check(ScreenDetail.measure(boundary,64,64)==0);
        for(int i=0;i<boundary.length;i++)boundary[i]=i/64<32?0xff202020:0xffeeeeee;
        check(ScreenDetail.measure(boundary,64,64)==0);
        for(int i=0;i<boundary.length;i++)boundary[i]=i%64>=30 && i%64<=33?0xff262626:0xffcccccc;
        ScreenDetail.enhance(boundary,sums,64,64,2);
        check((boundary[32*64+29]&255)<=209 && (boundary[32*64+34]&255)<=209);
        for(int i=0;i<boundary.length;i++)boundary[i]=i%64==32?0xffaaaaaa:0xff191919;
        ScreenDetail.enhance(boundary,sums,64,64,2);
        check((boundary[32*64+32]&255)>170);
        check((boundary[32*64+31]&255)<=25);
        check(boundary[32*64+20]==0xff191919);
        ScreenDetail.enhance(soft,sums,64,64,2);
        check((soft[32*64+27]&255)<150 && (soft[32*64+24]&255)>=192);
        check(soft[0]==0xffc0c0c0);
        for(int scale=1;scale<=2;scale++){
            int[] bright=new int[64*64];
            java.util.Arrays.fill(bright,0xffcccccc);
            for(int i=0;i<bright.length;i++)if(i%64==32)bright[i]=0xffb6b6b6;
            ScreenDetail.enhance(bright,sums,64,64,scale);
            check((bright[32*64+32]&255)<0xb6);
            check(bright[32*64+16]==0xffcccccc);
        }
        System.out.println("Logic checks passed: "+checks);
    }
}
