package com.fireframe.home;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

// Exports and imports FireFrame's docked apps and hidden apps as a JSON file.
public class ConfigBackup {
    static final String FILE_NAME = "fireframe-config.json";
    static final String PREF_DOCK = "dock";

    public static class ExportResult {
        public final boolean success;
        public final String locationLabel;
        public final int dockedCount;
        public final int hiddenCount;
        public final String error;

        ExportResult(boolean success, String locationLabel, int dockedCount, int hiddenCount, String error) {
            this.success = success;
            this.locationLabel = locationLabel;
            this.dockedCount = dockedCount;
            this.hiddenCount = hiddenCount;
            this.error = error;
        }
    }

    public static class ImportResult {
        public final boolean success;
        public final int dockedCount;
        public final int hiddenCount;
        public final String error;

        ImportResult(boolean success, int dockedCount, int hiddenCount, String error) {
            this.success = success;
            this.dockedCount = dockedCount;
            this.hiddenCount = hiddenCount;
            this.error = error;
        }
    }

    public static class ConfigData {
        public final List<String> dockedApps;
        public final Set<String> hiddenApps;
        public final boolean hasDocked;
        public final boolean hasHidden;

        ConfigData(List<String> dockedApps, Set<String> hiddenApps, boolean hasDocked, boolean hasHidden) {
            this.dockedApps = dockedApps;
            this.hiddenApps = hiddenApps;
            this.hasDocked = hasDocked;
            this.hasHidden = hasHidden;
        }
    }

    public static String toJson(List<String> dockedApps, Collection<String> hiddenApps) throws JSONException {
        JSONObject root = new JSONObject();
        root.put("version", 1);

        JSONArray docked = new JSONArray();
        if (dockedApps != null) {
            for (String pkg : dockedApps) {
                if (pkg != null) {
                    String trimmed = pkg.trim();
                    if (!trimmed.isEmpty()) docked.put(trimmed);
                }
            }
        }

        List<String> sortedHidden = new ArrayList<>();
        if (hiddenApps != null) {
            for (String pkg : hiddenApps) {
                if (pkg != null) {
                    String trimmed = pkg.trim();
                    if (!trimmed.isEmpty() && !sortedHidden.contains(trimmed)) sortedHidden.add(trimmed);
                }
            }
        }
        Collections.sort(sortedHidden);

        root.put("docked_apps", docked);
        root.put("hidden_apps", new JSONArray(sortedHidden));
        return root.toString(2);
    }

    public static ConfigData parseJson(String raw) throws JSONException {
        JSONObject root = new JSONObject(raw);

        JSONArray dockedArr = optArray(root, "docked_apps", "dockedApps", "dock");
        JSONArray hiddenArr = optArray(root, "hidden_apps", "hiddenApps", "hidden");
        if (dockedArr == null && hiddenArr == null) {
            throw new JSONException("Configuration JSON must contain docked_apps or hidden_apps");
        }

        List<String> docked = new ArrayList<>();
        if (dockedArr != null) {
            Set<String> seen = new LinkedHashSet<>();
            for (int i = 0; i < dockedArr.length(); i++) {
                String pkg = dockedArr.optString(i, "").trim();
                if (!pkg.isEmpty() && seen.add(pkg)) docked.add(pkg);
            }
        }

        Set<String> hidden = new HashSet<>();
        if (hiddenArr != null) {
            for (int i = 0; i < hiddenArr.length(); i++) {
                String pkg = hiddenArr.optString(i, "").trim();
                if (!pkg.isEmpty()) hidden.add(pkg);
            }
        }

        return new ConfigData(docked, hidden, dockedArr != null, hiddenArr != null);
    }

    static JSONArray optArray(JSONObject root, String... keys) {
        for (String key : keys) {
            JSONArray arr = root.optJSONArray(key);
            if (arr != null) return arr;
        }
        return null;
    }

