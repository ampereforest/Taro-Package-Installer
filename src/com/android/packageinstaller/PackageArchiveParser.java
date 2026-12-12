package com.android.packageinstaller;

import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.provider.OpenableColumns;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Clean-room package archive parser supporting standalone .apk files and split/bundled archives
 * (.apkm, .apks, .xapk, .aspk, .zip). Never modifies or re-signs inner APK entries.
 */
public final class PackageArchiveParser {
    private static final String TAG = "TaroInstaller.Parser";
    private static final int COPY_BUF_SIZE = 256 * 1024;

    public static final class ParsedPackage {
        public final File stagedFile;
        public final boolean deleteStagedOnClose;
        public final File tempBaseApk;
        public final boolean isBundle;
        public final List<String> bundleApkEntries;
        public final String packageName;
        public final String appLabel;
        public final long versionCode;
        public final String versionName;
        public final Drawable icon;
        public final boolean isUpdate;
        public final long totalBytes;

        public ParsedPackage(
                File stagedFile,
                boolean deleteStagedOnClose,
                File tempBaseApk,
                boolean isBundle,
                List<String> bundleApkEntries,
                String packageName,
                String appLabel,
                long versionCode,
                String versionName,
                Drawable icon,
                boolean isUpdate,
                long totalBytes) {
            this.stagedFile = stagedFile;
            this.deleteStagedOnClose = deleteStagedOnClose;
            this.tempBaseApk = tempBaseApk;
            this.isBundle = isBundle;
            this.bundleApkEntries = bundleApkEntries;
            this.packageName = packageName;
            this.appLabel = appLabel;
            this.versionCode = versionCode;
            this.versionName = versionName;
            this.icon = icon;
            this.isUpdate = isUpdate;
            this.totalBytes = totalBytes;
        }

        public void cleanup() {
            if (tempBaseApk != null && tempBaseApk.exists()) {
                tempBaseApk.delete();
            }
            if (deleteStagedOnClose && stagedFile != null && stagedFile.exists()) {
                stagedFile.delete();
            }
        }
    }

    private PackageArchiveParser() {}

    public static ParsedPackage parseUri(Context context, Uri uri) throws IOException {
        if (uri == null) {
            throw new IOException("Null package URI");
        }
        File stagedFile;
        boolean deleteStaged = false;

        if ("file".equalsIgnoreCase(uri.getScheme()) && uri.getPath() != null) {
            File direct = new File(uri.getPath());
            if (direct.canRead() && direct.isFile()) {
                stagedFile = direct;
            } else {
                stagedFile = stageContentToCache(context, uri);
                deleteStaged = true;
            }
        } else {
            stagedFile = stageContentToCache(context, uri);
            deleteStaged = true;
        }

        try {
            return inspectZipArchive(context, stagedFile, deleteStaged, guessDisplayName(context, uri));
        } catch (IOException | RuntimeException e) {
            if (deleteStaged && stagedFile.exists()) {
                stagedFile.delete();
            }
            throw e;
        }
    }

    private static File stageContentToCache(Context context, Uri uri) throws IOException {
        File cacheDir = new File(context.getCacheDir(), "staged");
        if (!cacheDir.exists() && !cacheDir.mkdirs()) {
            throw new IOException("Failed to create cache dir");
        }
        File out = File.createTempFile("pkg_", ".apk", cacheDir);
        ContentResolver cr = context.getContentResolver();
        try (InputStream in = cr.openInputStream(uri);
             FileOutputStream fos = new FileOutputStream(out)) {
            if (in == null) {
                throw new IOException("Unable to open input stream for " + uri);
            }
            byte[] buf = new byte[COPY_BUF_SIZE];
            int n;
            while ((n = in.read(buf)) > 0) {
                fos.write(buf, 0, n);
            }
            fos.flush();
        } catch (IOException e) {
            out.delete();
            throw e;
        }
        return out;
    }

