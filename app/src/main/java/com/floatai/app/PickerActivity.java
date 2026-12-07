package com.floatai.app;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

/** Invisible helper for the floating window: opens a picker directly, copies the file, hands it over. */
public class PickerActivity extends Activity {

    static final String EXTRA_KIND = "kind";
    static final String KIND_PHOTO = "photo", KIND_DOC = "doc", KIND_CHOOSER = "chooser";
    private static final int REQ = 41;
    private String kind;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        kind = getIntent().getStringExtra(EXTRA_KIND);
        if (kind == null) kind = KIND_PHOTO;
        Intent[] intents = KIND_PHOTO.equals(kind) ? FileUtil.photoIntents()
                : KIND_DOC.equals(kind) ? FileUtil.docIntents() : FileUtil.anyFileIntents();
        if (!FileUtil.startFirst(this, intents, REQ)) deliver(null);
    }

    @Override
    protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req != REQ) return;
        Uri uri = (result == RESULT_OK && data != null) ? data.getData() : null;
        if (uri == null) { deliver(null); return; }
        new Thread(() -> {
            FileUtil.Picked p;
            try { p = FileUtil.copy(this, uri); } catch (Exception e) { p = null; }
            final FileUtil.Picked fp = p;
            new Handler(Looper.getMainLooper()).post(() -> deliver(fp));
        }).start();
    }

    private void deliver(FileUtil.Picked p) {
        OverlayService s = OverlayService.instance;
        if (s != null) s.onPicked(p, kind);
        finish();
        overridePendingTransition(0, 0);
    }
}
