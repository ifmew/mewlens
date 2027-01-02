package cn.fieldlens.mobile;

import android.graphics.*;
import android.util.Base64;
import java.io.*;
import org.json.*;
import static cn.fieldlens.mobile.AgentVoice.result;

/** All bitmap transforms, checksums, decoding and encoding run off the UI thread. */
final class CaptureImages {
    private final Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Matrix upright=new Matrix(),warp=new Matrix();
    private final Rect tab;
    private final Bitmap editor,label;
    private final int[] labelPixels;
    private Rect track;
    private Bitmap strip;
    private int[] stripPixels;
    CaptureImages(CaptureTools.Spec spec){
        int[] a=spec.tab;
        tab=new Rect(a[0],a[1],a[2],a[3]);
        int w=spec.width,h=spec.height;
        float[] points=new float[8];
        for(int i=0;i<8;i++)points[i]=spec.quad[i];
        if(!warp.setPolyToPoly(points,0,new float[]{0,0,w,0,w,h,0,h},0,4))
            throw new IllegalArgumentException("无效编辑区");
        editor=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        label=Bitmap.createBitmap(tab.width(),tab.height(),Bitmap.Config.ARGB_8888);
        labelPixels=new int[tab.width()*tab.height()];
        if(spec.scrollbar!=null){
            int[] box=spec.scrollbar;
            track=new Rect(box[0],box[1],box[2],box[3]);
            strip=Bitmap.createBitmap(track.width(),track.height(),Bitmap.Config.ARGB_8888);
            stripPixels=new int[track.width()*track.height()];
        }
    }
    boolean confirm(CaptureRun run,byte[] jpeg,long evidence){
        Bitmap photo=BitmapFactory.decodeByteArray(jpeg,0,jpeg.length);
        if(photo==null)return false;
        try{
            if(photo.getWidth()!=1920 || photo.getHeight()!=1080)return false;
            photo.getPixels(labelPixels,0,tab.width(),tab.left,tab.top,tab.width(),tab.height());
            if(!run.reference(labelPixels))return false;
            if(evidence>0 && !(run instanceof PageScan)){
                new Canvas(editor).drawBitmap(photo,warp,paint);
                int[] pixels=run.buffer();
                editor.getPixels(pixels,0,editor.getWidth(),0,0,editor.getWidth(),editor.getHeight());
                run.prime(pixels,evidence);
            }
            return true;
        }finally{photo.recycle();}
    }
    int observe(CaptureRun run,Bitmap raw,Matrix transform,long stamp) throws IOException {
        upright.set(transform);upright.postTranslate(-tab.left,-tab.top);
        new Canvas(label).drawBitmap(raw,upright,paint);
        label.getPixels(labelPixels,0,tab.width(),0,0,tab.width(),tab.height());
        if(strip!=null){
            upright.set(transform);upright.postTranslate(-track.left,-track.top);
            new Canvas(strip).drawBitmap(raw,upright,paint);
            strip.getPixels(stripPixels,0,track.width(),0,0,track.width(),track.height());
            ((PageScan)run).scrollbar(stripPixels,track.width());
        }
        upright.setConcat(warp,transform);
        new Canvas(editor).drawBitmap(raw,upright,paint);
        int[] pixels=run.buffer();
        editor.getPixels(pixels,0,editor.getWidth(),0,0,editor.getWidth(),editor.getHeight());
        return run.sample(pixels,labelPixels,stamp);
    }
    void release(){editor.recycle();label.recycle();if(strip!=null)strip.recycle();}

