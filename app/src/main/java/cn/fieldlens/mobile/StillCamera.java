package cn.fieldlens.mobile;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.hardware.camera2.*;
import android.hardware.camera2.params.MeteringRectangle;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.Looper;
import android.util.Size;
import android.util.Range;
import org.json.JSONArray;
import android.view.TextureView;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.Executor;

/** Foreground camera. All Camera2 state is serialized on the main looper. */
final class StillCamera implements TextureView.SurfaceTextureListener {
    interface Listener {
        boolean allowPrefocus();
        void onCameraChange();
        void onPhoto(Bitmap upright,byte[] jpeg);
        void onExposure(long time,boolean sensorClock);
        void onCameraError(String message);
    }
    private final Activity owner;
    private final CameraManager manager;
    private final TextureView view;
    private final Listener listener;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Executor worker;
    private CameraDevice camera;
    private CameraCaptureSession session;
    private android.view.Surface surface;
    private ImageReader reader;
    private CaptureRequest.Builder preview;
    private Size buffer;
    private Rect active;
    private boolean canMeterFocus,autoFocus,focused;
    private boolean waitingForFocus;
    private boolean fineEdges, fineNoise;
    private boolean trySmaller, basicCapture, smallFinder;
    private float maxDiopters, manual=-1, reported=-1;
    private int settlingFrames;
    private boolean settled;
    private float screenFocus=-1;
    private boolean warming, fastNormal;
    private long warmAfter;
    private int[] shotRoi;
    boolean prefocusing(){return warming;}
    boolean calibrated(){return screenFocus>=0;}
    void interaction(){
        warmAfter=android.os.SystemClock.elapsedRealtime()+2200;
        if(warming)discard=true;
    }
    private float scanOrigin=-1;
    private boolean optimized, enhance;
    private int samples;
    private Scan scan;
    private static final class Scan {
        final float[] positions;
        final float[][] scores;
        final int[] bounds;
        final long start=android.os.SystemClock.elapsedRealtime();
        Scan(float[] positions,int[] bounds){
            this.positions=positions;this.bounds=bounds;
            scores=new float[positions.length][];
        }
    }
    String lensInfo(){
        String extra=",\"source_width\":"+reader.getWidth()+",\"source_height\":"+reader.getHeight();
        if(maxDiopters>0)extra+=",\"max_diopters\":"+maxDiopters;
        if(reported>=0)extra+=",\"lens_diopters\":"+reported;
        if(samples>0)extra+=",\"scan_origin_diopters\":"+scanOrigin;
        if(manual>=0)extra+=",\"focus_diopters\":"+manual+",\"lens_settled\":"+settled;
        extra+=",\"screen_detail\":"+enhance+",\"focus_samples\":"+samples+
            ",\"focus_mode\":\""+(optimized?"screen":manual>=0?"manual":"auto")+"\"";
        return extra;
    }
    private Object focusTag;
    private int shotScale=1;
    private final Runnable focusDeadline=this::captureAfterFocus;
    int shotScale(){return shotScale;}
    private float shotZoom=1f;
    float shotZoom(){return shotZoom;}
    private MeteringRectangle[] focusRegion;
    private float[] screen;
    private ScreenTracker tracker;
    private final Bitmap sample=Bitmap.createBitmap(360,480,Bitmap.Config.ARGB_8888);
    private final Bitmap upright=Bitmap.createBitmap(ScreenTracker.WIDTH,ScreenTracker.HEIGHT,Bitmap.Config.ARGB_8888);
    private final Canvas analysisCanvas=new Canvas(upright);
    private final Paint filter=new Paint(Paint.FILTER_BITMAP_FLAG);
    private final int[] pixels=new int[ScreenTracker.WIDTH*ScreenTracker.HEIGHT];
    private boolean analyzing;
    private long nextSample;
    private boolean sensorTime;
    private long previewTime;
    private long yuvFrameNs,yuvStallNs;
    private boolean yuv1080;
    private final FinderRate finderRate=new FinderRate();
    private JSONArray aeRanges=new JSONArray(),highSpeed1080=new JSONArray();
    private long textureMinNs,jpegMinNs;
    private static JSONArray fpsRanges(Range<Integer>[] ranges){
        JSONArray result=new JSONArray();
        if(ranges!=null)for(Range<Integer> r:ranges)result.put(CaptureTools.array(r.getLower(),r.getUpper()));
        return result;
    }
    private Bitmap watchBuffer;
    private int[] watchPixels;
    private int generation, sensor, shotAngle, lastRotation=-1;
    private boolean hasContinuous, hasAuto, hasLock, hasAutoBand;
    private boolean requested,ready,busy,locked,discard;
    private boolean front,switching,canSwitch;
    private float zoom=1, maxZoom=1;
    private final Runnable timeout=()->fail("相机响应超时，请重新取景");
    private long nextRecovery;
    private final Runnable reopen=this::openWhenReady;

