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
    private final AtomicFile file,removed;
    TailMemory(Context context){
        file=new AtomicFile(new File(context.getNoBackupFilesDir(),"tailcat.v1"));
        removed=new AtomicFile(new File(context.getNoBackupFilesDir(),"tailcat.removed.v1"));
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
    boolean present(){return file.getBaseFile().exists();}
    boolean pendingRemoval(){return removed.getBaseFile().exists();}
    byte[] read() throws IOException {return read(file);}
    byte[] removalNotice() throws IOException {return read(removed);}
    private byte[] read(AtomicFile file) throws IOException {
        if(!file.getBaseFile().exists())return null;
        try{
            byte[] data=file.readFully();
            if(data.length<=IV+16 || data.length>16384+IV+16)throw new IOException();
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,key(false),new GCMParameterSpec(128,data,0,IV));
            return cipher.doFinal(data,IV,data.length-IV);
        }catch(GeneralSecurityException|RuntimeException e){throw new IOException("无法读取本机配对");}
    }
    synchronized void write(byte[] state) throws IOException {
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
    // Stop the old listener and serialize with its final pin write first.
    // Rename on the same filesystem so even a process kill cannot leave an
    // active grant and a removal notice for it. The one pending notice can
    // only be opened by the status responder, never by the MCP listener.
    synchronized void remove() throws IOException {
        if(present() && !file.getBaseFile().renameTo(removed.getBaseFile())){
            throw new IOException("无法移除连接，请检查手机存储后重试");
        }
        file.delete();
    }
    synchronized void acknowledged(){
        removed.delete();
        if(present())return;
        try{store().deleteEntry(ALIAS);}catch(GeneralSecurityException|IOException|RuntimeException ignored){}
    }
}
