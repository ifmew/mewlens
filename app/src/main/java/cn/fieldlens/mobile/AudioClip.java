package cn.fieldlens.mobile;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Base64;

/** Wire format shared by speak, listen and the short call packets. */
final class AudioClip {
    static final int BYTES_PER_SECOND=VoiceSession.RATE*2, MAX=12*BYTES_PER_SECOND, HEADER=44;

    static byte[] decode(Object value,boolean wave,int limit){
        if(!(value instanceof String) || ((String)value).length()>4*((limit+(wave?4096:0)+2)/3))
            throw new IllegalArgumentException("音频需为规定长度内的 Base64 字符串");
        byte[] bytes;
        try{bytes=Base64.getDecoder().decode((String)value);}
        catch(IllegalArgumentException e){throw new IllegalArgumentException("无效的 Base64 音频");}
        if(wave)bytes=unpack(bytes);
        if(bytes.length==0 || bytes.length>limit || (bytes.length&1)!=0)
            throw new IllegalArgumentException("PCM16 需为非空偶数字节，最长 "+limit/32+" 毫秒");
        return bytes;
    }

    // RIFF chunks are padded to even offsets. Accept ancillary chunks, never guess a sample format.
    private static byte[] unpack(byte[] bytes){
        ByteBuffer in=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        if(bytes.length>=HEADER && in.getInt(0)==0x46464952 && in.getInt(4)==bytes.length-8 &&
                in.getInt(8)==0x45564157){
            boolean fmt=false;
            for(int pos=12;pos<=bytes.length-8;){
                int tag=in.getInt(pos), n=in.getInt(pos+4);
                pos+=8;
                if(n<0 || n>bytes.length-pos)break;
                if(tag==0x20746d66){
                    if(fmt || n<16 || in.getShort(pos)!=1 || in.getShort(pos+2)!=1 ||
                       in.getInt(pos+4)!=VoiceSession.RATE || in.getInt(pos+8)!=BYTES_PER_SECOND ||
                       in.getShort(pos+12)!=2 || in.getShort(pos+14)!=16)break;
                    fmt=true;
                }else if(tag==0x61746164){
                    if(!fmt)break;
                    return Arrays.copyOfRange(bytes,pos,pos+n);
                }
                pos+=n+(n&1);
            }
        }
        throw new IllegalArgumentException("WAV 需为 16 kHz 单声道 PCM16");
    }

    static void header(byte[] bytes,int used){
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0x46464952).putInt(used-8).putInt(0x45564157).putInt(0x20746d66).putInt(16)
            .putShort((short)1).putShort((short)1).putInt(VoiceSession.RATE).putInt(BYTES_PER_SECOND)
            .putShort((short)2).putShort((short)16).putInt(0x61746164).putInt(used-HEADER);
    }
}
