package com.floatai.app;

import android.Manifest;
import android.content.ContentUris;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.LruCache;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Recent photos shown inside the floating window. Tap one to attach it. */
class PhotoGrid extends LinearLayout {

    interface Listener {
        void onPhoto(Uri uri);
        void onMore();
        void onClose();
    }

    private final Listener listener;
    private final List<Long> ids = new ArrayList<>();
    private final GridView grid;
    private final TextView empty;
    private final Adapter adapter = new Adapter();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newFixedThreadPool(3);
    private final LruCache<Long, Bitmap> cache = new LruCache<Long, Bitmap>(
            (int) Math.min(24L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 8)) {
        @Override protected int sizeOf(Long k, Bitmap b) { return b.getByteCount(); }
    };

    static boolean hasPermission(Context c) {
        if (Build.VERSION.SDK_INT >= 33) {
            if (c.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED) return true;
            return Build.VERSION.SDK_INT >= 34
                    && c.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED;
        }
        return c.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    static String[] permissions() {
        if (Build.VERSION.SDK_INT >= 34) return new String[]{
                Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED};
        if (Build.VERSION.SDK_INT >= 33) return new String[]{Manifest.permission.READ_MEDIA_IMAGES};
        return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
    }

    PhotoGrid(Context c, Listener l) {
        super(c);
        listener = l;
        setOrientation(VERTICAL);
        setBackgroundColor(Color.WHITE);

        LinearLayout bar = new LinearLayout(c);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Toolbar.dp(c, 6), Toolbar.dp(c, 6), Toolbar.dp(c, 2), Toolbar.dp(c, 6));
        TextView title = new TextView(c);
        title.setText("Choose a photo");
        title.setTextColor(Color.BLACK);
        title.setTextSize(17);
        title.setTypeface(null, Typeface.BOLD);
        bar.addView(title, new LayoutParams(0, -2, 1));
        View more = Toolbar.button(c, IconDrawable.GALLERY, "All photos…", false);
        more.setOnClickListener(v -> listener.onMore());
        bar.addView(more);
        View close = Toolbar.button(c, IconDrawable.CLOSE, null, false);
        close.setOnClickListener(v -> listener.onClose());
        bar.addView(close);
        addView(bar);

        empty = new TextView(c);
        empty.setText("No photos found.");
        empty.setTextColor(Color.BLACK);
        empty.setTextSize(16);
        empty.setPadding(Toolbar.dp(c, 12), Toolbar.dp(c, 12), 0, 0);
        empty.setVisibility(GONE);
        addView(empty);

        grid = new GridView(c);
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth(Toolbar.dp(c, 110));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setHorizontalSpacing(Toolbar.dp(c, 4));
        grid.setVerticalSpacing(Toolbar.dp(c, 4));
        grid.setPadding(Toolbar.dp(c, 4), 0, Toolbar.dp(c, 4), Toolbar.dp(c, 4));
        grid.setOverScrollMode(OVER_SCROLL_NEVER);
        grid.setScrollbarFadingEnabled(false);
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((p, v, pos, id) -> listener.onPhoto(
                ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ids.get(pos))));
        addView(grid, new LayoutParams(-1, 0, 1));
    }

    /** (Re)loads the newest 300 photos. */
    void load() {
        pool.execute(() -> {
            List<Long> found = new ArrayList<>();
            try (Cursor cur = getContext().getContentResolver().query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.Images.Media._ID}, null, null,
                    MediaStore.Images.Media.DATE_ADDED + " DESC")) {
                if (cur != null) while (cur.moveToNext() && found.size() < 300) found.add(cur.getLong(0));
            } catch (Exception ignored) { }
            main.post(() -> {
                ids.clear();
                ids.addAll(found);
                adapter.notifyDataSetChanged();
                grid.setSelection(0);
                empty.setVisibility(ids.isEmpty() ? VISIBLE : GONE);
            });
        });
    }

    void release() {
        pool.shutdownNow();
        cache.evictAll();
    }

    private Bitmap thumb(long id) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                Uri u = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id);
                return getContext().getContentResolver().loadThumbnail(u, new Size(240, 240), null);
            }
            //noinspection deprecation
            return MediaStore.Images.Thumbnails.getThumbnail(getContext().getContentResolver(), id,
                    MediaStore.Images.Thumbnails.MINI_KIND, null);
        } catch (Exception e) {
            return null;
        }
    }

    /** Square image cell. */
    private static class Cell extends ImageView {
        long id = -1;
        Cell(Context c) { super(c); }
        @Override protected void onMeasure(int w, int h) { super.onMeasure(w, w); }
    }

    private class Adapter extends BaseAdapter {
        @Override public int getCount() { return ids.size(); }
        @Override public Object getItem(int i) { return ids.get(i); }
        @Override public long getItemId(int i) { return ids.get(i); }

        @Override
        public View getView(int pos, View convert, ViewGroup parent) {
            Cell cell = convert instanceof Cell ? (Cell) convert : new Cell(getContext());
            cell.setScaleType(ImageView.ScaleType.CENTER_CROP);
            cell.setBackgroundColor(Color.LTGRAY);
            long id = ids.get(pos);
            cell.id = id;
            Bitmap b = cache.get(id);
            cell.setImageBitmap(b);
            if (b == null) {
                pool.execute(() -> {
                    Bitmap t = thumb(id);
                    if (t == null) return;
                    cache.put(id, t);
                    main.post(() -> { if (cell.id == id) cell.setImageBitmap(t); });
                });
            }
            return cell;
        }
    }
}
