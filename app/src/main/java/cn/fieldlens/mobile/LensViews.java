package cn.fieldlens.mobile;

import android.content.Context;
import android.graphics.*;
import android.view.*;

final class LensViews {
    private LensViews(){}
    static final int BG=0xff0d131a, PANEL=0xff17212b, BUTTON=0xff283745, INK=0xfff1f5f7,
        SOFT=0xffa8b9c8, MINT=0xff69e4c2, DARK=0xff0a2a26, BORDER=0xff344451;

    static final class LinkIcon extends View {
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path glyph=new Path();
        private final boolean network;
        LinkIcon(Context c,boolean wifi){
            super(c);network=wifi;
            paint.setStrokeWidth(1.8f);paint.setStrokeCap(Paint.Cap.ROUND);paint.setStrokeJoin(Paint.Join.ROUND);
            if(network){
                glyph.addArc(5,9,27,31,224,92);
                glyph.addArc(9,13,23,27,224,92);
                glyph.addArc(13,17,19,23,224,92);
            }else{
                glyph.moveTo(10,10);glyph.lineTo(21,20);glyph.lineTo(16,25);glyph.lineTo(16,7);
                glyph.lineTo(21,12);glyph.lineTo(10,22);
            }
        }
        @Override protected void onDraw(Canvas c){
            c.save();c.scale(getWidth()/32f,getHeight()/32f);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(isActivated()?0xff173b37:BUTTON);
            c.drawRoundRect(0,0,32,32,10,10,paint);
            paint.setColor(isActivated()?MINT:SOFT);
            if(network)c.drawCircle(16,21,1.35f,paint);
            paint.setStyle(Paint.Style.STROKE);c.drawPath(glyph,paint);c.restore();
        }
    }