    private static ParsedPackage inspectZipArchive(
            Context context, File archiveFile, boolean deleteStaged, String fallbackName) throws IOException {
        PackageManager pm = context.getPackageManager();
        try (ZipFile zip = new ZipFile(archiveFile)) {
            // If the archive itself has a root AndroidManifest.xml, it is a standalone APK.
            // Never scan or extract embedded *.apk assets (e.g. canary or plugin APKs inside assets/).
            if (zip.getEntry("AndroidManifest.xml") != null) {
                return parseSingleApk(context, pm, archiveFile, deleteStaged, fallbackName);
            }

            List<ZipEntry> nestedApks = new ArrayList<>();
            ZipEntry infoJsonEntry = null;
            ZipEntry manifestJsonEntry = null;
            ZipEntry iconPngEntry = null;

            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                if (e.isDirectory()) continue;
                String name = e.getName();
                if (name.startsWith("__MACOSX/") || name.contains("../")) continue;
                String lower = name.toLowerCase(Locale.US);
                if (lower.startsWith("meta-inf/")) continue;
                if (lower.endsWith(".apk") && e.getSize() != 0) {
                    nestedApks.add(e);
                } else if (lower.equals("info.json")) {
                    infoJsonEntry = e;
                } else if (lower.equals("manifest.json")) {
                    manifestJsonEntry = e;
                } else if (lower.equals("icon.png")) {
                    iconPngEntry = e;
                }
            }

            if (!nestedApks.isEmpty()) {
                return parseBundle(
                        context, pm, archiveFile, deleteStaged, zip,
                        nestedApks, infoJsonEntry, manifestJsonEntry, iconPngEntry, fallbackName);
            }

            throw new IOException("Archive contains neither AndroidManifest.xml nor split APKs");
        }
    }

    private static ParsedPackage parseSingleApk(
            Context context, PackageManager pm, File apkFile, boolean deleteStaged, String fallbackName)
            throws IOException {
        String path = apkFile.getAbsolutePath();
        PackageInfo pi = pm.getPackageArchiveInfo(path, PackageManager.GET_META_DATA);
        if (pi == null || pi.applicationInfo == null) {
            throw new IOException("getPackageArchiveInfo returned null for " + path);
        }
        ApplicationInfo ai = pi.applicationInfo;
        ai.sourceDir = path;
        ai.publicSourceDir = path;

        CharSequence labelCs = ai.loadLabel(pm);
        String label = (labelCs != null && labelCs.length() > 0)
                ? labelCs.toString()
                : (fallbackName != null ? fallbackName : pi.packageName);
        Drawable icon = ColorOsIconRenderer.loadThemedIcon(context, pm, ai);
        boolean isUpdate = isPackageInstalled(pm, pi.packageName);

        return new ParsedPackage(
                apkFile,
                deleteStaged,
                null,
                false,
                Collections.emptyList(),
                pi.packageName,
                label,
                pi.getLongVersionCode(),
                pi.versionName != null ? pi.versionName : "",
                icon,
                isUpdate,
                apkFile.length());
    }

    private static ParsedPackage parseBundle(
            Context context,
            PackageManager pm,
            File bundleFile,
            boolean deleteStaged,
            ZipFile zip,
            List<ZipEntry> nestedApks,
            ZipEntry infoJsonEntry,
            ZipEntry manifestJsonEntry,
            ZipEntry iconPngEntry,
            String fallbackName) throws IOException {

        String jsonPkg = null;
        String jsonLabel = null;
        String jsonBaseApk = null;

        if (infoJsonEntry != null) {
            try {
                JSONObject obj = new JSONObject(readEntryUtf8(zip, infoJsonEntry));
                jsonPkg = obj.optString("pname", null);
                jsonLabel = obj.optString("app_name", null);
            } catch (Throwable t) {
                Log.w(TAG, "info.json parse note: " + t.getMessage());
            }
        }
        if (manifestJsonEntry != null) {
            try {
                JSONObject obj = new JSONObject(readEntryUtf8(zip, manifestJsonEntry));
                if (jsonPkg == null || jsonPkg.isEmpty()) {
                    jsonPkg = obj.optString("package_name", null);
                }
                if (jsonLabel == null || jsonLabel.isEmpty()) {
                    jsonLabel = obj.optString("name", null);
                }
                JSONArray splitApks = obj.optJSONArray("split_apks");
                if (splitApks != null) {
                    for (int i = 0; i < splitApks.length(); i++) {
                        JSONObject item = splitApks.optJSONObject(i);
                        if (item != null && "base".equals(item.optString("id"))) {
                            jsonBaseApk = item.optString("file", null);
                            break;
                        }
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "manifest.json parse note: " + t.getMessage());
            }
        }

        // Select base APK and compatible split APKs for this device ABI
        List<ZipEntry> selected = selectCompatibleEntries(nestedApks, jsonBaseApk, jsonPkg);
        ZipEntry baseEntry = findBaseEntry(selected, jsonBaseApk, jsonPkg);
        if (baseEntry == null) {
            baseEntry = selected.get(0);
        }

        // Extract ONLY base.apk temporarily so PackageManager can load real AdaptiveIconDrawable (Flux/Normal)
        File tempBase = extractSingleEntryToCache(context, zip, baseEntry);
        String pkgName = jsonPkg;
        String label = jsonLabel;
        long versionCode = 0;
        String versionName = "";
        Drawable icon = null;

        try {
            String basePath = tempBase.getAbsolutePath();
            PackageInfo pi = pm.getPackageArchiveInfo(basePath, PackageManager.GET_META_DATA);
            if (pi != null && pi.applicationInfo != null) {
                ApplicationInfo ai = pi.applicationInfo;
                ai.sourceDir = basePath;
                ai.publicSourceDir = basePath;
                if (pi.packageName != null && !pi.packageName.isEmpty()) {
                    pkgName = pi.packageName;
                }
                CharSequence cs = ai.loadLabel(pm);
                if (cs != null && cs.length() > 0 && !cs.toString().equals(pkgName)) {
                    label = cs.toString();
                } else if (label == null || label.isEmpty()) {
                    label = cs != null ? cs.toString() : pkgName;
                }
                versionCode = pi.getLongVersionCode();
                versionName = pi.versionName != null ? pi.versionName : "";
                icon = ColorOsIconRenderer.loadThemedIcon(context, pm, ai);
            }
        } catch (Throwable t) {
            Log.w(TAG, "Base APK metadata parse fallback: " + t.getMessage());
        }

        if (icon == null && iconPngEntry != null) {
            try (InputStream is = zip.getInputStream(iconPngEntry)) {
                Bitmap bmp = BitmapFactory.decodeStream(is);
                icon = ColorOsIconRenderer.fromBitmap(context, pm, bmp);
            } catch (Throwable ignored) {}
        }
        if (icon == null) {
            icon = pm.getDefaultActivityIcon();
        }
        if (label == null || label.isEmpty()) {
            label = fallbackName != null ? fallbackName : (pkgName != null ? pkgName : "App");
        }
        if (pkgName == null) {
            pkgName = "";
        }

        List<String> entryNames = new ArrayList<>(selected.size());
        long totalBytes = 0;
        // Put base entry first, then remaining splits
        entryNames.add(baseEntry.getName());
        totalBytes += Math.max(0L, baseEntry.getSize());
        for (ZipEntry e : selected) {
            if (!e.getName().equals(baseEntry.getName())) {
                entryNames.add(e.getName());
                totalBytes += Math.max(0L, e.getSize());
            }
        }

        boolean isUpdate = !pkgName.isEmpty() && isPackageInstalled(pm, pkgName);
        return new ParsedPackage(
                bundleFile,
                deleteStaged,
                tempBase,
                true,
                entryNames,
                pkgName,
                label,
                versionCode,
                versionName,
                icon,
                isUpdate,
                totalBytes);
    }

    private static List<ZipEntry> selectCompatibleEntries(
            List<ZipEntry> allApks, String jsonBaseApk, String jsonPkg) {
        Set<String> supportedAbis = new HashSet<>();
        for (String abi : Build.SUPPORTED_ABIS) {
            supportedAbis.add(abi.toLowerCase(Locale.US));
            supportedAbis.add(abi.toLowerCase(Locale.US).replace('-', '_'));
        }
        String primaryAbi = Build.SUPPORTED_ABIS.length > 0
                ? Build.SUPPORTED_ABIS[0].toLowerCase(Locale.US).replace('-', '_')
                : "arm64_v8a";

        List<ZipEntry> abiSplits = new ArrayList<>();
        List<ZipEntry> nonAbiSplits = new ArrayList<>();
        String[] knownAbis = {"arm64_v8a", "arm64-v8a", "armeabi_v7a", "armeabi-v7a", "armeabi", "x86_64", "x86"};

        for (ZipEntry e : allApks) {
            String baseName = new File(e.getName()).getName().toLowerCase(Locale.US);
            String matchedAbi = null;
            for (String abi : knownAbis) {
                if (baseName.contains("." + abi + ".") || baseName.contains("_" + abi + ".")
                        || baseName.contains("-" + abi + ".")) {
                    matchedAbi = abi.replace('-', '_');
                    break;
                }
            }
            if (matchedAbi != null) {
                if (supportedAbis.contains(matchedAbi)) {
                    abiSplits.add(e);
                }
            } else {
                nonAbiSplits.add(e);
            }
        }

        List<ZipEntry> result = new ArrayList<>(nonAbiSplits);
        // Prefer primary ABI (arm64_v8a) when multiple supported ABIs exist in bundle
        ZipEntry bestAbi = null;
        for (ZipEntry e : abiSplits) {
            String bn = new File(e.getName()).getName().toLowerCase(Locale.US).replace('-', '_');
            if (bn.contains(primaryAbi)) {
                bestAbi = e;
                break;
            }
        }
        if (bestAbi != null) {
            result.add(bestAbi);
        } else if (!abiSplits.isEmpty()) {
            result.add(abiSplits.get(0));
        }

        if (result.isEmpty()) {
            result.addAll(allApks);
        }
        return result;
    }

    private static ZipEntry findBaseEntry(List<ZipEntry> entries, String jsonBaseApk, String jsonPkg) {
        if (jsonBaseApk != null && !jsonBaseApk.isEmpty()) {
            for (ZipEntry e : entries) {
                if (e.getName().equals(jsonBaseApk) || new File(e.getName()).getName().equals(jsonBaseApk)) {
                    return e;
                }
            }
        }
        for (ZipEntry e : entries) {
            String bn = new File(e.getName()).getName().toLowerCase(Locale.US);
            if (bn.equals("base.apk") || bn.equals("base-master.apk") || bn.equals("base-master_2.apk")) {
                return e;
            }
        }
        if (jsonPkg != null && !jsonPkg.isEmpty()) {
            String pkgApk = jsonPkg.toLowerCase(Locale.US) + ".apk";
            for (ZipEntry e : entries) {
                if (new File(e.getName()).getName().toLowerCase(Locale.US).equals(pkgApk)) {
                    return e;
                }
            }
        }
        // Fallback: non-split largest APK
        ZipEntry best = null;
        for (ZipEntry e : entries) {
            String bn = new File(e.getName()).getName().toLowerCase(Locale.US);
            if (!bn.startsWith("split_") && !bn.startsWith("config.")) {
                if (best == null || e.getSize() > best.getSize()) {
                    best = e;
                }
            }
        }
        return best;
    }

    private static File extractSingleEntryToCache(Context context, ZipFile zip, ZipEntry entry) throws IOException {
        File cacheDir = new File(context.getCacheDir(), "base_preview");
        if (!cacheDir.exists()) {
            cacheDir.mkdirs();
        }
        File out = File.createTempFile("base_", ".apk", cacheDir);
        try (InputStream in = zip.getInputStream(entry);
             FileOutputStream fos = new FileOutputStream(out)) {
            byte[] buf = new byte[COPY_BUF_SIZE];
            int n;
            while ((n = in.read(buf)) > 0) {
                fos.write(buf, 0, n);
            }
            fos.flush();
        } catch (IOException e) {
            out.delete();
            throw e;
        }
        return out;
    }

    private static String readEntryUtf8(ZipFile zip, ZipEntry entry) throws IOException {
        try (InputStream in = zip.getInputStream(entry);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static boolean isPackageInstalled(PackageManager pm, String pkgName) {
        if (pkgName == null || pkgName.isEmpty()) return false;
        try {
            pm.getPackageInfo(pkgName, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private static String guessDisplayName(Context context, Uri uri) {
        if ("content".equalsIgnoreCase(uri.getScheme())) {
            try (Cursor c = context.getContentResolver().query(
                    uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    String name = c.getString(0);
                    if (name != null && !name.isEmpty()) {
                        return stripExtension(name);
                    }
                }
            } catch (Throwable ignored) {}
        }
        String last = uri.getLastPathSegment();
        return last != null ? stripExtension(last) : null;
    }

    private static String stripExtension(String name) {
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
