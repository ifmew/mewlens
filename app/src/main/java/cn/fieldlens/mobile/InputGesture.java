package cn.fieldlens.mobile;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** One complete gesture. A held button is always released within the same call. */
final class InputGesture {
    static final int MAX_DISTANCE = 4096;
    static final int NORMAL_MS=52;

    // K40 to Windows: after an idle link, a burst sometimes loses characters
    // around stroke twelve. Pause once after eight strokes, across packets.
    static final class Burst {
        private long last=-1;
        private int count;
        int delay(long now){
            if(last<0 || now-last>=1800)count=0;
            last=now;
            if(count>=8)return 0;
            return ++count==8?700:0;
        }
        void reset(){last=-1;count=0;}
    }

    static final class Step {
        final int buttons, dx, dy, wheel, delayMs;
        final byte[] key;
        final char character;

        Step(int buttons, int dx, int dy, int wheel, int delayMs) {
            this.buttons = buttons;
            this.dx = dx;
            this.dy = dy;
            this.wheel = wheel;
            this.delayMs = delayMs;
            key=null;
            character=0;
        }

        // One complete stroke. The transport sends the matching all-up report.
        Step(byte[] key,char character,int periodMs){
            buttons=dx=dy=wheel=0;
            delayMs=periodMs;
            this.key=key;
            this.character=character;
        }
        byte[] report(boolean caps){
            return character!=0 && caps?InputReports.character(character,true):key;
        }
    }

    final List<Step> steps = new ArrayList<>();

    private InputGesture() {}

    boolean keyboard(){return steps.get(0).key!=null;}

    static InputGesture text(String value){
        return text(value,"normal");
    }

    static InputGesture text(String value,String speed){
        // One period covers both key-down and key-up. Never carry a rate into another action.
        int periodMs;
        if("normal".equals(speed))periodMs=NORMAL_MS;
        else if("fast".equals(speed))periodMs=24;
        else if("turbo".equals(speed))periodMs=16;
        else throw new IllegalArgumentException("speed 应为 normal、fast 或 turbo");
        if(value.isEmpty() || value.length()>InputReports.MAX_TEXT)
            throw new IllegalArgumentException("text 需为 1 至 48 个可打印 ASCII 字符");
        InputGesture gesture=new InputGesture();
        // Validate the whole line before the first key goes on the wire.
        for(int i=0;i<value.length();i++){
            char c=value.charAt(i);
            byte[] report=InputReports.character(c,false);
            if(report==null)throw new IllegalArgumentException("仅支持可打印 ASCII 字符，换行请单独发送 Enter");
            gesture.steps.add(new Step(report,c,periodMs));
        }
        return gesture;
    }

    static int modifier(String value){
        switch(value){
            case "ctrl":return InputReports.CTRL;
            case "shift":return InputReports.SHIFT;
            case "alt":return InputReports.ALT;
            case "meta":return InputReports.META;
            default:throw new IllegalArgumentException("modifiers 支持 ctrl、shift、alt、meta");
        }
    }

    private static int usage(String name){
        if(name.matches("f([1-9]|1[0-2])"))return 57+Integer.parseInt(name.substring(1));
        switch(name){
            case "enter":return 40;
            case "esc":case "escape":return 41;
            case "backspace":return 42;
            case "tab":return 43;
            case "space":return 44;
            case "capslock":return 57;
            case "printscreen":return 70;
            case "scrolllock":return 71;
            case "pause":return 72;
            case "insert":return 73;
            case "home":return 74;
            case "pageup":return 75;
            case "delete":return 76;
            case "end":return 77;
            case "pagedown":return 78;
            case "right":case "arrowright":return 79;
            case "left":case "arrowleft":return 80;
            case "down":case "arrowdown":return 81;
            case "up":case "arrowup":return 82;
            case "numlock":return 83;
            case "menu":return 101;
            default:throw new IllegalArgumentException("不支持该键，请使用单个英文字符或键名");
        }
    }

    static InputGesture key(String name,int modifiers){
        if(name.isEmpty() || name.length()>12 || !name.matches("[ -~]+"))
            throw new IllegalArgumentException("key 应为单个英文字符或键名");
        String lower=name.toLowerCase(Locale.ROOT);
        // Key names identify physical keys. Ctrl+A and Ctrl+a are the same chord.
        byte[] report;
        if(lower.length()==1){
            report=InputReports.character(lower.charAt(0),false);
            report[0]=(byte)(report[0]|modifiers);
        }else if(lower.equals("ctrl") || lower.equals("alt") || lower.equals("shift") || lower.equals("meta")){
            report=InputReports.key(0,modifiers|modifier(lower));
        }else report=InputReports.key(usage(lower),modifiers);
        InputGesture gesture=new InputGesture();
        gesture.steps.add(new Step(report,(char)0,NORMAL_MS));
        return gesture;
    }

    static InputGesture move(int dx, int dy, boolean drag) {
        if (dx < -MAX_DISTANCE || dx > MAX_DISTANCE || dy < -MAX_DISTANCE || dy > MAX_DISTANCE
                || (dx == 0 && dy == 0)) throw new IllegalArgumentException("请指定有效的非零位移");
        InputGesture gesture = new InputGesture();
        if (drag) gesture.steps.add(new Step(1, 0, 0, 0, 38));
        // Native HID uses signed 8-bit axes. Split along the line and preserve both totals.
        int count = (Math.max(Math.abs(dx), Math.abs(dy)) + 126) / 127;
        int x = 0, y = 0;
        for (int i = 1; i <= count; i++) {
            int nextX = dx * i / count;
            int nextY = dy * i / count;
            gesture.steps.add(new Step(drag ? 1 : 0, nextX - x, nextY - y, 0, 18));
            x = nextX;
            y = nextY;
        }
        if (drag) gesture.steps.add(new Step(0, 0, 0, 0, 0));
        return gesture;
    }

    static InputGesture scroll(int ticks) {
        if (ticks == 0 || ticks < -127 || ticks > 127) throw new IllegalArgumentException("请指定有效的非零滚动量");
        InputGesture gesture = new InputGesture();
        gesture.steps.add(new Step(0, 0, 0, ticks, 0));
        return gesture;
    }

    static InputGesture click(String button, int count) {
        int mask;
        switch (button) {
            case "left": mask = 1; break;
            case "right": mask = 2; break;
            case "middle": mask = 4; break;
            default: throw new IllegalArgumentException("button 应为 left、right 或 middle");
        }
        if (count != 1 && count != 2) throw new IllegalArgumentException("count 应为 1 或 2");
        InputGesture gesture = new InputGesture();
        for (int i = 0; i < count; i++) {
            gesture.steps.add(new Step(mask, 0, 0, 0, 32));
            gesture.steps.add(new Step(0, 0, 0, 0, i + 1 < count ? 70 : 0));
        }
        return gesture;
    }

    static InputGesture wiggle() {
        InputGesture gesture = new InputGesture();
        gesture.steps.add(new Step(0, 18, 0, 0, 240));
        gesture.steps.add(new Step(0, -18, 0, 0, 0));
        return gesture;
    }
}
