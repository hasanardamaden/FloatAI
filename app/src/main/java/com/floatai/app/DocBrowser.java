package com.floatai.app;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Recent documents + folder browser inside the floating window. Tap files to select, then "Attach (N)". */
class DocBrowser extends LinearLayout {

    interface Listener {
        void onFiles(List<File> files);
        void onSystemPicker();
        void onClose();
    }

    static final String[] DOC_EXT = {"pdf", "doc", "docx", "ppt", "pptx", "xls", "xlsx", "txt", "csv",
            "md", "rtf", "epub", "odt", "ods", "odp"};
    static final String[] IMG_EXT = {"jpg", "jpeg", "png", "webp", "heic", "bmp", "gif"};

    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private final List<File> items = new ArrayList<>();
    private final Adapter adapter = new Adapter();
    private final TextView title, empty;
    private final View up, attach;
    private final java.util.LinkedHashMap<String, File> selected = new java.util.LinkedHashMap<>();
    private final File root = Environment.getExternalStorageDirectory();
    private File dir = null; // null = recent documents

    static boolean hasAccess(Context c) {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return c.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    DocBrowser(Context c, Listener l) {
        super(c);
        listener = l;
        setOrientation(VERTICAL);
        setBackgroundColor(Color.WHITE);

        // header
        LinearLayout bar = new LinearLayout(c);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Toolbar.dp(c, 4), Toolbar.dp(c, 6), Toolbar.dp(c, 2), Toolbar.dp(c, 4));
        up = Toolbar.button(c, IconDrawable.BACK, null, false);
        up.setOnClickListener(v -> goUp());
        bar.addView(up);
        title = new TextView(c);
        title.setTextColor(Color.BLACK);
        title.setTextSize(17);
        title.setTypeface(null, Typeface.BOLD);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.START);
        title.setPadding(Toolbar.dp(c, 6), 0, Toolbar.dp(c, 4), 0);
        bar.addView(title, new LayoutParams(0, -2, 1));
        attach = Toolbar.button(c, "check", "Attach", true);
        attach.setOnClickListener(v -> listener.onFiles(new ArrayList<>(selected.values())));
        attach.setVisibility(GONE);
        bar.addView(attach);
        View sys = Toolbar.button(c, IconDrawable.FOLDER, "Files app…", false);
        sys.setOnClickListener(v -> listener.onSystemPicker());
        bar.addView(sys);
        View close = Toolbar.button(c, IconDrawable.CLOSE, null, false);
        close.setOnClickListener(v -> listener.onClose());
        bar.addView(close);
        addView(bar);

        // shortcuts
        HorizontalScrollView hs = new HorizontalScrollView(c);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout chips = new LinearLayout(c);
        chips.setPadding(Toolbar.dp(c, 2), 0, Toolbar.dp(c, 2), Toolbar.dp(c, 4));
        addChip(chips, "Recent", null);
        addChip(chips, "Download", new File(root, Environment.DIRECTORY_DOWNLOADS));
        addChip(chips, "Documents", new File(root, Environment.DIRECTORY_DOCUMENTS));
        addChip(chips, "Books", new File(root, "Books"));
        addChip(chips, "All storage", root);
        hs.addView(chips);
        addView(hs);

        View line = new View(c);
        line.setBackgroundColor(Color.BLACK);
        addView(line, new LayoutParams(-1, Toolbar.dp(c, 1)));

        empty = new TextView(c);
        empty.setTextColor(Color.BLACK);
        empty.setTextSize(16);
        empty.setPadding(Toolbar.dp(c, 12), Toolbar.dp(c, 12), Toolbar.dp(c, 12), 0);
        empty.setVisibility(GONE);
        addView(empty);

