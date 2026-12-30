package cn.fieldlens.mobile;

/** Layout for a standard six-key USB-style keyboard and a relative three-button mouse. */
final class InputReports {
    static final int KEYBOARD=1, POINTER=2;
    static final int CTRL=1, SHIFT=2, ALT=4, META=8;
    static final int MAX_TEXT=48;
    private static final String PLAIN="1234567890-=[]\\;'`,./";
    private static final String UPPER="!@#$%^&*()_+{}|:\"~<>?";
    private static final int[] USAGES={30,31,32,33,34,35,36,37,38,39,45,46,47,48,49,51,52,53,54,55,56};
    private InputReports() {}

    static byte[] descriptor() {
        // No vendor commands. The keyboard LED report carries the host lock state.
        int[] items={
            0x05,1, 0x09,6, 0xa1,1, 0x85,KEYBOARD,
            0x05,7, 0x19,0xe0, 0x29,0xe7, 0x15,0, 0x25,1,
            0x75,1, 0x95,8, 0x81,2, 0x95,1, 0x75,8, 0x81,1,
            0x95,5, 0x75,1, 0x05,8, 0x19,1, 0x29,5, 0x91,2,
            0x95,1, 0x75,3, 0x91,1,
            0x95,6, 0x75,8, 0x15,0, 0x25,0x65, 0x05,7, 0x19,0, 0x29,0x65, 0x81,0, 0xc0,
            0x05,1, 0x09,2, 0xa1,1, 0x85,POINTER, 0x09,1, 0xa1,0,
            0x05,9, 0x19,1, 0x29,3, 0x15,0, 0x25,1, 0x95,3, 0x75,1, 0x81,2,
            0x95,1, 0x75,5, 0x81,1, 0x05,1, 0x09,0x30, 0x09,0x31, 0x09,0x38,
            0x15,0x81, 0x25,0x7f, 0x75,8, 0x95,3, 0x81,6, 0xc0, 0xc0
        };
        byte[] bytes=new byte[items.length];
        for(int i=0;i<bytes.length;i++) bytes[i]=(byte)items[i];
        return bytes;
    }
    static byte[] key(int usage,int modifiers) {
        if(usage<0 || usage>101 || (modifiers & ~15)!=0) throw new IllegalArgumentException();
        return new byte[]{(byte)modifiers,0,(byte)usage,0,0,0,0,0};
    }
    static byte[] character(char c, boolean caps) {
        if(c==' ') return key(44,0);
        if(c>='a' && c<='z') return key(c-'a'+4,caps?SHIFT:0);
        if(c>='A' && c<='Z') return key(c-'A'+4,caps?0:SHIFT);
        int n=PLAIN.indexOf(c);
        if(n>=0) return key(USAGES[n],0);
        n=UPPER.indexOf(c);
        return n<0?null:key(USAGES[n],SHIFT);
    }
    static byte[] pointer(int button,int dx,int dy,int scroll) {
        if(button<0 || button>7) throw new IllegalArgumentException();
        return new byte[]{(byte)button,delta(dx),delta(dy),delta(scroll)};
    }
    // EmulStick F803 carries two signed little-endian axes, without a report ID.
    static byte[] stickPointer(int buttons,int dx,int dy,int scroll) {
        if(buttons<0 || buttons>7) throw new IllegalArgumentException();
        int x=Math.max(-2047,Math.min(2047,dx)),y=Math.max(-2047,Math.min(2047,dy));
        return new byte[]{(byte)buttons,(byte)x,(byte)(x>>8),(byte)y,(byte)(y>>8),delta(scroll)};
    }
    private static byte delta(int d) {return (byte)Math.max(-127,Math.min(127,d));}
}
