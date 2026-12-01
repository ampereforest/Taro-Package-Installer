package com.android.packageinstaller;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.lang.reflect.Method;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Primary ColorOS 17 COUI bottom-sheet installer activity.
 * Supports single APKs, split bundles (.apkm/.apks/.xapk/.aspk/.zip), "Open as > Documents",
 * and system CONFIRM_INSTALL / CONFIRM_PRE_APPROVAL intents.
 */
public class InstallStart extends Activity {
    private static final String TAG = "TaroInstaller.UI";
    private static final int COUI_HAPTIC_SWITCH = 302;
    private static final String ACTION_COMMIT_PREFIX = "com.android.packageinstaller.TARO_COMMIT_";

    private View mSheetCard;
    private ImageView mAppIcon;
    private TextView mTitleView;
    private TextView mSubtitleView;
    private ProgressBar mProgressBar;
    private View mButtonRow;
    private TextView mBtnSecondary;
    private TextView mBtnPrimary;
    private View mButtonSpacer;

    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();

    private PackageArchiveParser.ParsedPackage mParsedPkg;
    private boolean mInstalling = false;
    private boolean mFinishedState = false;
    private boolean mConfirmMode = false;
    private int mConfirmSessionId = -1;
    private String mResultAction;
    private BroadcastReceiver mResultReceiver;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Window w = getWindow();
        if (w != null) {
            w.setDecorFitsSystemWindows(false);
        }
        setContentView(R.layout.activity_installer_sheet);

        View scrimRoot = findViewById(R.id.scrim_root);
        mSheetCard = findViewById(R.id.sheet_card);
        mAppIcon = findViewById(R.id.app_icon);
        mTitleView = findViewById(R.id.sheet_title);
        mSubtitleView = findViewById(R.id.sheet_subtitle);
        mProgressBar = findViewById(R.id.install_progress);
        mButtonRow = findViewById(R.id.button_row);
        mBtnSecondary = findViewById(R.id.btn_secondary);
        mBtnPrimary = findViewById(R.id.btn_primary);
        mButtonSpacer = findViewById(R.id.button_spacer);

