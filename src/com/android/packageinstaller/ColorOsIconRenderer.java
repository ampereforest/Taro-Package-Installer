package com.android.packageinstaller;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Loads an application icon (installed or uninstalled archive) and routes it through
 * ColorOS 17's live UXIcon pipeline so the preview matches active Flux / Normal icon style.
 */
public final class ColorOsIconRenderer {
    private static final String TAG = "TaroInstaller.Icon";

    private ColorOsIconRenderer() {}

    public static Drawable loadThemedIcon(Context context, PackageManager pm, ApplicationInfo appInfo) {
        if (appInfo == null) {
            return pm.getDefaultActivityIcon();
        }
        Drawable raw = null;
        try {
            // Try already-installed icon first only if we aren't loading from an archive path
            if (appInfo.sourceDir != null) {
                raw = appInfo.loadIcon(pm);
            }
        } catch (Throwable t) {
            Log.w(TAG, "appInfo.loadIcon failed: " + t.getMessage());
        }
        if (raw == null) {
            try {
                raw = pm.getApplicationIcon(appInfo);
            } catch (Throwable t) {
                Log.w(TAG, "pm.getApplicationIcon failed: " + t.getMessage());
            }
        }
        if (raw == null) {
            raw = pm.getDefaultActivityIcon();
        }
        return applyColorOsUxIcon(context, pm, raw);
    }

    public static Drawable applyColorOsUxIcon(Context context, PackageManager pm, Drawable src) {
        if (src == null) {
            return null;
        }
        // If ColorOS already wrapped it into a UXIcon / OplusAdaptiveIconDrawable, keep it as-is.
        String clsName = src.getClass().getName();
        if (clsName.contains("Oplus") || clsName.contains("UxIcon") || clsName.contains("UXIcon")) {
            return src;
        }

        // Path 1: UxIconPackageManagerExt.getUxIconDrawable(Drawable, boolean) via PackageManager.mPackageManagerExt
        try {
            Field extField = PackageManager.class.getDeclaredField("mPackageManagerExt");
            extField.setAccessible(true);
            Object pmExt = extField.get(pm);
            if (pmExt != null) {
                Method getUxExt = pmExt.getClass().getMethod("getUxIconPackageManagerExt");
                Object uxExt = getUxExt.invoke(pmExt);
                if (uxExt != null) {
                    Method m = uxExt.getClass().getMethod(
                            "getUxIconDrawable", Drawable.class, boolean.class);
                    Object result = m.invoke(uxExt, src, Boolean.FALSE);
                    if (result instanceof Drawable) {
                        return (Drawable) result;
                    }
                }
            }
        } catch (Throwable t) {
            Log.d(TAG, "Path1 UxIconPackageManagerExt skipped: " + t.getMessage());
        }

        // Path 2: OplusUXIconLoadHelper.getUxIconDrawable(Resources, IResourcesExt, Drawable, boolean)
        try {
            Class<?> helperCls = Class.forName("android.app.OplusUXIconLoadHelper");
            Class<?> iResExtCls = Class.forName("android.content.res.IResourcesExt");
            Method m = helperCls.getMethod(
                    "getUxIconDrawable", Resources.class, iResExtCls, Drawable.class, boolean.class);
            Resources res = context.getResources();
            Object resExt = null;
            try {
                Field f = Resources.class.getDeclaredField("mResourcesExt");
                f.setAccessible(true);
                resExt = f.get(res);
            } catch (Throwable ignored) {}
            Object result = m.invoke(null, res, resExt, src, Boolean.FALSE);
            if (result instanceof Drawable) {
                return (Drawable) result;
            }
        } catch (Throwable t) {
            Log.d(TAG, "Path2 OplusUXIconLoadHelper skipped: " + t.getMessage());
        }

        return src;
    }

    public static Drawable fromBitmap(Context context, PackageManager pm, Bitmap bmp) {
        if (bmp == null) return null;
        Drawable d = new BitmapDrawable(context.getResources(), bmp);
        return applyColorOsUxIcon(context, pm, d);
    }
}
