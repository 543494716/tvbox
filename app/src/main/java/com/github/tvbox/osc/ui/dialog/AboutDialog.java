package com.github.tvbox.osc.ui.dialog;

import android.content.Context;
import android.widget.TextView;

import androidx.annotation.NonNull;

import com.github.tvbox.osc.R;

import org.jetbrains.annotations.NotNull;

public class AboutDialog extends BaseDialog {

    public AboutDialog(@NonNull @NotNull Context context) {
        super(context);
        setContentView(R.layout.dialog_about);
        showVersion();
    }

    /**
     * 只显示版本号
     */
    private void showVersion() {
        try {
            TextView tv = findViewById(R.id.tvAboutVersion);
            if (tv == null) {
                return;
            }
            tv.setText("版本 v" + com.github.tvbox.osc.BuildConfig.VERSION_NAME
                    + " (Build " + com.github.tvbox.osc.BuildConfig.VERSION_CODE + ")");
        } catch (Throwable ignored) {
        }
    }
}
