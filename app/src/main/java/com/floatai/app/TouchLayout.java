package com.floatai.app;

import android.content.Context;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.widget.LinearLayout;

/** Root of the floating window: reports touches inside/outside and the Back key. */
public class TouchLayout extends LinearLayout {

    public interface Listener {
        void onInsideTouch();
        void onOutsideTouch();
        boolean onBack();
    }

    private Listener listener;

    public TouchLayout(Context c) { super(c); }

    public void setListener(Listener l) { listener = l; }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (listener != null) {
            if (ev.getActionMasked() == MotionEvent.ACTION_OUTSIDE) {
                listener.onOutsideTouch();
                return true;
            }
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) listener.onInsideTouch();
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent ev) {
        if (ev.getKeyCode() == KeyEvent.KEYCODE_BACK && listener != null) {
            if (ev.getAction() == KeyEvent.ACTION_UP) listener.onBack();
            return true;
        }
        return super.dispatchKeyEvent(ev);
    }
}