        final int baseBottomMargin = dp(14);
        scrimRoot.setOnApplyWindowInsetsListener((v, insets) -> {
            int navBottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) mSheetCard.getLayoutParams();
            lp.bottomMargin = baseBottomMargin + navBottom;
            mSheetCard.setLayoutParams(lp);
            return insets;
        });

        scrimRoot.setOnClickListener(v -> {
            if (!mInstalling) {
                cancelAndFinish();
            }
        });

        animateSheetEntrance();
        handleIncomingIntent(getIntent());
    }

    private void animateSheetEntrance() {
        mSheetCard.setTranslationY(dp(64));
        mSheetCard.setAlpha(0f);
        mSheetCard.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(220)
                .setInterpolator(new DecelerateInterpolator(2.0f))
                .start();
    }

    private void handleIncomingIntent(Intent intent) {
        if (intent == null) {
            finish();
            return;
        }
        String action = intent.getAction();
        if ("android.content.pm.action.CONFIRM_INSTALL".equals(action)
                || "android.content.pm.action.CONFIRM_PRE_APPROVAL".equals(action)) {
            handleConfirmSessionIntent(intent);
            return;
        }

        Uri uri = intent.getData();
        if (uri == null && intent.getClipData() != null && intent.getClipData().getItemCount() > 0) {
            uri = intent.getClipData().getItemAt(0).getUri();
        }
        if (uri == null) {
            showErrorState(getString(R.string.app_name), getString(R.string.parse_failed_prompt));
            return;
        }

        showLoadingState();
        final Uri targetUri = uri;
        mExecutor.execute(() -> {
            try {
                PackageArchiveParser.ParsedPackage parsed = PackageArchiveParser.parseUri(this, targetUri);
                mMainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) {
                        parsed.cleanup();
                        return;
                    }
                    mParsedPkg = parsed;
                    showConfirmationState(parsed);
                });
            } catch (Throwable t) {
                Log.e(TAG, "Failed to parse URI " + targetUri, t);
                mMainHandler.post(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        showErrorState(getString(R.string.app_name), getString(R.string.parse_failed_prompt));
                    }
                });
            }
        });
    }

    private void handleConfirmSessionIntent(Intent intent) {
        mConfirmMode = true;
        mConfirmSessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1);
        PackageInstaller pi = getPackageManager().getPackageInstaller();
        PackageInstaller.SessionInfo info = mConfirmSessionId != -1 ? pi.getSessionInfo(mConfirmSessionId) : null;

        String pkgName = info != null ? info.getAppPackageName() : null;
        CharSequence labelCs = info != null ? info.getAppLabel() : null;
        String label = (labelCs != null && labelCs.length() > 0)
                ? labelCs.toString()
                : (pkgName != null ? pkgName : getString(R.string.app_name));

        Drawable icon = null;
        Bitmap bmp = info != null ? info.getAppIcon() : null;
        if (bmp != null) {
            icon = ColorOsIconRenderer.fromBitmap(this, getPackageManager(), bmp);
        } else if (pkgName != null) {
            try {
                icon = ColorOsIconRenderer.loadThemedIcon(
                        this, getPackageManager(), getPackageManager().getApplicationInfo(pkgName, 0));
            } catch (Throwable ignored) {}
        }
        if (icon == null) {
            icon = getPackageManager().getDefaultActivityIcon();
        }

        boolean isUpdate = false;
        if (pkgName != null) {
            try {
                getPackageManager().getPackageInfo(pkgName, 0);
                isUpdate = true;
            } catch (PackageManager.NameNotFoundException ignored) {}
        }

        mAppIcon.setVisibility(View.VISIBLE);
        mAppIcon.setImageDrawable(icon);
        mTitleView.setText(label);
        mSubtitleView.setText(isUpdate ? R.string.update_prompt : R.string.install_prompt);
        mProgressBar.setVisibility(View.GONE);
        mButtonRow.setVisibility(View.VISIBLE);
        mBtnSecondary.setVisibility(View.VISIBLE);
        mButtonSpacer.setVisibility(View.VISIBLE);
        mBtnPrimary.setVisibility(View.VISIBLE);
        mBtnSecondary.setText(R.string.btn_cancel);
        mBtnPrimary.setText(isUpdate ? R.string.btn_update : R.string.btn_install);

        mBtnSecondary.setOnClickListener(v -> {
            v.performHapticFeedback(COUI_HAPTIC_SWITCH);
            setSessionApproval(mConfirmSessionId, false);
            finish();
        });
        mBtnPrimary.setOnClickListener(v -> {
            v.performHapticFeedback(COUI_HAPTIC_SWITCH);
            setSessionApproval(mConfirmSessionId, true);
            finish();
        });
    }

    private void setSessionApproval(int sessionId, boolean accepted) {
        if (sessionId == -1) return;
        try {
            PackageInstaller pi = getPackageManager().getPackageInstaller();
            Method m = PackageInstaller.class.getMethod("setPermissionsResult", int.class, boolean.class);
            m.invoke(pi, sessionId, accepted);
        } catch (Throwable t) {
            Log.e(TAG, "setPermissionsResult failed: " + t.getMessage());
        }
    }

    private void showLoadingState() {
        mAppIcon.setVisibility(View.GONE);
        mTitleView.setText(R.string.app_name);
        mSubtitleView.setText(R.string.parsing_prompt);
        mProgressBar.setVisibility(View.VISIBLE);
        mProgressBar.setIndeterminate(true);
        mButtonRow.setVisibility(View.GONE);
    }

    private void showConfirmationState(PackageArchiveParser.ParsedPackage pkg) {
        mAppIcon.setVisibility(View.VISIBLE);
        mAppIcon.setImageDrawable(pkg.icon);
        mTitleView.setText(pkg.appLabel);
        mSubtitleView.setText(pkg.isUpdate ? R.string.update_prompt : R.string.install_prompt);
        mProgressBar.setVisibility(View.GONE);

        mButtonRow.setVisibility(View.VISIBLE);
        mBtnSecondary.setVisibility(View.VISIBLE);
        mButtonSpacer.setVisibility(View.VISIBLE);
        mBtnPrimary.setVisibility(View.VISIBLE);
        mBtnSecondary.setText(R.string.btn_cancel);
        mBtnPrimary.setText(pkg.isUpdate ? R.string.btn_update : R.string.btn_install);

        mBtnSecondary.setOnClickListener(v -> {
            v.performHapticFeedback(COUI_HAPTIC_SWITCH);
            cancelAndFinish();
        });
        mBtnPrimary.setOnClickListener(v -> {
            v.performHapticFeedback(COUI_HAPTIC_SWITCH);
            beginInstallation(pkg);
        });
    }

    private void beginInstallation(PackageArchiveParser.ParsedPackage pkg) {
        if (mInstalling) return;
        mInstalling = true;
        mSubtitleView.setText(R.string.installing_prompt);
        mProgressBar.setVisibility(View.VISIBLE);
        mProgressBar.setIndeterminate(false);
        mProgressBar.setProgress(5);
        mButtonRow.setVisibility(View.GONE);

        mResultAction = ACTION_COMMIT_PREFIX + System.identityHashCode(this) + "_" + System.nanoTime();
        mResultReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent intent) {
                handleInstallStatusBroadcast(intent);
            }
        };
        registerReceiver(mResultReceiver, new IntentFilter(mResultAction), Context.RECEIVER_NOT_EXPORTED);

        final int reqCode = (int) (System.nanoTime() & 0x7fffffff);
        mExecutor.execute(() -> {
            try {
                SplitSessionInstaller.installPackage(
                        this,
                        pkg,
                        mResultAction,
                        reqCode,
                        pct -> mMainHandler.post(() -> {
                            if (!isFinishing() && !isDestroyed()) {
                                mProgressBar.setProgress(pct);
                            }
                        }));
            } catch (Throwable t) {
                Log.e(TAG, "Install error", t);
                mMainHandler.post(() -> showInstallFinished(false, t.getMessage()));
            }
        });
    }

    private void handleInstallStatusBroadcast(Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(confirm);
            }
            return;
        }
        String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        if (status == PackageInstaller.STATUS_SUCCESS) {
            mProgressBar.setProgress(100);
            showInstallFinished(true, null);
        } else {
            showInstallFinished(false, humanizeError(status, msg));
        }
    }

    private void showInstallFinished(boolean success, String detail) {
        mInstalling = false;
        mFinishedState = true;
        unregisterResultReceiver();
        mProgressBar.setVisibility(View.GONE);
        mButtonRow.setVisibility(View.VISIBLE);

        if (success) {
            boolean wasUpdate = mParsedPkg != null && mParsedPkg.isUpdate;
            mSubtitleView.setText(wasUpdate ? R.string.update_done_prompt : R.string.install_done_prompt);

            Intent launchIntent = (mParsedPkg != null && !mParsedPkg.packageName.isEmpty())
                    ? getPackageManager().getLaunchIntentForPackage(mParsedPkg.packageName)
                    : null;

            mBtnSecondary.setVisibility(View.VISIBLE);
            mBtnSecondary.setText(R.string.btn_done);
            mBtnSecondary.setOnClickListener(v -> {
                v.performHapticFeedback(COUI_HAPTIC_SWITCH);
                finish();
            });

            if (launchIntent != null) {
                mButtonSpacer.setVisibility(View.VISIBLE);
                mBtnPrimary.setVisibility(View.VISIBLE);
                mBtnPrimary.setText(R.string.btn_open);
                mBtnPrimary.setOnClickListener(v -> {
                    v.performHapticFeedback(COUI_HAPTIC_SWITCH);
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    try {
                        startActivity(launchIntent);
                    } catch (Throwable ignored) {}
                    finish();
                });
            } else {
                mButtonSpacer.setVisibility(View.GONE);
                mBtnPrimary.setVisibility(View.GONE);
            }
        } else {
            String errText = (detail != null && !detail.isEmpty())
                    ? getString(R.string.install_failed_generic) + " (" + detail + ")"
                    : getString(R.string.install_failed_generic);
            mSubtitleView.setText(errText);
            mBtnSecondary.setVisibility(View.GONE);
            mButtonSpacer.setVisibility(View.GONE);
            mBtnPrimary.setVisibility(View.VISIBLE);
            mBtnPrimary.setText(R.string.btn_ok);
            mBtnPrimary.setOnClickListener(v -> {
                v.performHapticFeedback(COUI_HAPTIC_SWITCH);
                finish();
            });
        }
    }

    private void showErrorState(String title, String message) {
        mInstalling = false;
        mFinishedState = true;
        mAppIcon.setVisibility(View.GONE);
        mTitleView.setText(title);
        mSubtitleView.setText(message);
        mProgressBar.setVisibility(View.GONE);
        mButtonRow.setVisibility(View.VISIBLE);
        mBtnSecondary.setVisibility(View.GONE);
        mButtonSpacer.setVisibility(View.GONE);
        mBtnPrimary.setVisibility(View.VISIBLE);
        mBtnPrimary.setText(R.string.btn_ok);
        mBtnPrimary.setOnClickListener(v -> {
            v.performHapticFeedback(COUI_HAPTIC_SWITCH);
            finish();
        });
    }

    private String humanizeError(int status, String rawMsg) {
        switch (status) {
            case PackageInstaller.STATUS_FAILURE_CONFLICT:
                return "incompatible signature";
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE:
                return "incompatible with device";
            case PackageInstaller.STATUS_FAILURE_INVALID:
                return "invalid package";
            case PackageInstaller.STATUS_FAILURE_STORAGE:
                return "insufficient storage";
            case PackageInstaller.STATUS_FAILURE_BLOCKED:
                return "blocked";
            case PackageInstaller.STATUS_FAILURE_ABORTED:
                return "cancelled";
            default:
                if (rawMsg != null && rawMsg.length() > 64) {
                    return rawMsg.substring(0, 64);
                }
                return rawMsg;
        }
    }

    private void cancelAndFinish() {
        if (mConfirmMode && mConfirmSessionId != -1) {
            setSessionApproval(mConfirmSessionId, false);
        }
        finish();
    }

    @Override
    public void onBackPressed() {
        if (!mInstalling) {
            cancelAndFinish();
        }
    }

    private void unregisterResultReceiver() {
        if (mResultReceiver != null) {
            try {
                unregisterReceiver(mResultReceiver);
            } catch (Throwable ignored) {}
            mResultReceiver = null;
        }
    }

    @Override
    protected void onDestroy() {
        unregisterResultReceiver();
        mExecutor.shutdownNow();
        if (mParsedPkg != null) {
            mParsedPkg.cleanup();
            mParsedPkg = null;
        }
        super.onDestroy();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
