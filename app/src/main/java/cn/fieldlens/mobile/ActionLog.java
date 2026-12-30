package cn.fieldlens.mobile;

import java.util.ArrayDeque;

/** Main-thread, per LAN session. Only fixed action kinds and pointer data cross this boundary. */
final class ActionLog {
    enum Kind { move, scroll, click, drag, wiggle, key, text }
    static final int KEEP_MS=5000;
    private static final int MAX=24;
    Runnable onRecord;
    private final ArrayDeque<Event> history=new ArrayDeque<>();
    private long serial,sequence,frame,lastVideo;
    private final String sharingId=java.util.UUID.randomUUID().toString();

    // Optimistic concurrency check, not authentication. Unlike history it never expires.
    String guard(int targetEpoch){return sharingId+"/"+targetEpoch+"/"+serial;}

    static final class Event {
        final long seq,id,at;
        final String json;
        Event(long seq,long id,long at,String json){
            this.seq=seq;this.id=id;this.at=at;this.json=json;
        }
    }
    static final class Action {
        final long id;
        final String fields;
        int held;
        Action(long id,long start,boolean phone,Kind kind,int dx,int dy,int button,int count){
            this.id=id;
            String detail="";
            if(kind==Kind.move || kind==Kind.drag)detail=",\"dx\":"+dx+",\"dy\":"+dy;
            if(kind==Kind.scroll)detail=",\"ticks\":"+dy;
            if(kind==Kind.click || kind==Kind.drag)detail+=",\"button\":\""+
                (button==1?"left":button==2?"right":"middle")+"\",\"count\":"+count;
            fields="\"action_id\":"+id+",\"source\":\""+(phone?"phone":"agent")+
                "\",\"type\":\""+kind+"\",\"start_ms\":"+start+detail;
        }
    }
    private void expire(long time){
        while(!history.isEmpty() && time-history.getFirst().at>KEEP_MS)history.removeFirst();
    }
    private Event record(Action action,String state,int held,long at){
        expire(at);
        if(history.size()==MAX)history.removeFirst();
        action.held=held;
        Event event=new Event(++sequence,action.id,at,"{"+action.fields+",\"seq\":"+sequence+
            ",\"state\":\""+state+"\",\"time_ms\":"+at+",\"buttons\":"+held+"}");
        history.addLast(event);
        if(onRecord!=null)onRecord.run();
        return event;
    }
    Action begin(InputGesture gesture,long now){
        int x=0,y=0;
        for(InputGesture.Step step:gesture.steps){x+=step.dx;y+=step.dy;}
        InputGesture.Step first=gesture.steps.get(0);
        Kind kind=gesture.keyboard()?(first.character!=0?Kind.text:Kind.key):
            first.wheel!=0?Kind.scroll:first.buttons!=0?(x!=0 || y!=0?Kind.drag:Kind.click):
            x==0 && y==0?Kind.wiggle:Kind.move;
        Action a=new Action(++serial,now,false,kind,x,first.wheel!=0?first.wheel:y,first.buttons,
            kind==Kind.click?gesture.steps.size()/2:1);
        record(a,"running",0,now);
        return a;
    }
    void buttons(Action action,int held,long now){
        if(held!=action.held)record(action,"running",held,now);
    }
    Event finish(Action action,boolean ok,long now){
        return record(action,ok?"sent":"interrupted",0,now);
    }
    void manual(Kind kind,int x,int y,int button,long now){
        Action a=new Action(++serial,now,true,kind,x,y,button,1);
        record(a,"requested",0,now);
    }
    // Use the exposure timestamp, not the time JPEG encoding or HTTP delivery finishes.
    String frame(long time,boolean sensor,boolean focused,boolean framed,boolean video,String extra){
        expire(time);
        StringBuilder out=new StringBuilder(256).append("{\"frame_id\":").append(++frame)
            .append(",\"time_ms\":").append(time).append(",\"clock\":\"").append(sensor?"sensor":"sample")
            .append("\",\"focused\":").append(focused).append(",\"screen_detected\":").append(framed);
        Event last=null;
        boolean added=false;
        for(Event event:history){
            if(event.at>time)break;
            last=event;
            if(video && event.seq>lastVideo){
                out.append(added?",":",\"events\":[").append(event.json);
                added=true;lastVideo=event.seq;
            }
        }
        if(added)out.append(']');
        if(last!=null){
            out.append(",\"action_id\":").append(last.id).append(",\"seq\":").append(last.seq)
                .append(",\"elapsed_ms\":").append(time-last.at);
            if(!video)out.append(",\"input\":").append(last.json);
        }
        return out.append(extra).append('}').toString();
    }
    Event latest(){return history.peekLast();}
    void newViewer(){lastVideo=history.isEmpty()?sequence:history.getLast().seq-1;}
    void clear(){history.clear();}
}
