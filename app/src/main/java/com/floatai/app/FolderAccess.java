package com.floatai.app;

import android.content.Context;
import android.content.Intent;
import android.content.UriPermission;
import android.net.Uri;
import android.provider.DocumentsContract;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Only grants made through our Settings picker. Never consult the legacy document browser. */
final class FolderAccess {
    static final String ENABLED = "chat_folders_enabled";
    static final String ROOTS = "chat_folder_trees";
    private static final int READ = Intent.FLAG_GRANT_READ_URI_PERMISSION;
    private static final int WRITE = Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
    private static final String STORAGE = "com.android.externalstorage.documents";

    private FolderAccess() {}

    static boolean enabled(Context c) {
        return Prefs.get(c).getBoolean(ENABLED, false);
    }

    static List<String> roots(Context c) {
        List<String> roots = new ArrayList<>(Prefs.get(c).getStringSet(ROOTS, Collections.emptySet()));
        Collections.sort(roots);
        return roots;
    }

    static Intent picker() {
        return new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                .addFlags(READ | WRITE | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                        | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
    }

    static String label(String tree) {
        return DocumentsContract.getTreeDocumentId(Uri.parse(tree));
    }

    static boolean valid(Uri uri) {
        if (uri == null || !STORAGE.equals(uri.getAuthority()) || !DocumentsContract.isTreeUri(uri)) return false;
        String id = DocumentsContract.getTreeDocumentId(uri);
        return FolderRules.validRoot(id) && DocumentsContract.buildTreeDocumentUri(STORAGE, id).equals(uri);
    }

    static void add(Context c, Intent result) {
        Uri uri = result.getData();
        if (!enabled(c) || !valid(uri) || (result.getFlags() & READ) == 0)
            throw new IllegalArgumentException("Choose a folder inside internal storage or an SD card.");
        Set<String> saved = new HashSet<>(roots(c));
        for (String old : saved) {
            if (old.equals(uri.toString())) continue; // Re-authorize a lost grant.
            if (FolderRules.overlap(label(old), DocumentsContract.getTreeDocumentId(uri)))
                throw new IllegalArgumentException("This overlaps a saved folder. Remove that folder first.");
        }
        c.getContentResolver().takePersistableUriPermission(uri, result.getFlags() & (READ | WRITE));
        saved.add(uri.toString());
        Prefs.get(c).edit().putStringSet(ROOTS, saved).apply();
    }

    static void remove(Context c, String root) {
        Set<String> saved = new HashSet<>(roots(c));
        saved.remove(root);
        Prefs.get(c).edit().putStringSet(ROOTS, saved).apply();
        try {
            c.getContentResolver().releasePersistableUriPermission(Uri.parse(root), READ | WRITE);
        } catch (SecurityException alreadyRevoked) { /* The local allowlist is authoritative. */ }
    }

    static boolean granted(Context c, Uri tree, boolean write) {
        if (!enabled(c) || !valid(tree) || !roots(c).contains(tree.toString())) return false;
        for (UriPermission p : c.getContentResolver().getPersistedUriPermissions()) {
            if (p.getUri().equals(tree) && p.isReadPermission() && (!write || p.isWritePermission())) return true;
        }
        return false;
    }
}
