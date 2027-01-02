package cn.fieldlens.mobile;

import java.io.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.zip.*;

/** Worker-owned, one growing prefix. PNG rows are streamed, never allocate the long bitmap. */
final class CaptureBook {
    static final int TILE_LINES=240;
    static final class Tile {
        final File file;
        final int first,last;
        final String sha256;
        Tile(File f,int a,int b) throws IOException {
            file=f;first=a;last=b;
            MessageDigest digest=digest();
            try(InputStream in=new BufferedInputStream(new FileInputStream(f))){
                byte[] buf=new byte[32768];
                for(int n;(n=in.read(buf))!=-1;)digest.update(buf,0,n);
            }
            sha256=hex(digest.digest());
        }
    }
    static final class Span {
        final int first,last,sourceTop,quality,frame;
        final long time;
        Span(CodeRows.Page page,int first,int line,int frame){
            this.first=first;last=page.last();quality=page.quality;time=page.stamp;
            this.frame=frame;sourceTop=page.top+(first-page.first)*line;
        }
    }
    final File dir;
    final int width,line;
    final boolean pages;
    final List<Span> spans=new ArrayList<>();
    final List<Tile> tiles=new ArrayList<>();
    private Png png;
    private int start;
    int covered;
    volatile int sealed;
    long bytes;
    CaptureBook(File dir,int width,int line){
        this(dir,width,line,false);
    }
    CaptureBook(File dir,int width,int line,boolean pages){
        this.dir=dir;this.width=width;this.line=line;this.pages=pages;
    }
    void append(CodeRows.Page page,int frame) throws IOException {
        if(page.first>covered+1 || page.last()<=covered)throw new IOException("invalid coverage");
        Span span=new Span(page,covered+1,line,frame);
        // A page can straddle a tile boundary. If the second write fails, the sealed
        // part must already have provenance. Readers always clip spans to sealed.
        spans.add(span);
        while(covered<page.last()){
            if(png==null){
                if(!dir.isDirectory() && !dir.mkdirs())throw new IOException("capture directory");
                if(dir.getUsableSpace()<64L*1024*1024 || bytes>512L*1024*1024)throw new IOException("capture storage limit");
                start=covered+1;
                png=new Png(new File(dir,"lines-"+start+".png"),width);
            }
            int take=Math.min(page.last()-covered,start+TILE_LINES-1-covered);
            int y=page.top+(covered+1-page.first)*line;
            png.write(page.pixels,y,take*line);
            covered+=take;
            if(covered==start+TILE_LINES-1)seal();
        }
    }
    void seal() throws IOException {
        if(png==null)return;
        Png out=png;
        png=null;
        out.finish();
        tiles.add(new Tile(out.file,start,covered));
        bytes+=out.file.length();
        sealed=covered;
    }
    void abort(){
        if(png!=null)png.abort();
        png=null;covered=sealed;
    }
    static MessageDigest digest(){
        try{return MessageDigest.getInstance("SHA-256");}
        catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
    }
    static String hex(byte[] data){
        StringBuilder out=new StringBuilder();
        for(byte b:data)out.append(Integer.toHexString((b&255)+256).substring(1));
        return out.toString();
    }

    static void chunk(DataOutput target,String name,byte[] data,int length) throws IOException {
        target.writeInt(length);
        target.writeBytes(name);target.write(data,0,length);
        CRC32 crc=new CRC32();
        for(int i=0;i<4;i++)crc.update(name.charAt(i));
        crc.update(data,0,length);
        target.writeInt((int)crc.getValue());
    }

    // One zlib stream per tile. Patch only IHDR at seal time (the tail height is unknown).
    // PNG filter 0 preserves all RGB samples including small punctuation and syntax colours.
    private static final class Png {
        final File file;
        final int width;
        final byte[] row, compressed=new byte[32768];
        final DataOutputStream out;
        final Deflater zip=new Deflater(Deflater.BEST_SPEED);
        int height;
        Png(File file,int width) throws IOException {
            this.file=file;this.width=width;
            // Feed zlib in batches to avoid a pair of JNI calls per scanline.
            row=new byte[(width*3+1)*12];
            out=new DataOutputStream(new BufferedOutputStream(new FileOutputStream(file),65536));
            try{
                out.writeLong(0x89504e470d0a1a0aL);
                out.write(new byte[25]);
            }catch(IOException e){abort();throw e;}
        }
        void drain() throws IOException {
            int n=zip.deflate(compressed);
            if(n>0)chunk(out,"IDAT",compressed,n);
        }
        void write(int[] rgb,int y,int n) throws IOException {
            int p=width*y;
            for(int i=0;i<n;i+=12){
                int length=Math.min(n-i,12)*(width*3+1);
                for(int x=0;x<length;){
                    row[x++]=0;
                    for(int end=x+width*3;x<end;){
                        int c=rgb[p++];
                        row[x++]=(byte)(c>>16);row[x++]=(byte)(c>>8);row[x++]=(byte)c;
                    }
                }
                zip.setInput(row,0,length);
                while(!zip.needsInput())drain();
            }
            height+=n;
        }
        void finish() throws IOException {
            try{
                zip.finish();
                while(!zip.finished())drain();
                chunk(out,"IEND",row,0);
            }finally{zip.end();out.close();}
            try(RandomAccessFile header=new RandomAccessFile(file,"rw")){
                header.seek(8);
                ByteArrayOutputStream buffer=new ByteArrayOutputStream(13);
                DataOutputStream fields=new DataOutputStream(buffer);
                fields.writeInt(width);fields.writeInt(height);
                fields.write(new byte[]{8,2,0,0,0});
                chunk(header,"IHDR",buffer.toByteArray(),13);
            }
        }
        void abort(){
            zip.end();
            try{out.close();}catch(IOException ignored){}
        }
    }
}