    /** Center-crop guides and a zoomable review. No image is used for the empty state. */
    static final class Finder extends View {
        private final Paint pen=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
        private final float dp;
        private final ScaleGestureDetector zoom;
        private Bitmap image;
        private boolean live,grid;
        private float scale=1,dx,dy,prevX,prevY;
        private String caption="";
        private float[] screen;
        Finder(Context c){
            super(c);
            dp=getResources().getDisplayMetrics().density;
            setContentDescription("相机取景区域");
            zoom=new ScaleGestureDetector(c,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
                @Override public boolean onScale(ScaleGestureDetector detector){
                    float old=scale;
                    scale=Math.max(1,Math.min(6,scale*detector.getScaleFactor()));
                    float x=detector.getFocusX()-getWidth()/2f,y=detector.getFocusY()-getHeight()/2f;
                    dx=x-(x-dx)*scale/old;dy=y-(y-dy)*scale/old;
                    clamp();invalidate();return true;
                }
            });
        }
        void state(Bitmap photo,boolean showing,boolean guides,String text,float[] corners){
            if(image!=photo){image=photo;dx=dy=0;scale=1;}
            live=showing;grid=guides;caption=text;screen=corners;
            setContentDescription(image!=null?"照片预览，双指缩放查看":(live?caption:"尚未启动相机"));
            invalidate();
        }
        private void clamp(){
            float w=getWidth()*(scale-1)/2,h=getHeight()*(scale-1)/2;
            dx=Math.max(-w,Math.min(w,dx));dy=Math.max(-h,Math.min(h,dy));
        }
        @Override public boolean onTouchEvent(MotionEvent e){
            if(image==null)return false;
            zoom.onTouchEvent(e);
            int kind=e.getActionMasked();
            if(kind==MotionEvent.ACTION_DOWN)getParent().requestDisallowInterceptTouchEvent(true);
            if(kind==MotionEvent.ACTION_MOVE && e.getPointerCount()==1 && scale>1){
                dx+=e.getX()-prevX;dy+=e.getY()-prevY;clamp();invalidate();
            }
            if(kind==MotionEvent.ACTION_UP || kind==MotionEvent.ACTION_CANCEL)getParent().requestDisallowInterceptTouchEvent(false);
            int p=kind==MotionEvent.ACTION_POINTER_UP && e.getActionIndex()==0?1:0;
            prevX=e.getX(p);prevY=e.getY(p);return true;
        }
        private void corners(Canvas c,float w,float h,float pad,float n,int color){
            pen.setStyle(Paint.Style.STROKE);pen.setColor(color);pen.setStrokeCap(Paint.Cap.ROUND);pen.setStrokeWidth(dp*1.7f);
            for(int i=0;i<4;i++){
                c.save();c.translate((i&1)==0?pad:w-pad,(i&2)==0?pad:h-pad);
                c.scale((i&1)==0?1:-1,(i&2)==0?1:-1);
                Path p=new Path();p.moveTo(0,n);p.lineTo(0,5*dp);p.quadTo(0,0,5*dp,0);p.lineTo(n,0);
                c.drawPath(p,pen);c.restore();
            }
        }
        private void tag(Canvas c,String text,float x,float y,int color){
            pen.setStyle(Paint.Style.FILL);pen.setTextSize(11.5f*dp);pen.setTextAlign(Paint.Align.LEFT);
            pen.setColor(0xc60d161c);
            c.drawRoundRect(x,y,x+pen.measureText(text)+18*dp,y+23*dp,6*dp,6*dp,pen);
            pen.setColor(color);c.drawText(text,x+9*dp,y+16*dp,pen);
        }
        @Override public void onDraw(Canvas c){
            float w=getWidth(),h=getHeight();
            if(image!=null){
                c.drawColor(BG);clamp();c.save();c.translate(dx,dy);c.scale(scale,scale,w/2,h/2);
                pen.setColor(Color.WHITE);c.drawBitmap(image,null,new RectF(0,0,w,h),pen);c.restore();
                tag(c,caption,10*dp,10*dp,MINT);return;
            }
            if(!live){
                c.drawColor(0xff101d25);
                pen.setStyle(Paint.Style.FILL);pen.setColor(0x263c6871);
                for(float x=w/2% (14*dp);x<w;x+=14*dp)for(float y=h/2%(14*dp);y<h;y+=14*dp)
                    c.drawCircle(x,y,0.85f*dp,pen);
                float x=w/2,y=h*.42f;
                pen.setStyle(Paint.Style.STROKE);pen.setColor(0xff234049);pen.setStrokeWidth(1.5f*dp);
                c.drawCircle(x,y,28*dp,pen);
                pen.setStrokeWidth(2*dp);pen.setColor(MINT);
                c.drawRoundRect(x-18*dp,y-12*dp,x+18*dp,y+10*dp,4*dp,4*dp,pen);
                c.drawLine(x,y+10*dp,x,y+15*dp,pen);c.drawLine(x-7*dp,y+15*dp,x+7*dp,y+15*dp,pen);
                pen.setColor(SOFT);pen.setTextSize(13*dp);pen.setTextAlign(Paint.Align.CENTER);pen.setStyle(Paint.Style.FILL);
                c.drawText(caption,x,y+52*dp,pen);
            }else if(grid){
                pen.setStrokeWidth(dp);pen.setColor(0x88ffffff);
                for(int n=1;n<3;n++){c.drawLine(0,h*n/3,w,h*n/3,pen);c.drawLine(w*n/3,0,w*n/3,h,pen);}
            }
            if(live && screen!=null){
                Path outline=new Path();
                outline.moveTo(w*screen[0]/ScreenTracker.WIDTH,h*screen[1]/ScreenTracker.HEIGHT);
                for(int i=2;i<8;i+=2)outline.lineTo(w*screen[i]/ScreenTracker.WIDTH,h*screen[i+1]/ScreenTracker.HEIGHT);
                outline.close();
                pen.setStyle(Paint.Style.STROKE);pen.setStrokeWidth(1.5f*dp);pen.setColor(MINT);
                c.drawPath(outline,pen);
            }else corners(c,w,h,11*dp,16*dp,live?MINT:0xff508479);
        }
    }

    static final class Pad extends View {
        private final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final InputLink hid;
        private final float dp;
        private float x,y,firstX,firstY,rx,ry,scroll;
        private boolean moved,armed;
        Pad(Context c,InputLink h){
            super(c);hid=h;dp=getResources().getDisplayMetrics().density;
            setClickable(true);setContentDescription("触控板，轻点左键，双指滚动");
        }
        @Override protected void onDraw(Canvas canvas){
            float w=getWidth(),h=getHeight();
            ink.setColor(armed?0xff18362f:0xff101922);
            canvas.drawRoundRect(0,0,w,h,12*dp,12*dp,ink);
            ink.setColor(0xff243442);
            for(float i=w/2%(13*dp);i<w;i+=13*dp)for(float j=h/2%(13*dp);j<h;j+=13*dp)
                canvas.drawCircle(i,j,.82f*dp,ink);
            ink.setTextAlign(Paint.Align.CENTER);ink.setTextSize(12*dp);
            ink.setColor(SOFT);
            canvas.drawText(hid.connected()?"单指移动   ·   轻点左击   ·   双指滚动":"连接电脑后可使用触控板",w/2,h/2+4*dp,ink);
            if(armed){ink.setColor(0x4469e4c2);canvas.drawCircle(x,y,17*dp,ink);}
        }
        @Override public boolean performClick(){super.performClick();if(hid.connected())hid.click(1);return true;}
        @Override public boolean onTouchEvent(MotionEvent e){
            if(!hid.connected()||hid.busy()){release();return false;}
            float xx=e.getX(),yy=e.getY();
            switch(e.getActionMasked()){
                case MotionEvent.ACTION_DOWN:
                    armed=true;moved=false;rx=ry=scroll=0;firstX=x=xx;firstY=y=yy;
                    getParent().requestDisallowInterceptTouchEvent(true);break;
                case MotionEvent.ACTION_POINTER_UP:
                    moved=true;int index=e.getActionIndex()==0?1:0;x=e.getX(index);y=e.getY(index);break;
                case MotionEvent.ACTION_POINTER_DOWN: moved=true;x=xx;y=yy;break;
                case MotionEvent.ACTION_MOVE:
                    if(!armed)break;
                    if(e.getPointerCount()>1){
                        scroll+=(y-yy)/(14*dp);int rows=(int)scroll;
                        if(rows!=0){hid.move(0,0,rows);scroll-=rows;}
                    }else{
                        moved |= Math.hypot(xx-firstX,yy-firstY)>3*dp;
                        if(moved){
                            rx+=(xx-x)*1.8f/dp;ry+=(yy-y)*1.8f/dp;
                            int a=(int)rx,b=(int)ry;
                            if(a!=0 || b!=0){hid.move(a,b,0);rx-=a;ry-=b;}
                        }
                    }
                    x=xx;y=yy;break;
                case MotionEvent.ACTION_UP:
                    if(armed && !moved && e.getEventTime()-e.getDownTime()<400)performClick();
                    release();break;
                case MotionEvent.ACTION_CANCEL:release();break;
                default:break;
            }
            invalidate();return true;
        }
        void release(){armed=false;getParentRequest(false);invalidate();}
        private void getParentRequest(boolean v){if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(v);}
    }
}
