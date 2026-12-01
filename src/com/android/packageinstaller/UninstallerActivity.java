package com.android.packageinstaller;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

/**
 * Native ColorOS 17 COUI bottom-sheet uninstaller activity for DELETE / UNINSTALL_PACKAGE intents.
 */
public class UninstallerActivity extends Activity {
    private static final int COUI_HAPTIC_SWITCH = 302;
    private static final String ACTION_UNINSTALL_PREFIX = "com.android.packageinstaller.TARO_UNINSTALL_";

    private boolean mUninstalling = false;
    private BroadcastReceiver mReceiver;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Window w = getWindow();
        if (w != null) {
            w.setDecorFitsSystemWindows(false);
        }
        setContentView(R.layout.activity_installer_sheet);

        View scrimRoot = findViewById(R.id.scrim_root);
        View sheetCard = findViewById(R.id.sheet_card);
        ImageView appIcon = findViewById(R.id.app_icon);
        TextView titleView = findViewById(R.id.sheet_title);
        TextView subtitleView = findViewById(R.id.sheet_subtitle);
        ProgressBar progressBar = findViewById(R.id.install_progress);
        View buttonRow = findViewById(R.id.button_row);
        TextView btnSecondary = findViewById(R.id.btn_secondary);
        TextView btnPrimary = findViewById(R.id.btn_primary);

        final int baseBottomMargin = dp(14);
        scrimRoot.setOnApplyWindowInsetsListener((v, insets) -> {
            int navBottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) sheetCard.getLayoutParams();
            lp.bottomMargin = baseBottomMargin + navBottom;
            sheetCard.setLayoutParams(lp);
            return insets;
        });

        sheetCard.setTranslationY(dp(64));
        sheetCard.setAlpha(0f);
        sheetCard.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(220)
                .setInterpolator(new DecelerateInterpolator(2.0f))
                .start();

        Uri data = getIntent() != null ? getIntent().getData() : null;
        String pkgName = data != null ? data.getSchemeSpecificPart() : null;
        if (pkgName == null || pkgName.isEmpty()) {
            finish();
            return;
        }

        PackageManager pm = getPackageManager();
        ApplicationInfo ai;
        try {
            ai = pm.getApplicationInfo(pkgName, 0);
        } catch (PackageManager.NameNotFoundException e) {
            finish();
            return;
        }

        CharSequence labelCs = ai.loadLabel(pm);
        String label = labelCs != null ? labelCs.toString() : pkgName;
        Drawable icon = ColorOsIconRenderer.loadThemedIcon(this, pm, ai);

        appIcon.setImageDrawable(icon);
        titleView.setText(label);
        subtitleView.setText(R.string.uninstall_prompt);
        progressBar.setVisibility(View.GONE);
        btnSecondary.setText(R.string.btn_cancel);
        btnPrimary.setText(R.string.btn_uninstall);
        btnPrimary.setTextColor(getColor(R.color.coui_danger_text));

        scrimRoot.setOnClickListener(v -> {
            if (!mUninstalling) finish();
        });
        btnSecondary.setOnClickListener(v -> {
            v.performHapticFeedback(COUI_HAPTIC_SWITCH);
            finish();
        });
        btnPrimary.setOnClickListener(v -> {
            v.performHapticFeedback(COUI_HAPTIC_SWITCH);
            mUninstalling = true;
            subtitleView.setText(R.string.uninstalling_prompt);
            progressBar.setVisibility(View.VISIBLE);
            progressBar.setIndeterminate(true);
            buttonRow.setVisibility(View.GONE);

            String action = ACTION_UNINSTALL_PREFIX + System.nanoTime();
            mReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    finish();
                }
            };
            registerReceiver(mReceiver, new IntentFilter(action), Context.RECEIVER_NOT_EXPORTED);
            Intent cb = new Intent(action).setPackage(getPackageName());
            PendingIntent pi = PendingIntent.getBroadcast(
                    this,
                    (int) (System.nanoTime() & 0x7fffffff),
                    cb,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
            pm.getPackageInstaller().uninstall(pkgName, pi.getIntentSender());
        });
    }

    @Override
    protected void onDestroy() {
        if (mReceiver != null) {
            try {
                unregisterReceiver(mReceiver);
            } catch (Throwable ignored) {}
            mReceiver = null;
        }
        super.onDestroy();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
