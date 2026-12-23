package com.floatai.app;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Toast;

/**
 * Invisible helper. Used by the Quick Settings tiles and by the floating window when it needs
 * screen-capture permission. Starts the floating service and passes on the action.
 */
public class LaunchActivity extends Activity {

    private static final int REQ_CAPTURE = 31;
    private String act;
    private int prompt;

    private boolean useCore() {
        return !getIntent().getBooleanExtra(OverlayService.EXTRA_OWN_CAPTURE, false)
                && CoreClient.installed(this);
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        act = getIntent().getStringExtra(OverlayService.EXTRA_ACT);
        if (act == null) act = OverlayService.ACT_TOGGLE;
        prompt = getIntent().getIntExtra(OverlayService.EXTRA_PROMPT, -1);

        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Allow \"Display over other apps\" for Float AI first.", Toast.LENGTH_LONG).show();
            Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            finish();
            return;
        }

        boolean needsCapture = OverlayService.ACT_SHOT.equals(act) || OverlayService.ACT_CROP.equals(act);
        OverlayService s = OverlayService.instance;
        // With Capture Core installed, it holds the screen capture (and asks "Start now?" itself).
        if (needsCapture && !useCore() && (s == null || !s.hasCapture())) {
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE);
            return;
        }
        forward(0, null);
    }

    @Override
    protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req != REQ_CAPTURE) return;
        if (result != RESULT_OK || data == null) {
            Toast.makeText(this, "Screen sharing is needed for screenshots. Choose \"Entire screen\".",
                    Toast.LENGTH_LONG).show();
            forward(0, null); // still open the window
            return;
        }
        forward(result, data);
    }

    private void forward(int code, Intent data) {
        Intent i = new Intent(this, OverlayService.class);
        if (getIntent().getExtras() != null) i.putExtras(getIntent().getExtras()); // target, crop area, etc.
        i.setAction(OverlayService.ACTION_RUN);
        String a = act;
        if (data == null && (OverlayService.ACT_SHOT.equals(a) || OverlayService.ACT_CROP.equals(a))
                && !useCore()
                && (OverlayService.instance == null || !OverlayService.instance.hasCapture())) {
            // permission refused: show the floating window, or go back to the full-screen app
            if (getIntent().getBooleanExtra(OverlayService.EXTRA_TO_SCREEN, false)) {
                if (getIntent().getBooleanExtra(OverlayService.EXTRA_RETURN, false)) {
                    Intent back = new Intent(this, MainActivity.class);
                    back.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                    startActivity(back);
                }
                finish();
                overridePendingTransition(0, 0);
                return;
            }
            a = OverlayService.ACT_SHOW;
        }
        i.putExtra(OverlayService.EXTRA_ACT, a);
        i.putExtra(OverlayService.EXTRA_PROMPT, prompt);
        if (data != null) {
            i.putExtra(OverlayService.EXTRA_CODE, code);
            i.putExtra(OverlayService.EXTRA_DATA, data);
        }
        startForegroundService(i);
        finish();
        overridePendingTransition(0, 0);
    }
}
