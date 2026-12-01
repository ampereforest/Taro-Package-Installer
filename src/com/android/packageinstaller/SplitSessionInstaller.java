package com.android.packageinstaller;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Zero-rebuild, signature-preserving streaming PackageInstaller session engine.
 * Streams raw untouched APK bytes (standalone or multi-split bundle) directly into
 * PackageInstaller.Session.openWrite(...) and commits atomically.
 */
public final class SplitSessionInstaller {
    private static final String TAG = "TaroInstaller.Engine";
    private static final int BUF_SIZE = 256 * 1024;

    public interface ProgressCallback {
        void onProgress(int percent);
    }

    private SplitSessionInstaller() {}

    public static int installPackage(
            Context context,
            PackageArchiveParser.ParsedPackage pkg,
            String resultAction,
            int requestCode,
            ProgressCallback callback) throws IOException {
        PackageInstaller pi = context.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        if (pkg.packageName != null && !pkg.packageName.isEmpty()) {
            params.setAppPackageName(pkg.packageName);
        }
        if (pkg.totalBytes > 0) {
            params.setSize(pkg.totalBytes);
        }
        params.setInstallReason(PackageManager.INSTALL_REASON_USER);
        if (Build.VERSION.SDK_INT >= 31) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        }

        int sessionId = pi.createSession(params);
        PackageInstaller.Session session = null;
        try {
            session = pi.openSession(sessionId);
            long total = Math.max(1L, pkg.totalBytes);
            long written = 0L;

            if (!pkg.isBundle) {
                try (InputStream in = new FileInputStream(pkg.stagedFile);
                     OutputStream out = session.openWrite("base.apk", 0, pkg.stagedFile.length())) {
                    written = streamBytes(in, out, written, total, callback);
                    session.fsync(out);
                }
            } else {
                try (ZipFile zip = new ZipFile(pkg.stagedFile)) {
                    int idx = 0;
                    for (String entryName : pkg.bundleApkEntries) {
                        ZipEntry entry = zip.getEntry(entryName);
                        if (entry == null) {
                            throw new IOException("Missing split entry: " + entryName);
                        }
                        String safeName = sanitizeSplitName(entryName, idx++);
                        long sizeBytes = entry.getSize() >= 0 ? entry.getSize() : -1L;
                        try (InputStream in = zip.getInputStream(entry);
                             OutputStream out = session.openWrite(safeName, 0, sizeBytes)) {
                            written = streamBytes(in, out, written, total, callback);
                            session.fsync(out);
                        }
                    }
                }
            }

            if (callback != null) {
                callback.onProgress(92);
            }

            Intent statusIntent = new Intent(resultAction);
            statusIntent.setPackage(context.getPackageName());
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE;
            PendingIntent piCallback = PendingIntent.getBroadcast(context, requestCode, statusIntent, flags);
            session.commit(piCallback.getIntentSender());
            session.close();
            session = null;
            return sessionId;
        } catch (IOException | RuntimeException e) {
            if (session != null) {
                try {
                    session.abandon();
                } catch (Throwable ignored) {}
                try {
                    session.close();
                } catch (Throwable ignored) {}
            } else {
                try {
                    pi.abandonSession(sessionId);
                } catch (Throwable ignored) {}
            }
            Log.e(TAG, "Install session failed: " + e.getMessage(), e);
            throw e;
        }
    }

    private static long streamBytes(
            InputStream in, OutputStream out, long writtenSoFar, long totalBytes, ProgressCallback cb)
            throws IOException {
        byte[] buf = new byte[BUF_SIZE];
        int lastPct = -1;
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            writtenSoFar += n;
            if (cb != null) {
                int pct = (int) Math.min(90L, (writtenSoFar * 90L) / totalBytes);
                if (pct != lastPct) {
                    lastPct = pct;
                    cb.onProgress(pct);
                }
            }
        }
        return writtenSoFar;
    }

    private static String sanitizeSplitName(String entryName, int idx) {
        String base = new File(entryName).getName();
        String cleaned = base.replaceAll("[^A-Za-z0-9._-]", "_");
        if (cleaned.isEmpty()) {
            cleaned = "split_" + idx + ".apk";
        }
        return cleaned;
    }
}
