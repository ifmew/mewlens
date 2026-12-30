package cn.fieldlens.mobile;

import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.os.Handler;
import android.os.SystemClock;
import java.io.*;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** One on-demand viewfinder stream per foreground sharing session. */
final class LivePreview {
    static final String WAIT_FOR_CAMERA = "waiting";
    static final int WIDTH = FrameMath.WIDTH / 2, HEIGHT = FrameMath.HEIGHT / 2;
    final String path = "/preview/" + UUID.randomUUID() + "/";
    private static final String HEADERS = "Connection: close\r\nCache-Control: no-store\r\n"
        + "Cross-Origin-Resource-Policy: same-origin\r\nReferrer-Policy: no-referrer\r\n"
        + "X-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\n";
    private final Resources resources;
    private final LanMcp owner;
    private final LanMcp.Host host;
    private final Handler main;
    private final AtomicBoolean viewing = new AtomicBoolean();
    private volatile VoiceSession viewer;

    LivePreview(Resources resources, LanMcp owner, LanMcp.Host host, Handler main) {
        this.resources = resources;
        this.owner = owner;
        this.host = host;
        this.main = main;
    }

    boolean streaming() { return viewing.get(); }

    /** One-shot observation without opening or replacing a live viewer. Consumes buffer. */
    static byte[] encode(Bitmap buffer,Matrix transform){
        return encode(buffer,transform,false);
    }
    static byte[] encode(Bitmap buffer,Matrix transform,boolean normal){
        Bitmap frame=null;
        try{
            frame=Bitmap.createBitmap(normal?FrameMath.WIDTH:WIDTH,normal?FrameMath.HEIGHT:HEIGHT,Bitmap.Config.ARGB_8888);
            new Canvas(frame).drawBitmap(buffer,transform,new Paint(Paint.FILTER_BITMAP_FLAG));
            ByteArrayOutputStream jpeg=new ByteArrayOutputStream(96*1024);
            return frame.compress(Bitmap.CompressFormat.JPEG,normal?94:86,jpeg)?jpeg.toByteArray():null;
        }catch(RuntimeException | OutOfMemoryError e){return null;}
        finally{buffer.recycle();if(frame!=null)frame.recycle();}
    }
    VoiceSession viewer(){return viewer;}

    boolean serve(String request, Socket client, boolean reconnect) throws IOException {
        OutputStream out = client.getOutputStream();
        // Explicit same-origin reconnect only. Expired page and MJPEG URLs still return 404.
        if (reconnect && request.equals("/preview/current") && owner.active()) {
            write(out, "HTTP/1.1 200 OK\r\n" + HEADERS + "Content-Type: text/plain; charset=utf-8\r\n\r\n" + path);
            return true;
        }
        // Reloading an old bookmark can still show the reconnect button. It gets no live frames.
        if (request.equals(path) || request.matches("/preview/[0-9a-f-]{36}/")) {
            String status = request.equals(path) ? "200 OK" : "404 Not Found";
            write(out, "HTTP/1.1 " + status + "\r\n" + HEADERS + "Content-Type: text/html; charset=utf-8\r\n\r\n");
            try (InputStream page = resources.openRawResource(R.raw.preview)) {
                byte[] buffer = new byte[4096];
                int count;
                while ((count = page.read(buffer)) != -1) out.write(buffer, 0, count);
            }
            return true;
        }
        if (!request.equals(path + "live.mjpg")) return false;
        if (!viewing.compareAndSet(false, true)) {
            write(out, "HTTP/1.1 409 Conflict\r\n" + HEADERS + "Content-Length: 0\r\n\r\n");
            return true;
        }
        viewer=new VoiceSession(client.getInetAddress().getHostAddress());
        main.post(() -> host.previewChanged(owner));
        try {
            stream(client, out);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            viewer.close();
            viewer=null;
            viewing.set(false);
            main.post(() -> host.previewChanged(owner));
        }
        return true;
    }

    private void stream(Socket client, OutputStream out) throws IOException, InterruptedException {
        client.setTcpNoDelay(true);
        client.setSendBufferSize(96 * 1024);
        write(out, "HTTP/1.1 200 OK\r\n" + HEADERS
            + "X-FieldLens-Voice: " + viewer.token + "\r\n"
            + "Content-Type: multipart/x-mixed-replace; boundary=lens\r\n\r\n");
        Bitmap buffer = Bitmap.createBitmap(720, 960, Bitmap.Config.ARGB_8888);
        Bitmap frame = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
        Matrix transform = new Matrix();
        Canvas canvas = new Canvas(frame);
        Paint filter = new Paint(Paint.FILTER_BITMAP_FLAG);
        ByteArrayOutputStream jpeg = new ByteArrayOutputStream(96 * 1024);
        Runnable closeStalledClient = () -> {
            try { client.close(); } catch (IOException ignored) {}
        };
        // Only TextureView readback runs on the UI thread. Never queue frames behind a slow viewer.
        while (owner.active()) {
            long started = SystemClock.elapsedRealtime();
            FutureTask<String> capture = new FutureTask<>(() -> host.copyPreview(owner, buffer, transform));
            main.post(capture);
            String screen;
            try {
                screen = capture.get(2, TimeUnit.SECONDS);
                if (screen == null) break;
            } catch (ExecutionException | TimeoutException e) {
                break;
            } finally {
                main.removeCallbacks(capture);
            }
            if (WAIT_FOR_CAMERA.equals(screen)) {
                Thread.sleep(150);
                continue;
            }
            canvas.drawBitmap(buffer, transform, filter);
            jpeg.reset();
            if (!frame.compress(Bitmap.CompressFormat.JPEG, 76, jpeg) || !owner.active()) break;
            main.postDelayed(closeStalledClient, 4000);
            try {
                write(out, "--lens\r\nContent-Type: image/jpeg\r\n" + screen + "Content-Length: " + jpeg.size() + "\r\n\r\n");
                jpeg.writeTo(out);
                write(out, "\r\n");
                out.flush();
            } finally {
                main.removeCallbacks(closeStalledClient);
            }
            long wait = started + 83 - SystemClock.elapsedRealtime();
            if (wait > 0) Thread.sleep(wait);
        }
        write(out, "--lens--\r\n");
    }

    private static void write(OutputStream out, String text) throws IOException {
        out.write(text.getBytes(StandardCharsets.US_ASCII));
    }
}
