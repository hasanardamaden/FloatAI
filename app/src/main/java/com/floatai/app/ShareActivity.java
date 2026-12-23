package com.floatai.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * Invisible: receives pictures shared from other apps (Share → Float AI, or Snap Note's "Ask AI"),
 * copies them in, and hands them to the floating window, which pastes them into the chosen AI with the
 * prompt chosen in Settings → "Pictures shared to Float AI".
 */
public class ShareActivity extends Activity {

    /** Extra for senders: true = ask in the background (window stays hidden; the bubble shows ✓ when answered). */
    public static final String EXTRA_QUICK = "com.floatai.app.extra.QUICK";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Allow \"Display over other apps\" for Float AI first.", Toast.LENGTH_LONG).show();
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
            } catch (Exception ignored) { }
            close();
            return;
        }
        List<Uri> uris = sharedUris(getIntent());
        if (uris.isEmpty()) {
            Toast.makeText(this, "Nothing to send.", Toast.LENGTH_SHORT).show();
            close();
            return;
        }
        boolean quick = getIntent().getBooleanExtra(EXTRA_QUICK, false);
        Site recipient = Site.get(Prefs.shareAi(this));
        String ai = recipient.name;
        Toast.makeText(this, quick ? "Asking " + ai + " in the background. The AI bubble shows ✓ when the answer is ready."
                        : uris.size() == 1 ? "Sending to " + ai + "…" : "Sending " + uris.size() + " pictures to " + ai + "…",
                quick ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT).show();
        // Copy while this screen is open: the permission to read the pictures lasts only that long.
        new Thread(() -> {
            List<FileUtil.Picked> ps = FileUtil.copyAll(this, uris);
            runOnUiThread(() -> {
                if (ps.size() != uris.size()) {
                    Toast.makeText(this, "Couldn't open all pictures. Nothing sent.", Toast.LENGTH_SHORT).show();
                } else {
                    ArrayList<String> paths = new ArrayList<>(), mimes = new ArrayList<>(), names = new ArrayList<>();
                    for (FileUtil.Picked p : ps) {
                        paths.add(p.file.getAbsolutePath());
                        mimes.add(p.mime);
                        names.add(p.name);
                    }
                    Intent i = new Intent(this, OverlayService.class);
                    i.setAction(OverlayService.ACTION_RUN);
                    i.putExtra(OverlayService.EXTRA_ACT, OverlayService.ACT_SHARE);
                    i.putStringArrayListExtra(OverlayService.EXTRA_FILES, paths);
                    i.putStringArrayListExtra(OverlayService.EXTRA_MIMES, mimes);
                    i.putStringArrayListExtra(OverlayService.EXTRA_NAMES, names);
                    i.putExtra(OverlayService.EXTRA_QUICK, quick);
                    i.putExtra(OverlayService.EXTRA_SITE, recipient.key);
                    try {
                        startForegroundService(i);
                    } catch (Exception e) {
                        Toast.makeText(this, "Couldn't open the floating window.", Toast.LENGTH_SHORT).show();
                    }
                }
                close();
            });
        }).start();
    }

    private void close() {
        finish();
        overridePendingTransition(0, 0);
    }

    /** Pictures from ACTION_SEND / ACTION_SEND_MULTIPLE, in order, without duplicates. */
    @SuppressWarnings("deprecation")
    private static List<Uri> sharedUris(Intent in) {
        List<Uri> out = new ArrayList<>();
        if (in == null) return out;
        if (Intent.ACTION_SEND_MULTIPLE.equals(in.getAction())) {
            ArrayList<Uri> list = in.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (list != null) for (Uri u : list) if (u != null && !out.contains(u)) out.add(u);
        } else {
            Uri u = in.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) out.add(u);
        }
        ClipData cd = in.getClipData();
        if (out.isEmpty() && cd != null) {
            for (int k = 0; k < cd.getItemCount(); k++) {
                Uri u = cd.getItemAt(k).getUri();
                if (u != null && !out.contains(u)) out.add(u);
            }
        }
        return out;
    }
}