    StillCamera(Activity a,TextureView tv,Executor executor,Listener l){
        owner=a; view=tv; worker=executor; listener=l;
        manager=(CameraManager)a.getSystemService(Context.CAMERA_SERVICE);
        tv.setSurfaceTextureListener(this);
    }
    boolean active(){return requested;}
    boolean ready(){return ready;}
    boolean front(){return front;}
    boolean canSwitch(){return canSwitch && ready && !busy;}
    void switchLens(){
        if(!canSwitch())return;
        switching=true;
        trySmaller=basicCapture=smallFinder=false;
        front=!front;
        zoom=1f;
        release();
        listener.onCameraChange();
        openWhenReady();
    }
    boolean busy(){return busy;}
    String progress(){return scan==null?"处理中…":"选焦 "+(samples+1)+"/"+scan.positions.length;}
    boolean locked(){return locked;}
    float[] screen(){return screen;}
    boolean focused(){return focused || (optimized && manual>=0 && settled);}
    boolean canLock(){return hasContinuous || hasAuto || hasLock;}
    boolean canZoom(){return maxZoom>=1.1f;}
    float zoom(){return zoom;}
    String lockName(){return hasLock?(hasContinuous||hasAuto?"锁焦锁光":"锁定曝光"):"锁定焦点";}
    private boolean supports(int[] options,int v){
        if(options!=null) for(int x:options) if(x==v)return true;
        return false;
    }
    void start(){
        if(requested)return;
        trySmaller=basicCapture=smallFinder=false;
        requested=true;
        nextRecovery=0;
        listener.onCameraChange();
        openWhenReady();
    }
    private void openWhenReady(){
        if(!requested || surface!=null)return;
        main.postDelayed(timeout,9000);
        if(view.isAvailable())open();
    }
    private int rotation(){
        int rotation=view.getDisplay()==null?0:view.getDisplay().getRotation();
        return FrameMath.rotation(sensor,rotation*90,front);
    }
    @SuppressLint("MissingPermission")
    private void open(){
        if(owner.checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED){
            fail("相机权限未开启"); return;
        }
        final int g=++generation;
        try{
            String selected=null; CameraCharacteristics info=null;
            int wanted=front?CameraCharacteristics.LENS_FACING_FRONT:CameraCharacteristics.LENS_FACING_BACK;
            canSwitch=false;
            for(String id:manager.getCameraIdList()){
                CameraCharacteristics c=manager.getCameraCharacteristics(id);
                Integer facing=c.get(CameraCharacteristics.LENS_FACING);
                if(facing==null || facing==CameraCharacteristics.LENS_FACING_EXTERNAL)continue;
                if(facing!=wanted)canSwitch=true;
                else if(selected==null){selected=id; info=c;}
            }
            if(info==null){fail("未找到所选摄像头");return;}
            StreamConfigurationMap map=info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if(map==null){fail("无法读取相机支持的尺寸");return;}
            Size full=new Size(1920,1080);
            Size[] yuv=map.getOutputSizes(ImageFormat.YUV_420_888);
            yuv1080=yuv!=null && Arrays.asList(yuv).contains(full);
            yuvFrameNs=yuvStallNs=0;
            if(yuv1080)try{
                yuvFrameNs=map.getOutputMinFrameDuration(ImageFormat.YUV_420_888,full);
                yuvStallNs=map.getOutputStallDuration(ImageFormat.YUV_420_888,full);
            }catch(IllegalArgumentException ignored){}
            Size best=null; long score=Long.MAX_VALUE;
            for(Size s:map.getOutputSizes(ImageFormat.JPEG)){
                long n=FrameMath.stillScore(s.getWidth(),s.getHeight());
                if(trySmaller)n=FrameMath.compatibilityScore(s.getWidth(),s.getHeight());
                if(n<score){score=n;best=s;}
            }
            if(best==null){fail("相机不支持 JPEG 照片");return;}
            score=Long.MAX_VALUE;
            for(Size s:map.getOutputSizes(SurfaceTexture.class)){
                int w=s.getWidth(),h=s.getHeight();
                long target=smallFinder?1280L*960:1920L*1080;
                long n=Math.abs((long)w*best.getHeight()-(long)h*best.getWidth())*10+Math.abs(w*h-target);
                if(w>1920 || h>1080)n+=100000000;
                if(n<score){score=n;buffer=s;}
            }
            if(buffer==null){fail("相机不支持实时取景");return;}
            // Describe the configured output pair separately from YUV and special high-speed sessions.
            aeRanges=fpsRanges(info.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES));
            try{textureMinNs=map.getOutputMinFrameDuration(SurfaceTexture.class,buffer);}
            catch(IllegalArgumentException ignored){textureMinNs=0;}
            try{jpegMinNs=map.getOutputMinFrameDuration(ImageFormat.JPEG,best);}
            catch(IllegalArgumentException ignored){jpegMinNs=0;}
            if(supports(info.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES),
                    CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO))
                try{highSpeed1080=fpsRanges(map.getHighSpeedVideoFpsRangesFor(full));}
                catch(IllegalArgumentException ignored){highSpeed1080=new JSONArray();}
            sensor=info.get(CameraCharacteristics.SENSOR_ORIENTATION);
            sensorTime=Integer.valueOf(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME)
                .equals(info.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE));
            active=info.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            Float z=info.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
            maxZoom=z==null||active==null?1:Math.min(2f,z);
            int[] af=info.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
            hasContinuous=supports(af,CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            hasAuto=supports(af,CaptureRequest.CONTROL_AF_MODE_AUTO);
            Float limit=info.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
            maxDiopters=limit!=null && limit>0 && supports(af,CaptureRequest.CONTROL_AF_MODE_OFF) &&
                supports(info.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES),
                    CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)?limit:0;
            fineEdges=supports(info.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES),
                CaptureRequest.EDGE_MODE_HIGH_QUALITY);
            fineNoise=supports(info.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES),
                CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY);
            Integer regions=info.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF);
            canMeterFocus=regions!=null && regions>0 && active!=null;
            hasLock=Boolean.TRUE.equals(info.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE));
            hasAutoBand=supports(info.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES),CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO);
            SurfaceTexture st=view.getSurfaceTexture();
            if(st==null){fail("取景窗口暂不可用");return;}
            st.setDefaultBufferSize(buffer.getWidth(),buffer.getHeight());
            surface=new android.view.Surface(st);
            reader=ImageReader.newInstance(best.getWidth(),best.getHeight(),ImageFormat.JPEG,2);
            reader.setOnImageAvailableListener(r->readPhoto(g,r),main);
            transform();
            manager.openCamera(selected,new CameraDevice.StateCallback(){
                @Override public void onOpened(CameraDevice c){
                    if(g!=generation){c.close();return;}
                    camera=c; configure(g);
                }
                @Override public void onDisconnected(CameraDevice c){c.close();if(g==generation)fail("相机已断开");}
                @Override public void onError(CameraDevice c,int code){
                    if(g!=generation || c!=camera)c.close();
                    if(g!=generation)return;
                    if(code==ERROR_CAMERA_DEVICE || code==ERROR_CAMERA_SERVICE){
                        long now=android.os.SystemClock.elapsedRealtime();
                        if(now>=nextRecovery && requested && owner.hasWindowFocus()){
                            // The K40 provider takes about five seconds to republish its cameras.
                            nextRecovery=now+60000;
                            release();
                            main.postDelayed(reopen,6000);
                            listener.onCameraChange();
                            listener.onCameraError("相机服务中断，正在恢复取景");
                            return;
                        }
                    }
                    fail("相机不可用（"+code+"），请关闭其他相机应用");
                }
            },main);
        }catch(CameraAccessException | RuntimeException e){fail("无法使用相机，请检查权限或相机占用");}
    }
    @SuppressWarnings("deprecation")
    private void configure(final int g){
        try{
            camera.createCaptureSession(Arrays.asList(surface,reader.getSurface()),new CameraCaptureSession.StateCallback(){
                @Override public void onConfigured(CameraCaptureSession s){
                    if(g!=generation){s.close();return;}
                    session=s;
                    try{
                        preview=camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                        preview.addTarget(surface);
                        apply(preview);
                        session.setRepeatingRequest(preview.build(),null,main);
                    }catch(CameraAccessException | RuntimeException e){fail("无法启动取景");}
                }
                @Override public void onConfigureFailed(CameraCaptureSession s){
                    s.close();
                    if(g!=generation)return;
                    // A listed JPEG stream is not a guarantee it can coexist with the finder.
                    if(!smallFinder && buffer.getWidth()>1280){
                        smallFinder=true;release();openWhenReady();return;
                    }
                    if(!trySmaller && (long)reader.getWidth()*reader.getHeight()>5000000L){
                        trySmaller=true;release();openWhenReady();return;
                    }
                    fail("相机不支持当前的照片与预览组合");
                }
            },main);
        }catch(CameraAccessException | RuntimeException e){fail("无法配置相机");}
    }
    private Rect crop(){return crop(zoom);}
    private Rect crop(float factor){
        int dx=Math.round(active.width()*(1-1/factor)/2f),dy=Math.round(active.height()*(1-1/factor)/2f);
        Rect result=new Rect(active);
        result.inset(dx,dy);
        return result;
    }
    private void apply(CaptureRequest.Builder b){
        if(manual>=0){
            b.set(CaptureRequest.CONTROL_AF_MODE,CaptureRequest.CONTROL_AF_MODE_OFF);
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE,manual);
        }else if(hasContinuous && !(autoFocus && hasAuto))b.set(CaptureRequest.CONTROL_AF_MODE,CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
        else if(hasAuto)b.set(CaptureRequest.CONTROL_AF_MODE,CaptureRequest.CONTROL_AF_MODE_AUTO);
        if(canMeterFocus)b.set(CaptureRequest.CONTROL_AF_REGIONS,manual>=0?null:focusRegion);
        if(hasLock)b.set(CaptureRequest.CONTROL_AE_LOCK,locked);
        if(hasAutoBand)b.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE,CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO);
        if(active!=null)b.set(CaptureRequest.SCALER_CROP_REGION,crop());
    }
    void toggleLock(){
        if(!ready || busy || !canLock())return;
        unpark();
        locked=!locked;
        autoFocus=false;
        if(!locked)resetScreen();
        update(true);
    }
    void cycleZoom(){
        if(!ready || busy || !canZoom())return;
        zoom=zoom>=maxZoom?1f:Math.min(maxZoom,zoom+.5f);
        boolean was=locked || autoFocus;
        locked=false;resetScreen();update(was);
    }
    private void update(boolean trigger){
        try{
            apply(preview);
            if(trigger && (hasContinuous || hasAuto)){
                preview.set(CaptureRequest.CONTROL_AF_TRIGGER,locked || autoFocus?CaptureRequest.CONTROL_AF_TRIGGER_START:CaptureRequest.CONTROL_AF_TRIGGER_CANCEL);
                session.capture(preview.build(),null,main);
                preview.set(CaptureRequest.CONTROL_AF_TRIGGER,CaptureRequest.CONTROL_AF_TRIGGER_IDLE);
            }
            // Late AF results from a prior trigger must not authorize a new exposure.
            preview.setTag(focusTag=new Object());
            session.setRepeatingRequest(preview.build(),screen==null && !waitingForFocus && !autoFocus?null:focusResult,main);
            listener.onCameraChange();
        }catch(CameraAccessException | RuntimeException e){
            if(manual>=0 && (scan!=null || optimized)){
                maxDiopters=0;normalShot();return;
            }
            fail("相机参数设置失败，请重新取景");
        }
    }
    private final CameraCaptureSession.CaptureCallback focusResult=new CameraCaptureSession.CaptureCallback(){
        @Override public void onCaptureCompleted(CameraCaptureSession s,CaptureRequest request,TotalCaptureResult result){
            if(s!=session || request.getTag()!=focusTag)return;
            Float lens=result.get(CaptureResult.LENS_FOCUS_DISTANCE);
            if(lens!=null && lens>=0 && lens<=maxDiopters)reported=lens;
            if(manual>=0){
                Integer state=result.get(CaptureResult.LENS_STATE);
                if(waitingForFocus && ++settlingFrames>=4 &&
                        (state==null || state==CaptureResult.LENS_STATE_STATIONARY) &&
                        lens!=null && Math.abs(lens-manual)<=.12f){
                    settled=true;
                    captureAfterFocus();
                }
                return;
            }
            Integer state=result.get(CaptureResult.CONTROL_AF_STATE);
            if(state==null)return;
            boolean sharp=state==CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED ||
                state==CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED;
            if(focused!=sharp){focused=sharp;listener.onCameraChange();}
            if(waitingForFocus && state==CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED)
                captureAfterFocus();
            if(autoFocus && state==CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED)releaseAutoFocus();
        }
    };
    private void releaseAutoFocus(){
        if(!autoFocus || busy)return;
        autoFocus=false;
        update(true);
    }
    private final Runnable focusTimeout=()->{
        if(!focused)releaseAutoFocus();
    };

    // Map the central portion of the detected display back to the sensor crop.
    private MeteringRectangle[] meter(float[] corners){
        Rect area=crop();
        int degrees=rotation();
        float scale=FrameMath.scale(area.width(),area.height(),degrees,ScreenTracker.WIDTH,ScreenTracker.HEIGHT);
        Matrix toSensor=new Matrix();
        toSensor.setTranslate(-ScreenTracker.WIDTH/2f,-ScreenTracker.HEIGHT/2f);
        toSensor.postScale(1/scale,1/scale);
        toSensor.postRotate(-degrees);
        toSensor.postTranslate(area.exactCenterX(),area.exactCenterY());
        float[] sensorCorners=corners.clone();
        toSensor.mapPoints(sensorCorners);
        RectF bounds=new RectF(sensorCorners[0],sensorCorners[1],sensorCorners[0],sensorCorners[1]);
        for(int i=2;i<8;i+=2)bounds.union(sensorCorners[i],sensorCorners[i+1]);
        bounds.inset(bounds.width()*.25f,bounds.height()*.25f);
        Rect box=new Rect();
        bounds.round(box);
        if(!box.intersect(area) || box.isEmpty())return null;
        return new MeteringRectangle[]{new MeteringRectangle(box,MeteringRectangle.METERING_WEIGHT_MAX)};
    }
    private void resetScreen(){
        unpark();
        main.removeCallbacks(focusTimeout);
        focusTag=null;
        screenFocus=reported=-1;
        screen=null;tracker=null;focusRegion=null;focused=autoFocus=false;
    }
    private void foundScreen(float[] corners){
        if(screen==corners || busy)return;
        unpark();
        warmAfter=Math.max(warmAfter,android.os.SystemClock.elapsedRealtime()+1300);
        screenFocus=reported=-1;
        boolean was=autoFocus;
        main.removeCallbacks(focusTimeout);
        screen=corners;
        focused=false;
        if(locked){listener.onCameraChange();return;}
        autoFocus=corners!=null && (hasContinuous || hasAuto);
        focusRegion=canMeterFocus && corners!=null?meter(corners):null;
        update(was || autoFocus);
        if(autoFocus)main.postDelayed(focusTimeout,2500);
    }

    boolean fullFinder(){
        return buffer!=null && buffer.getWidth()==1920 && buffer.getHeight()==1080 && rotation()%180==0;
    }
    String captureInfo(boolean busy){
        Range<Integer> range=preview==null?null:preview.get(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE);
        return AgentVoice.result("finder_1080p",ready && !front && fullFinder(),"busy",busy,
            "ae_fps_ranges",aeRanges,"requested_fps",range==null?new JSONArray():CaptureTools.array(range.getLower(),range.getUpper()),
            "high_speed_1080p_ranges",highSpeed1080,"texture_min_frame_ns",textureMinNs,"jpeg_min_frame_ns",jpegMinNs,
            "finder_fps_2s",ready?finderRate.fps(android.os.SystemClock.elapsedRealtime()):0,
            "yuv_1080p",yuv1080,"yuv_min_frame_ns",yuvFrameNs,"yuv_stall_ns",yuvStallNs).toString();
    }
    Bitmap finderBuffer(){
        return Bitmap.createBitmap(sensor%180==0?1920:1080,sensor%180==0?1080:1920,Bitmap.Config.ARGB_8888);
    }
    boolean copyFinder(Bitmap buffer,Matrix transform,int outWidth,int outHeight){
        if(!ready || !view.isAvailable())return false;
        float width=view.getWidth(),height=view.getHeight();
        if(width<=0 || height<=0 || view.getBitmap(buffer)==null)return false;
        // TextureView readback precedes the display transform. Map through the actual finder.
        view.getTransform(transform);
        transform.preScale(width/buffer.getWidth(),height/buffer.getHeight());
        transform.postScale(outWidth/width,outHeight/height);
        return true;
    }
    long previewTime(){return previewTime;}
    boolean sensorTime(){return sensorTime;}
    // Only allocate the low-resolution reference on the first observed action.
    int[] watchPixels(){
        if(!ready || busy || !view.isAvailable() || previewTime==0)return null;
        if(watchBuffer==null){
            boolean turn=sensor%180!=0;
            watchBuffer=Bitmap.createBitmap(turn?FrameWatch.HEIGHT:FrameWatch.WIDTH,
                turn?FrameWatch.WIDTH:FrameWatch.HEIGHT,Bitmap.Config.ARGB_8888);
            watchPixels=new int[FrameWatch.WIDTH*FrameWatch.HEIGHT];
        }
        if(view.getBitmap(watchBuffer)==null)return null;
        watchBuffer.getPixels(watchPixels,0,watchBuffer.getWidth(),0,0,watchBuffer.getWidth(),watchBuffer.getHeight());
        return watchPixels;
    }
    private void analyze(long now){
        if(analyzing || busy || now<nextSample)return;
        nextSample=now+240;
        Matrix transform=new Matrix();
        if(!copyFinder(sample,transform,ScreenTracker.WIDTH,ScreenTracker.HEIGHT))return;
        if(tracker==null)tracker=new ScreenTracker();
        ScreenTracker current=tracker;
        analyzing=true;
        worker.execute(()->{
            analysisCanvas.drawBitmap(sample,transform,filter);
            upright.getPixels(pixels,0,upright.getWidth(),0,0,upright.getWidth(),upright.getHeight());
            float[] found=current.track(current.detect(pixels),now);
            main.post(()->{
                analyzing=false;
                if(current==tracker && ready){
                    foundScreen(found);
                    if(found!=null)prefocus();
                }
            });
        });
    }
    // Drain an already requested lab frame without turning it into a manual photo.
    void discardPending(){discard=busy;}
    private void prefocus(){
        long now=android.os.SystemClock.elapsedRealtime();
        if(busy || front || locked || screen==null || screenFocus>=0 || maxDiopters<=0 ||
                reported<=0 || now<warmAfter || !listener.allowPrefocus())return;
        warmAfter=now+30000;
        float[] positions=ScreenDetail.positions(reported,maxDiopters,focused);
        if(positions.length<3)return;
        shotAngle=rotation();shotZoom=zoom;shotRoi=null;
        shotScale=FrameMath.photoScale(true,reader.getWidth(),reader.getHeight(),shotAngle);
        fastNormal=optimized=discard=false;samples=0;
        warming=busy=enhance=true;
        main.postDelayed(timeout,10000);
        startScan(positions);
    }
    private void startScan(float[] positions){
        scanOrigin=reported;
        scan=new Scan(positions,ScreenTracker.imageCorners(screen,
            FrameMath.WIDTH*shotScale,FrameMath.HEIGHT*shotScale));
        moveLens(positions[0]);
    }
    private void endWarm(){
        boolean keep=optimized && settled && !discard && screenFocus>=0;
        scan=null;warming=busy=discard=waitingForFocus=false;
        main.removeCallbacks(focusDeadline);main.removeCallbacks(timeout);
        if(!keep){screenFocus=-1;optimized=false;restoreLens();}
        listener.onCameraChange();
    }
    void take(){take(false,-1,-1,0,-1,true,null,false);}
    void takeLocal(){
        if(warming && !discard){warming=false;return;}
        take(true,-1,-1,0,-1,true,null,false);
    }
    private MeteringRectangle[] spot(int x,int y){
        if(!FrameMath.validFocus(x,y) || locked || !canMeterFocus || !hasAuto)return null;
        float u=x*(float)ScreenTracker.WIDTH/FrameMath.WIDTH;
        float v=y*(float)ScreenTracker.HEIGHT/FrameMath.HEIGHT;
        // meter() uses the middle half. This yields a 240x144 focus region.
        return meter(new float[]{u-60,v-36,u+60,v-36,u+60,v+36,u-60,v+36});
    }
    // No shutter release, new input guard, or retry of the paused task.
    void focusLabel(int x,int y){
        if(!ready || busy || front || manual>=0 || screen!=null || autoFocus)return;
        MeteringRectangle[] target=spot(x,y);
        if(target==null)return;
        main.removeCallbacks(focusTimeout);
        update(true);
        if(!ready)return;
        autoFocus=true;focused=false;focusRegion=target;
        update(true);
        if(ready)main.postDelayed(focusTimeout,2500);
    }
    boolean take(boolean hd,int x,int y,float factor,float diopters,boolean screenDetail,int[] roi,boolean automatic){
        if(!ready || busy)return false;
        if(diopters>=0 && (locked || x>=0 || maxDiopters<=0 || diopters>maxDiopters))return false;
        if(factor>maxZoom)return false;
        shotZoom=factor==0?zoom:factor;
        if(factor<0)shotZoom=FrameMath.fitZoom(
            ScreenTracker.imageCorners(screen,FrameMath.WIDTH,FrameMath.HEIGHT),zoom,maxZoom);
        MeteringRectangle[] target=null;
        if(x>=0){
            target=spot(x,y);
            if(target==null)return false;
        }
        busy=true;shotAngle=rotation();shotRoi=roi;
        fastNormal=automatic && !hd;
        shotScale=FrameMath.photoScale(hd,reader.getWidth(),reader.getHeight(),shotAngle);
        enhance=screenDetail && !front && (screen!=null || hd);
        boolean parked=optimized && manual>=0 && settled && screenFocus==manual;
        boolean reuse=parked && enhance && target==null && diopters<0 && !locked && shotZoom==zoom;
        if(parked && !reuse)unpark();
        scan=null;samples=0;optimized=false;
        listener.onCameraChange();
        main.postDelayed(timeout,10000);
        if(reuse){optimized=true;captureStill();return true;}
        if(parked && target==null && diopters<0){
            waitingForFocus=true;main.postDelayed(focusDeadline,950);update(autoFocus);return true;
        }
        if(diopters>=0){
            moveLens(diopters);
            return true;
        }
        // Never displace a caller's manual lock, spot AF or a zoom-specific request.
        if(enhance && target==null && screen!=null && !locked && shotZoom==zoom && maxDiopters>0){
            if(screenFocus>=0){
                optimized=true;
                moveLens(screenFocus);
                return true;
            }
            if(hd && reported>0){
                float[] positions=ScreenDetail.positions(reported,maxDiopters,focused);
                if(positions.length>=3){
                    startScan(positions);
                    return true;
                }
            }
        }
        if(target==null){captureStill();return true;}
        main.removeCallbacks(focusTimeout);
        // Cancel the previous lock and issue a fresh trigger on the selected region.
        autoFocus=false;
        update(true);
        if(!ready || !busy)return false;
        autoFocus=true;focused=false;focusRegion=target;waitingForFocus=true;
        main.postDelayed(focusDeadline,2500);
        update(true);
        return true;
    }
    private void moveLens(float distance){
        main.removeCallbacks(focusTimeout);
        manual=distance;
        reported=-1;
        settled=focused=false;
        settlingFrames=0;
        waitingForFocus=true;
        main.postDelayed(focusDeadline,650);
        update(false);
    }
    private void unpark(){
        if(!optimized || manual<0)return;
        optimized=false;manual=reported=-1;settled=false;
        if(preview!=null)preview.set(CaptureRequest.LENS_FOCUS_DISTANCE,null);
    }
    private void restoreLens(){
        if(manual<0)return;
        manual=reported=-1;
        focused=false;
        preview.set(CaptureRequest.LENS_FOCUS_DISTANCE,null);
        update(autoFocus);
    }
    private void captureAfterFocus(){
        if(!waitingForFocus || !busy || !ready)return;
        waitingForFocus=false;
        main.removeCallbacks(focusDeadline);
        if(warming && discard){endWarm();return;}
        if((scan!=null || optimized) && !settled){
            normalShot();
            return;
        }
        if(warming && scan==null){endWarm();return;}
        captureStill();
    }
    private void normalShot(){
        if(warming){endWarm();return;}
        scan=null;screenFocus=-1;optimized=false;
        restoreLens();
        if(ready && busy){
            waitingForFocus=true;
            main.postDelayed(focusDeadline,950);
        }
    }
    private void nextSample(Scan current,float[] values){
        if(current!=scan || !busy || !ready)return;
        if(warming && discard){endWarm();return;}
        current.scores[samples++]=values;
        if(!discard && samples<current.positions.length &&
            android.os.SystemClock.elapsedRealtime()-current.start<4600){
            moveLens(current.positions[samples]);
            return;
        }
        scan=null;
        if(discard){
            discard=busy=false;
            main.removeCallbacks(timeout);restoreLens();listener.onCameraChange();return;
        }
        float distance=ScreenDetail.balance(current.positions,current.scores,samples);
        if(distance<0){normalShot();return;}
        screenFocus=distance;
        optimized=true;
        // Only a fresh exposure at the selected setting may carry a frame id or guard.
        moveLens(screenFocus);
    }
    private static float[] scores(Bitmap photo,int[] xy){
        int cols=ScreenDetail.COLS,rows=ScreenDetail.ROWS;
        float[] result=new float[cols*rows];
        // Lens breathing can move the bezel several pixels relative to the finder.
        int pad=Math.max(4,photo.getHeight()/75);
        int left=Math.max(0,Math.max(xy[0],xy[6]))+pad, top=Math.max(0,Math.max(xy[1],xy[3]))+pad;
        int w=(Math.min(photo.getWidth(),Math.min(xy[2],xy[4]))-pad-left)/cols;
        int h=(Math.min(photo.getHeight(),Math.min(xy[5],xy[7]))-pad-top)/rows;
        if(w<16 || h<16)return result;
        int[] patch=new int[w*h];
        for(int y=0;y<rows;y++)for(int x=0;x<cols;x++){
            photo.getPixels(patch,0,w,left+w*x,top+h*y,w,h);
            result[y*cols+x]=ScreenDetail.measure(patch,w,h);
        }
        return result;
    }
    private static void detail(Bitmap photo,int scale){
        int w=photo.getWidth(),h=photo.getHeight();
        int margin=ScreenDetail.RADIUS, block=ScreenDetail.BLOCK;
        int[] argb=new int[w*(block+2*margin)];
        int[] sums=new int[(w+1)*(block+2*margin+1)];
        int[] above=new int[w*margin];
        for(int y=margin;y<h-margin;y+=block){
            int count=Math.min(block,h-y-margin);
            photo.getPixels(argb,0,w,0,y-margin,w,count+2*margin);
            // Restore the unfiltered overlap so the result is independent of strip height.
            if(y>margin)System.arraycopy(above,0,argb,0,above.length);
            System.arraycopy(argb,w*count,above,0,above.length);
            ScreenDetail.enhance(argb,sums,w,count+2*margin,scale);
            photo.setPixels(argb,w*margin,w,0,y,w,count);
        }
    }
    private void captureStill(){
        int g=generation;
        try{
            CaptureRequest.Builder b=camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
            b.addTarget(reader.getSurface());
            apply(b);
            if(active!=null && shotZoom!=zoom)b.set(CaptureRequest.SCALER_CROP_REGION,crop(shotZoom));
            // Rotate the pixels ourselves so readers need not interpret EXIF.
            b.set(CaptureRequest.JPEG_ORIENTATION,0);
            b.set(CaptureRequest.JPEG_QUALITY,(byte)(shotScale==2 || enhance?98:95));
            if(!basicCapture && (shotScale==2 || enhance)){
                if(fineEdges)b.set(CaptureRequest.EDGE_MODE,CaptureRequest.EDGE_MODE_HIGH_QUALITY);
                if(fineNoise)b.set(CaptureRequest.NOISE_REDUCTION_MODE,CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY);
            }
            session.capture(b.build(),new CameraCaptureSession.CaptureCallback(){
                @Override public void onCaptureFailed(CameraCaptureSession s,CaptureRequest r,CaptureFailure f){
                    if(g==generation && s==session && busy)retryCapture("拍照失败，请重新取景");
                }
            },main);
        }catch(CameraAccessException | RuntimeException e){retryCapture("拍照失败，请检查摄像头");}
    }
    private void retryCapture(String error){
        // Retry optional ISP modes once. A rejected automatic scan can use ordinary AF.
        if(!basicCapture && (shotScale==2 || enhance) && (fineEdges || fineNoise)){
            basicCapture=true;
            captureStill();
        }else if(scan!=null || optimized){
            maxDiopters=0;normalShot();
        }else fail(error);
    }
    private void readPhoto(final int g,ImageReader r){
        if(g!=generation || !busy)return;
        final byte[] bytes; final int degrees=shotAngle, scale=shotScale;
        final Scan current=scan;
        final boolean process=enhance;
        final boolean fast=fastNormal;
        final int[] box=current==null && shotRoi!=null?FrameMath.scaleRoi(shotRoi,scale):null;
        final int workScale=process && current==null && !fast?
            FrameMath.photoScale(true,r.getWidth(),r.getHeight(),degrees):scale;
        try(Image image=r.acquireLatestImage()){
            if(image==null)return;
            boolean exact=sensorTime && image.getTimestamp()>0;
            if(current==null)
                listener.onExposure(exact?image.getTimestamp()/1000000:android.os.SystemClock.elapsedRealtime(),exact);
            ByteBuffer b=image.getPlanes()[0].getBuffer();
            bytes=new byte[b.remaining()]; b.get(bytes);
        }catch(RuntimeException e){fail("照片读取失败");return;}
        if(current==null && !optimized)restoreLens();
        if(g!=generation)return;
        worker.execute(()->{
            try{
                BitmapFactory.Options options=new BitmapFactory.Options();
                options.inJustDecodeBounds=true;
                BitmapFactory.decodeByteArray(bytes,0,bytes.length,options);
                options.inJustDecodeBounds=false;
                options.inMutable=process && current==null;
                options.inSampleSize=fast && FrameMath.photoScale(true,options.outWidth,options.outHeight,degrees)==2?2:1;
                while(Math.max(options.outWidth,options.outHeight)/options.inSampleSize>4800) options.inSampleSize*=2;
                Bitmap raw=BitmapFactory.decodeByteArray(bytes,0,bytes.length,options);
                if(raw==null)throw new IllegalStateException();
                int w=FrameMath.WIDTH*workScale,h=FrameMath.HEIGHT*workScale;
                // Crop in upright coordinates. Carry the filter halo across the crop edge.
                int pad=process?ScreenDetail.RADIUS:0;
                int x=box==null?0:Math.max(0,box[0]-pad), y=box==null?0:Math.max(0,box[1]-pad);
                int right=box==null?w:Math.min(w,box[2]+pad),bottom=box==null?h:Math.min(h,box[3]+pad);
                Bitmap upright=raw;
                if(box!=null || degrees!=0 || raw.getWidth()!=w || raw.getHeight()!=h){
                    upright=Bitmap.createBitmap(right-x,bottom-y,Bitmap.Config.ARGB_8888);
                    Canvas canvas=new Canvas(upright);
                    float k=FrameMath.scale(raw.getWidth(),raw.getHeight(),degrees,w,h);
                    canvas.translate(w/2f-x,h/2f-y);
                    canvas.rotate(degrees); canvas.scale(k,k);
                    canvas.drawBitmap(raw,-raw.getWidth()/2f,-raw.getHeight()/2f,new Paint(Paint.FILTER_BITMAP_FLAG));
                    raw.recycle();
                }
                if(current!=null){
                    float[] values=scores(upright,current.bounds);
                    upright.recycle();
                    main.post(()->{if(g==generation)nextSample(current,values);});
                    return;
                }
                if(process)detail(upright,workScale);
                final Bitmap result;
                if(box!=null){
                    result=Bitmap.createBitmap(upright,box[0]-x,box[1]-y,box[2]-box[0],box[3]-box[1]);
                    if(result!=upright)upright.recycle();
                }else if(workScale==scale)result=upright;
                else{
                    result=Bitmap.createScaledBitmap(upright,FrameMath.WIDTH*scale,FrameMath.HEIGHT*scale,true);
                    upright.recycle();
                }
                ByteArrayOutputStream out=new ByteArrayOutputStream();
                if(!result.compress(Bitmap.CompressFormat.JPEG,scale==2?97:process?95:90,out))throw new IllegalStateException();
                byte[] jpeg=out.toByteArray();
                main.post(()->{
                    if(g!=generation){result.recycle();return;}
                    main.removeCallbacks(timeout);busy=false;
                    if(autoFocus && !focused)releaseAutoFocus();
                    if(discard){
                        discard=false;result.recycle();listener.onCameraChange();
                    }else listener.onPhoto(result,jpeg);
                });
            }catch(RuntimeException | OutOfMemoryError e){
                main.post(()->{if(g==generation)fail("无法处理照片，试试关闭其他应用");});
            }
        });
    }
    void transform(){
        int w=view.getWidth(),h=view.getHeight();
        if(buffer==null || w==0 || h==0)return;
        // TextureView already applies the sensor rotation. Correct only the display rotation
        // and undo its initial stretch. A JPEG with orientation 0 still needs both rotations.
        int bw=buffer.getWidth(),bh=buffer.getHeight(),r=rotation();
        lastRotation=r;
        int tw=sensor%180==0?bw:bh,th=sensor%180==0?bh:bw;
        float s=FrameMath.scale(bw,bh,r,w,h);
        Matrix m=new Matrix();
        m.setTranslate(-w*.5f,-h*.5f);
        // TextureView mirrors front cameras by default. Keep text readable like the JPEG.
        m.postScale((front?-s:s)*tw/w,s*th/h);m.postRotate(r-sensor);m.postTranslate(w*.5f,h*.5f);
        view.setTransform(m);
    }
    void stop(){
        requested=front=switching=false;zoom=1f;
        release();
        listener.onCameraChange();
    }
    private void release(){
        waitingForFocus=false;main.removeCallbacks(focusDeadline);
        scan=null;optimized=warming=false;warmAfter=0;
        manual=reported=-1;
        generation++;main.removeCallbacks(timeout);main.removeCallbacks(reopen);
        resetScreen();
        ready=locked=busy=discard=false;
        if(session!=null){session.close();session=null;}
        if(camera!=null){camera.close();camera=null;}
        if(reader!=null){reader.close();reader=null;}
        if(surface!=null){surface.release();surface=null;}
        buffer=null;preview=null;previewTime=0;watchPixels=null;
        finderRate.reset();textureMinNs=jpegMinNs=yuvFrameNs=yuvStallNs=0;yuv1080=false;
        aeRanges=new JSONArray();highSpeed1080=new JSONArray();
        if(watchBuffer!=null){watchBuffer.recycle();watchBuffer=null;}
    }
    private void fail(String message){
        if(switching && requested){
            switching=false;front=!front;release();
            listener.onCameraError("切换失败，正在恢复原摄像头");
            listener.onCameraChange();openWhenReady();return;
        }
        stop();listener.onCameraError(message);
    }
    @Override public void onSurfaceTextureAvailable(SurfaceTexture s,int w,int h){if(requested && surface==null)open();}
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture s,int w,int h){transform();}
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture s){if(requested)stop();return true;}
    @Override public void onSurfaceTextureUpdated(SurfaceTexture s){
        finderRate.frame(s.getTimestamp(),android.os.SystemClock.elapsedRealtime());
        previewTime=sensorTime?s.getTimestamp()/1000000:android.os.SystemClock.elapsedRealtime();
        if(requested && lastRotation!=rotation()){
            transform();
            foundScreen(null);
            tracker=null;
        }
        if(!ready && session!=null && requested){ready=true;switching=false;main.removeCallbacks(timeout);listener.onCameraChange();}
        if(ready)analyze(android.os.SystemClock.elapsedRealtime());
    }
}
