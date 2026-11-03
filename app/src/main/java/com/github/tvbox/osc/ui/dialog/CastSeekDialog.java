package com.github.tvbox.osc.ui.dialog;

import android.content.Context;
import android.text.TextUtils;
import android.view.View;
import android.widget.EditText;
import android.widget.Toast;

import androidx.annotation.NonNull;

import com.github.tvbox.osc.R;

import org.jetbrains.annotations.NotNull;

/**
 * 投屏"跳转到指定时间"输入框。
 *
 * <p>支持三种写法：{@code 12:34}（分:秒）、{@code 1:02:03}（时:分:秒）、{@code 754}（秒）。
 */
public class CastSeekDialog extends BaseDialog {

    public interface OnSeekListener {
        /** @param positionMs 目标位置(毫秒) */
        void onSeek(long positionMs);
    }

    private final EditText input;
    private OnSeekListener listener;

    public CastSeekDialog(@NonNull @NotNull Context context) {
        super(context, R.style.CustomDialogStyleDim);
        setContentView(R.layout.dialog_cast_seek);
        input = findViewById(R.id.castSeekInput);
        findViewById(R.id.castSeekSubmit).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                long position = parseTime(input == null ? "" : input.getText().toString());
                if (position < 0) {
                    Toast.makeText(getContext(), "时间格式不对：可写 12:34、1:02:03 或 754（秒）",
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                if (listener != null) listener.onSeek(position);
                dismiss();
            }
        });
        findViewById(R.id.castSeekCancel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismiss();
            }
        });
    }

    public void setOnSeekListener(OnSeekListener listener) {
        this.listener = listener;
    }

    /**
     * 解析输入的时间
     *
     * @return 毫秒；格式不对返回 -1
     */
    private long parseTime(String text) {
        if (TextUtils.isEmpty(text)) return -1;
        String value = text.trim().replace("：", ":").replace("秒", "").replace("s", "").replace("S", "");
        if (TextUtils.isEmpty(value)) return -1;
        try {
            String[] parts = value.split(":");
            long totalSeconds = 0;
            for (String part : parts) {
                if (TextUtils.isEmpty(part.trim())) return -1;
                double number = Double.parseDouble(part.trim());
                if (number < 0) return -1;
                totalSeconds = totalSeconds * 60 + (long) number;
            }
            return totalSeconds <= 0 ? -1 : totalSeconds * 1000L;
        } catch (Throwable th) {
            return -1;
        }
    }
}
