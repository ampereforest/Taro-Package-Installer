package com.android.packageinstaller;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.TextView;

/**
 * Lightweight COUI bottom-sheet handler for Android 15-17 UNARCHIVE_DIALOG / UNARCHIVE_ERROR_DIALOG.
 */
public class UnarchiveActivity extends Activity {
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
        findViewById(R.id.app_icon).setVisibility(View.GONE);
        ((TextView) findViewById(R.id.sheet_title)).setText(R.string.app_name);
        ((TextView) findViewById(R.id.sheet_subtitle)).setText(R.string.unarchive_prompt);
        findViewById(R.id.btn_secondary).setVisibility(View.GONE);
        findViewById(R.id.button_spacer).setVisibility(View.GONE);
        TextView btnPrimary = findViewById(R.id.btn_primary);
        btnPrimary.setText(R.string.btn_ok);

        final int baseBottomMargin = Math.round(14 * getResources().getDisplayMetrics().density);
        scrimRoot.setOnApplyWindowInsetsListener((v, insets) -> {
            int navBottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) sheetCard.getLayoutParams();
            lp.bottomMargin = baseBottomMargin + navBottom;
            sheetCard.setLayoutParams(lp);
            return insets;
        });

        scrimRoot.setOnClickListener(v -> finish());
        btnPrimary.setOnClickListener(v -> finish());
    }
}