        ListView lv = new ListView(c);
        lv.setAdapter(adapter);
        lv.setDivider(null);
        lv.setOverScrollMode(OVER_SCROLL_NEVER);
        lv.setScrollbarFadingEnabled(false);
        lv.setOnItemClickListener((p, v, pos, id) -> {
            File f = items.get(pos);
            if (f.isDirectory()) { open(f); return; }
            String key = f.getAbsolutePath();
            if (selected.remove(key) == null) selected.put(key, f);
            adapter.notifyDataSetChanged();
            updateBar();
        });
        addView(lv, new LayoutParams(-1, 0, 1));
    }

    private void addChip(LinearLayout chips, String label, File target) {
        View b = Toolbar.button(getContext(), target == null ? IconDrawable.DOC : IconDrawable.FOLDER, label, false);
        b.setOnClickListener(v -> open(target));
        chips.addView(b);
    }

    /** Clears the selection and shows Recent. */
    void reset() {
        selected.clear();
        updateBar();
        open(null);
    }

    private void updateBar() {
        int n = selected.size();
        attach.setVisibility(n > 0 ? VISIBLE : GONE);
        Toolbar.setLabel(attach, "Attach (" + n + ")");
    }

    /** Opens a folder, or the recent-documents list when {@code folder} is null. Selection is kept. */
    void open(File folder) {
        dir = folder;
        up.setVisibility(folder == null ? GONE : VISIBLE);
        title.setText(folder == null ? "Recent documents" : pretty(folder));
        pool.execute(() -> {
            List<File> found = folder == null ? recent() : list(folder);
            main.post(() -> {
                items.clear();
                items.addAll(found);
                adapter.notifyDataSetChanged();
                empty.setText(folder == null ? "No documents found. Try a folder above." : "This folder is empty.");
                empty.setVisibility(items.isEmpty() ? VISIBLE : GONE);
            });
        });
    }

    /** Up one folder; from the storage root back to Recent. Returns false if already at Recent. */
    boolean goUp() {
        if (dir == null) return false;
        if (dir.equals(root) || dir.getParentFile() == null) open(null);
        else open(dir.getParentFile());
        return true;
    }

    void release() { pool.shutdownNow(); }

    private String pretty(File f) {
        String p = f.getAbsolutePath(), r = root.getAbsolutePath();
        return p.startsWith(r) ? "Storage" + p.substring(r.length()) : p;
    }

    private static String ext(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static boolean supported(String name, boolean withImages) {
        String e = ext(name);
        for (String x : DOC_EXT) if (x.equals(e)) return true;
        if (withImages) for (String x : IMG_EXT) if (x.equals(e)) return true;
        return false;
    }

    private List<File> recent() {
        List<File> out = new ArrayList<>();
        StringBuilder sel = new StringBuilder();
        String[] args = new String[DOC_EXT.length];
        for (int i = 0; i < DOC_EXT.length; i++) {
            if (i > 0) sel.append(" OR ");
            sel.append(MediaStore.MediaColumns.DISPLAY_NAME).append(" LIKE ?");
            args[i] = "%." + DOC_EXT[i];
        }
        try (Cursor cur = getContext().getContentResolver().query(
                MediaStore.Files.getContentUri("external"),
                new String[]{MediaStore.MediaColumns.DATA}, sel.toString(), args,
                MediaStore.MediaColumns.DATE_MODIFIED + " DESC")) {
            if (cur != null) {
                while (cur.moveToNext() && out.size() < 200) {
                    String path = cur.getString(0);
                    if (path == null) continue;
                    File f = new File(path);
                    if (f.isFile()) out.add(f);
                }
            }
        } catch (Exception ignored) { }
        return out;
    }

    private static List<File> list(File folder) {
        List<File> dirs = new ArrayList<>(), files = new ArrayList<>();
        File[] all = folder.listFiles();
        if (all != null) {
            for (File f : all) {
                if (f.getName().startsWith(".")) continue;
                if (f.isDirectory()) dirs.add(f);
                else if (supported(f.getName(), true)) files.add(f);
            }
        }
        java.util.Comparator<File> byName = (a, b) -> a.getName().compareToIgnoreCase(b.getName());
        dirs.sort(byName);
        files.sort(byName);
        dirs.addAll(files);
        return dirs;
    }

    private class Adapter extends BaseAdapter {
        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int i) { return items.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int pos, View convert, ViewGroup parent) {
            Context c = getContext();
            LinearLayout row;
            ImageView icon, mark;
            TextView name, info;
            if (convert instanceof LinearLayout) {
                row = (LinearLayout) convert;
                icon = (ImageView) row.getChildAt(0);
                LinearLayout texts = (LinearLayout) row.getChildAt(1);
                name = (TextView) texts.getChildAt(0);
                info = (TextView) texts.getChildAt(1);
                mark = (ImageView) row.getChildAt(2);
            } else {
                row = new LinearLayout(c);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(Toolbar.dp(c, 10), Toolbar.dp(c, 9), Toolbar.dp(c, 10), Toolbar.dp(c, 9));
                icon = new ImageView(c);
                row.addView(icon, new LayoutParams(Toolbar.dp(c, 30), Toolbar.dp(c, 30)));
                LinearLayout texts = new LinearLayout(c);
                texts.setOrientation(VERTICAL);
                texts.setPadding(Toolbar.dp(c, 12), 0, 0, 0);
                name = new TextView(c);
                name.setTextColor(Color.BLACK);
                name.setTextSize(16);
                name.setMaxLines(2);
                name.setEllipsize(TextUtils.TruncateAt.END);
                info = new TextView(c);
                info.setTextColor(Color.DKGRAY);
                info.setTextSize(13);
                texts.addView(name);
                texts.addView(info);
                row.addView(texts, new LayoutParams(0, -2, 1));
                mark = new ImageView(c);
                mark.setImageDrawable(new IconDrawable("check"));
                row.addView(mark, new LayoutParams(Toolbar.dp(c, 30), Toolbar.dp(c, 30)));
            }
            File f = items.get(pos);
            boolean isDir = f.isDirectory();
            boolean sel = !isDir && selected.containsKey(f.getAbsolutePath());
            mark.setVisibility(sel ? VISIBLE : INVISIBLE);
            row.setBackground(sel ? Toolbar.box(c, 0xFFE6E6E6, 3, 8) : null);
            name.setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
            icon.setImageDrawable(new IconDrawable(isDir ? IconDrawable.FOLDER
                    : supported(f.getName(), false) ? IconDrawable.DOC : IconDrawable.GALLERY));
            name.setText(f.getName());
            if (isDir) {
                info.setText("Folder");
            } else {
                String when = DateFormat.getDateFormat(c).format(new Date(f.lastModified()));
                String where = dir == null && f.getParentFile() != null ? " · " + f.getParentFile().getName() : "";
                info.setText(Formatter.formatShortFileSize(c, f.length()) + " · " + when + where);
            }
            return row;
        }
    }
}
