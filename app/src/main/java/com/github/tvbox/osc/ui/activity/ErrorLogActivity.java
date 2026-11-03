package com.github.tvbox.osc.ui.activity;

import android.text.TextUtils;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.util.ErrorLogger;
import com.github.tvbox.osc.util.FastClickCheckUtil;

/**
 * 错误日志查看页：集中展示
 * 访问失败、播放失败、下载失败等记录。
 */
public class ErrorLogActivity extends BaseActivity {

    private TextView tvCount;
    private TextView tvContent;

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_error_log;
    }

    @Override
    protected void init() {
        tvCount = findViewById(R.id.tvErrorLogCount);
        tvContent = findViewById(R.id.tvErrorLogContent);
        findViewById(R.id.btnErrorLogRefresh).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                render();
            }
        });
        findViewById(R.id.btnErrorLogClear).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                ErrorLogger.clear();
                render();
                Toast.makeText(mContext, "错误日志已清空", Toast.LENGTH_SHORT).show();
            }
        });
        findViewById(R.id.btnErrorLogBack).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                finish();
            }
        });
        render();
    }

    private void render() {
        if (tvCount != null) {
            tvCount.setText("共 " + ErrorLogger.size() + " 条");
        }
        if (tvContent == null) {
            return;
        }
        String text = ErrorLogger.dump();
        tvContent.setText(TextUtils.isEmpty(text) ? "暂无错误记录" : text);
    }

    @Override
    protected void onResume() {
        super.onResume();
        render();
    }
}