    static JSONArray sources(CaptureBook book,int start,int end){
        JSONArray spans=new JSONArray();
        for(CaptureBook.Span s:book.spans){
            int first=Math.max(start,s.first),last=Math.min(end,s.last);
            if(last<first)continue;
            if(book.pages)spans.put(result("page",first,"source_frame",s.frame,"source_ms",s.time));
            else spans.put(result("first",first,"last",last,"source_frame",s.frame,
                "source_ms",s.time,"editor_y",s.sourceTop+(first-s.first)*book.line,
                "gutter_similarity_pct",s.quality));
        }
        return spans;
    }
    static JSONObject manifest(CaptureRun run,CaptureTools.Spec spec,JSONObject status) throws JSONException {
        CaptureBook book=run.book;
        JSONArray tiles=new JSONArray();
        for(CaptureBook.Tile t:book.tiles)tiles.put(result("id",t.file.getName(),"first",t.first,"last",t.last,
            "bytes",t.file.length(),"sha256",t.sha256));
        status.put("tiles",tiles).put("width",book.width).put("height",book.line*book.sealed)
            .put("bytes",book.bytes).put("format","image/png")
            .put("editor",CaptureTools.array(spec.quad)).put("identity_roi",CaptureTools.array(spec.tab))
            .put("sources",sources(book,1,book.sealed));
        if(run instanceof PageScan)return status.put("page_height",book.line)
            .put("review",new JSONArray().put("模型按页序结合行号和上下文，仅合并相邻页接缝处重复拍到的行。保留源文件本身的重复行、空行和缩进。")
                .put("核对首尾和漏行，画面不变不能证明文件完整。字符存疑时用 text_bits=0 复核原图。"));
        status.put("row_height",book.line).put("first_page",run.rows.expected>0 &&
                run.rows.expected<10?"operator_confirmed_short_file":"operator_confirmed_digit_templates")
            .put("review",new JSONArray().put("核对正文字符、行尾与文件版本，未执行正文 OCR"));
        return status;
    }
    static JSONObject range(String id,CaptureBook book,int first,int last) throws IOException {
        return range(id,book,first,last,0);
    }
    @SuppressWarnings("deprecation")
    static JSONObject range(String id,CaptureBook book,int first,int last,int bits) throws IOException {
        Bitmap canvas=Bitmap.createBitmap(book.width,(last-first+1)*book.line,Bitmap.Config.ARGB_8888);
        try{
            int copied=0;
            Canvas target=new Canvas(canvas);
            for(CaptureBook.Tile t:book.tiles){
                int start=Math.max(t.first,first),end=Math.min(t.last,last);
                if(start>end)continue;
                BitmapRegionDecoder decoder=BitmapRegionDecoder.newInstance(t.file.getAbsolutePath(),false);
                if(decoder==null)throw new IOException("tile missing");
                try{
                    Rect rect=new Rect(0,(start-t.first)*book.line,book.width,(end+1-t.first)*book.line);
                    Bitmap strip=decoder.decodeRegion(rect,null);
                    if(strip==null)throw new IOException("decode");
                    target.drawBitmap(strip,0,(start-first)*book.line,null);
                    strip.recycle();copied+=end-start+1;
                }finally{decoder.recycle();}
            }
            if(copied!=last-first+1)throw new IOException("range missing");
            int width=book.width,height=canvas.getHeight();
            byte[] data;
            if(bits==0){
                ByteArrayOutputStream encoded=new ByteArrayOutputStream();
                if(!canvas.compress(Bitmap.CompressFormat.PNG,100,encoded))throw new IOException("encode");
                data=encoded.toByteArray();
            }else{
                int[] rgb=new int[width*height];
                canvas.getPixels(rgb,0,width,0,0,width,height);
                TextPng preview=TextPng.encode(rgb,width,height,bits);
                width=preview.width;data=preview.data;
            }
            JSONObject info=result("job_id",id,"first",first,"last",last,"width",width,"height",height,
                "sources",sources(book,first,last),book.pages?"page_height":"row_height",book.line,"sha256",CaptureBook.hex(CaptureBook.digest().digest(data)),
                "png",Base64.encodeToString(data,Base64.NO_WRAP));
            if(bits!=0)try{
                info.put("text_bits",bits).put("source_width",book.width);
            }catch(JSONException e){throw new IOException(e);}
            return info;
        }finally{canvas.recycle();}
    }
}