    public static ExportResult exportConfig(Context ctx, List<String> currentDock) {
        try {
            List<String> dockToSave = currentDock != null ? new ArrayList<>(currentDock) : new ArrayList<>();
            Set<String> hiddenToSave = AppMenu.getHiddenApps(ctx);
            String json = toJson(dockToSave, hiddenToSave);
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);

            try {
                writeFile(new File(ctx.getFilesDir(), FILE_NAME), bytes);
            } catch (Exception ignored) {}

            File appFile = appConfigFile(ctx);
            try {
                writeFile(appFile, bytes);
            } catch (Exception ignored) {}

            boolean savedToDownloads = writeDownloadsFile(ctx, bytes);
            String label = savedToDownloads ? "Download/" + FILE_NAME : appFile.getAbsolutePath();
            return new ExportResult(true, label, dockToSave.size(), hiddenToSave.size(), null);
        } catch (Exception e) {
            return new ExportResult(false, null, 0, 0, e.getMessage());
        }
    }

    public static ImportResult importConfig(Context ctx) {
        try {
            String raw = readLatestConfig(ctx);
            android.util.Log.e("FireFrameConfig", "importConfig raw len: " + (raw != null ? raw.length() : -1));
            if (raw == null) {
                return new ImportResult(false, 0, 0, "No " + FILE_NAME + " found");
            }

            ConfigData data = parseJson(raw);
            SharedPreferences prefs = ctx.getSharedPreferences("fireframe", Context.MODE_PRIVATE);
            SharedPreferences.Editor editor = prefs.edit();

            if (data.hasHidden) {
                if (data.hiddenApps.isEmpty()) {
                    editor.remove(AppMenu.PREF_HIDDEN_APPS);
                } else {
                    editor.putString(AppMenu.PREF_HIDDEN_APPS, TextUtils.join(",", data.hiddenApps));
                }
            }
            if (data.hasDocked) {
                editor.putString(PREF_DOCK, TextUtils.join(",", data.dockedApps));
            }
            editor.apply();

            int dockedCount = data.hasDocked ? data.dockedApps.size() : 0;
            int hiddenCount = data.hasHidden ? data.hiddenApps.size() : AppMenu.getHiddenApps(ctx).size();
            return new ImportResult(true, dockedCount, hiddenCount, null);
        } catch (Exception e) {
            return new ImportResult(false, 0, 0, "Invalid configuration file");
        }
    }

    static File appConfigFile(Context ctx) {
        File dir = ctx.getExternalFilesDir(null);
        if (dir == null) dir = ctx.getFilesDir();
        return new File(dir, FILE_NAME);
    }

    static File publicDownloadsFile() {
        File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        return dir == null ? null : new File(dir, FILE_NAME);
    }

    static void writeFile(File file, byte[] bytes) throws Exception {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(bytes);
            out.flush();
        }
        try {
            file.setReadable(true, false);
            file.setWritable(true, false);
        } catch (Exception ignored) {}
    }

    static boolean writeDownloadsFile(Context ctx, byte[] bytes) {
        boolean success = false;
        try {
            File f = publicDownloadsFile();
            if (f != null) {
                writeFile(f, bytes);
                success = true;
            }
        } catch (Exception ignored) {}

        if (Build.VERSION.SDK_INT >= 29) {
            try {
                ContentResolver cr = ctx.getContentResolver();
                Uri collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
                Uri target = findMediaStoreDownload(cr, collection);
                if (target != null) {
                    try (OutputStream out = cr.openOutputStream(target, "wt")) {
                        if (out != null) {
                            out.write(bytes);
                            out.flush();
                            success = true;
                        }
                    } catch (Exception ignored) {
                        target = null;
                    }
                }
                if (target == null) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.MediaColumns.DISPLAY_NAME, FILE_NAME);
                    values.put(MediaStore.MediaColumns.MIME_TYPE, "application/json");
                    values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                    target = cr.insert(collection, values);
                    if (target != null) {
                        try (OutputStream out = cr.openOutputStream(target, "wt")) {
                            if (out != null) {
                                out.write(bytes);
                                out.flush();
                                success = true;
                            }
                        }
                    }
                }
            } catch (Exception ignored) {}
        }
        return success;
    }

    static String readLatestConfig(Context ctx) {
        android.util.Log.e("FireFrameConfig", "readLatestConfig started");
        long bestTime = -1;
        String bestContent = null;

        List<File> candidates = new ArrayList<>();
        candidates.add(new File(ctx.getFilesDir(), FILE_NAME));
        File extDir = ctx.getExternalFilesDir(null);
        if (extDir != null) candidates.add(new File(extDir, FILE_NAME));
        File pubFile = publicDownloadsFile();
        if (pubFile != null) candidates.add(pubFile);
        candidates.add(new File("/sdcard/Download", FILE_NAME));
        candidates.add(new File("/storage/emulated/0/Download", FILE_NAME));
        candidates.add(new File("/data/local/tmp", FILE_NAME));

        for (File f : candidates) {
            if (f != null && f.exists() && f.isFile()) {
                String content = readFile(f);
                android.util.Log.e("FireFrameConfig", "Checking candidate file: " + f.getAbsolutePath() + ", content len: " + (content != null ? content.length() : -1));
                if (content != null && !content.trim().isEmpty()) {
                    long mod = f.lastModified();
                    if (bestContent == null || mod >= bestTime) {
                        bestTime = mod;
                        bestContent = content;
                    }
                }
            } else {
                android.util.Log.e("FireFrameConfig", "Candidate file not found or not file: " + (f != null ? f.getAbsolutePath() : "null"));
            }
        }

        if (Build.VERSION.SDK_INT >= 29) {
            Uri[] collections = {
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                MediaStore.Files.getContentUri("external")
            };
            for (Uri collection : collections) {
                try {
                    ContentResolver cr = ctx.getContentResolver();
                    String[] proj = {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_MODIFIED};
                    String sel = MediaStore.MediaColumns.DISPLAY_NAME + "=? OR " + MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ?";
                    String[] args = {FILE_NAME, "fireframe-config%.json"};
                    try (Cursor c = cr.query(collection, proj, sel, args,
                            MediaStore.MediaColumns.DATE_MODIFIED + " DESC")) {
                        if (c != null) {
                            int idIdx = c.getColumnIndex(MediaStore.MediaColumns._ID);
                            int modIdx = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED);
                            while (c.moveToNext()) {
                                long id = c.getLong(idIdx);
                                long modMs = (modIdx >= 0 ? c.getLong(modIdx) : 0) * 1000L;
                                Uri uri = ContentUris.withAppendedId(collection, id);
                                try (InputStream in = cr.openInputStream(uri)) {
                                    String content = readStream(in);
                                    if (content != null && !content.trim().isEmpty()) {
                                        if (bestContent == null || modMs >= bestTime) {
                                            bestTime = modMs;
                                            bestContent = content;
                                        }
                                    }
                                } catch (Exception ignored) {}
                            }
                        }
                    }
                } catch (Exception ignored) {}
            }
        }

        return bestContent;
    }

    static Uri findMediaStoreDownload(ContentResolver cr, Uri collection) {
        String[] proj = {MediaStore.MediaColumns._ID};
        String sel = MediaStore.MediaColumns.DISPLAY_NAME + "=?";
        try (Cursor c = cr.query(collection, proj, sel, new String[] {FILE_NAME},
                MediaStore.MediaColumns.DATE_MODIFIED + " DESC")) {
            if (c != null && c.moveToFirst()) {
                return ContentUris.withAppendedId(collection, c.getLong(0));
            }
        } catch (Exception ignored) {}
        return null;
    }

    static String readFile(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            return readStream(in);
        } catch (Exception e) {
            return null;
        }
    }

    static String readStream(InputStream in) {
        if (in == null) return null;
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }
}
