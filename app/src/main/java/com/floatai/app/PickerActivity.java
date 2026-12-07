package com.floatai.app;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.os.Handler;
import android.os.Looper;

/**
 * Invisible helper for the floating window: opens a system picker (or asks for photo access),
 * copies the chosen file and hands it back. The floating window hides while this is open.
 */
public class PickerActivity extends Activity {

    static final String EXTRA_KIND = "kind";
    static final String KIND_PHOTO = "photo", KIND_DOC = "doc", KIND_CHOOSER = "chooser",
            KIND_PERMISSION = "permission", KIND_FILES_PERMISSION = "files_permission";
    private static final int REQ = 41, REQ_PERM = 42, REQ_FILES = 43;
    private String kind;
    private boolean delivered = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        kind = getIntent().getStringExtra(EXTRA_KIND);
        if (kind == null) kind = KIND_PHOTO;
        if (KIND_PERMISSION.equals(kind)) {
            requestPermissions(PhotoGrid.permissions(), REQ_PERM);
            return;
        }
        if (KIND_FILES_PERMISSION.equals(kind)) {
            if (Build.VERSION.SDK_INT >= 30) {
                Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                Intent general = new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
                android.widget.Toast.makeText(this, "Turn on \"Allow access to manage all files\" for Float AI, then go back.",
                        android.widget.Toast.LENGTH_LONG).show();
                if (!FileUtil.startFirst(this, new Intent[]{i, general}, REQ_FILES)) filesDone();
            } else {
                requestPermissions(new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE}, REQ_FILES);
            }
            return;
        }
        Intent[] intents = KIND_PHOTO.equals(kind) ? FileUtil.photoIntents()
                : KIND_DOC.equals(kind) ? FileUtil.docIntents() : FileUtil.anyFileIntents();
        if (!FileUtil.startFirst(this, intents, REQ)) deliver(null);
    }

    private void filesDone() {
        if (delivered) return;
        delivered = true;
        OverlayService s = OverlayService.instance;
        if (s != null) s.onFilesPermission(DocBrowser.hasAccess(this));
        finish();
        overridePendingTransition(0, 0);
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        super.onRequestPermissionsResult(req, perms, results);
        if (req == REQ_FILES) { filesDone(); return; }
        boolean granted = false;
        for (int r : results) if (r == PackageManager.PERMISSION_GRANTED) granted = true;
        delivered = true;
        OverlayService s = OverlayService.instance;
        if (s != null) s.onPhotoPermission(granted);
        finish();
        overridePendingTransition(0, 0);
    }

    @Override
    protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req == REQ_FILES) { filesDone(); return; }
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
        if (delivered) return;
        delivered = true;
        OverlayService s = OverlayService.instance;
        if (s != null) s.onPicked(p, kind);
        finish();
        overridePendingTransition(0, 0);
    }

    @Override
    protected void onDestroy() {
        // Closed some other way: still bring the floating window back.
        if (!delivered) {
            delivered = true;
            OverlayService s = OverlayService.instance;
            if (s != null) {
                if (KIND_PERMISSION.equals(kind)) s.onPhotoPermission(PhotoGrid.hasPermission(this));
                else if (KIND_FILES_PERMISSION.equals(kind)) s.onFilesPermission(DocBrowser.hasAccess(this));
                else s.onPicked(null, kind);
            }
        }
        super.onDestroy();
    }
}
