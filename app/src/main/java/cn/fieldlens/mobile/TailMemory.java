package cn.fieldlens.mobile;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import java.io.*;
import java.security.*;
import java.util.Arrays;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

/** The activity may release the camera and listener without forgetting the
 * one paired connector. No permission, backup or user-authentication prompt. */
final class TailMemory {
    private static final String ALIAS="fieldlens.tailcat.v1";
    private static final int IV=12;
    private final AtomicFile file;
    TailMemory(Context context){
        file=new AtomicFile(new File(context.getNoBackupFilesDir(),"tailcat.v1"));
    }
    private static KeyStore store() throws GeneralSecurityException,IOException {
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        return ks;
    }
    private static SecretKey key(boolean create) throws GeneralSecurityException,IOException {
        SecretKey current=(SecretKey)store().getKey(ALIAS,null);
        if(current!=null)return current;
        if(!create)throw new GeneralSecurityException();
        KeyGenerator generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build());
        return generator.generateKey();
    }
    byte[] read() throws IOException {
        if(!file.getBaseFile().exists())return null;
        try{
            byte[] data=file.readFully();
            if(data.length<=IV+16 || data.length>16384+IV+16)throw new IOException();
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,key(false),new GCMParameterSpec(128,data,0,IV));
            return cipher.doFinal(data,IV,data.length-IV);
        }catch(GeneralSecurityException|RuntimeException e){throw new IOException("无法读取本机配对");}
    }
    void write(byte[] state) throws IOException {
        if(state==null || state.length==0)throw new IOException("未生成配对信息");
        FileOutputStream out=null;
        try{
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE,key(true));
            byte[] encrypted=cipher.doFinal(state);
            byte[] nonce=cipher.getIV();
            if(nonce.length!=IV)throw new IOException();
            out=file.startWrite();
            out.write(nonce);
            out.write(encrypted);
            file.finishWrite(out);
            out=null;
            byte[] check=read();
            try{if(!Arrays.equals(state,check))throw new IOException();}
            finally{if(check!=null)Arrays.fill(check,(byte)0);}
        }catch(GeneralSecurityException|RuntimeException e){throw new IOException("无法安全保存配对");}
        finally{
            Arrays.fill(state,(byte)0);
            if(out!=null)file.failWrite(out);
        }
    }
    void forget(){
        file.delete();
        try{store().deleteEntry(ALIAS);}catch(GeneralSecurityException|IOException|RuntimeException ignored){}
    }
}
