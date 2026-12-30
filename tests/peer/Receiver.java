package cn.fieldlens.fixture;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.widget.TextView;

/** Foreground HID receiver for the separate LensPeer emulator. Not linked into Field Lens. */
public final class Receiver extends Activity {
    private int position,arrows,clicks,motions;
    private float firstX,lastX,lastY,scroll;
    private int dragged,releases,buttons;
    private int chords,enters,keyUps;
    private final StringBuilder typed=new StringBuilder();
    private TextView status;
    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);
        status=new TextView(this);
        status.setTextSize(24);
        status.setGravity(Gravity.CENTER);
        setContentView(status);showResult();
    }
    private void showResult(){
        status.setText("Position "+position+" / Arrows "+arrows+" / Clicks "+clicks+
            " / Motions "+motions+" / X "+firstX+" to "+lastX+" / Y "+lastY+
            " / Scroll "+scroll+" / Drag "+dragged+" / Releases "+releases+" / Buttons "+buttons+
            " / Chords "+chords+" / Enters "+enters+" / KeyUps "+keyUps+" / Text ["+typed+"]");
    }
    @Override public boolean dispatchGenericMotionEvent(MotionEvent e){
        if(e.getActionMasked()==MotionEvent.ACTION_SCROLL){
            scroll+=e.getAxisValue(MotionEvent.AXIS_VSCROLL);
            showResult();return true;
        }
        if(e.getActionMasked()!=MotionEvent.ACTION_HOVER_MOVE)return super.dispatchGenericMotionEvent(e);
        if(motions++==0)firstX=e.getRawX();
        lastX=e.getRawX();lastY=e.getRawY();showResult();return true;
    }
    @Override public boolean onKeyDown(int key,KeyEvent e){
        if(e.getRepeatCount()==0){
            if(key==KeyEvent.KEYCODE_F && e.isCtrlPressed() && e.isShiftPressed()){
                chords++;showResult();return true;
            }
            if(key==KeyEvent.KEYCODE_ENTER){enters++;showResult();return true;}
            int c=e.getUnicodeChar();
            if(c>=32 && c<=126 && !e.isCtrlPressed() && !e.isAltPressed() && !e.isMetaPressed()){
                typed.append((char)c);showResult();return true;
            }
        }
        if(key==KeyEvent.KEYCODE_DPAD_LEFT)position=1;
        else if(key==KeyEvent.KEYCODE_DPAD_UP)position=2;
        else if(key==KeyEvent.KEYCODE_DPAD_RIGHT)position=3;
        else return super.onKeyDown(key,e);
        arrows++;showResult();return true;
    }
    @Override public boolean onKeyUp(int key,KeyEvent e){
        if(!KeyEvent.isModifierKey(key)){keyUps++;showResult();}
        return super.onKeyUp(key,e);
    }
    @Override public boolean dispatchTouchEvent(MotionEvent e){
        if(e.getActionMasked()==MotionEvent.ACTION_DOWN)clicks++;
        if(e.getActionMasked()==MotionEvent.ACTION_UP)releases++;
        if(e.getActionMasked()==MotionEvent.ACTION_MOVE)dragged++;
        lastX=e.getRawX();lastY=e.getRawY();buttons=e.getButtonState();
        showResult();
        return true;
    }
}
