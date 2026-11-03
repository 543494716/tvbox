package com.github.tvbox.osc.ui.dialog;

import android.content.Context;
import android.graphics.Color;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.bean.SourceItem;
import com.github.tvbox.osc.ui.adapter.SourceListAdapter;
import com.github.tvbox.osc.util.SourceFetcher;
import com.github.tvbox.osc.util.SourceStore;
import com.github.tvbox.osc.util.SourceVerifier;
import com.owen.tvrecyclerview.widget.TvRecyclerView;

import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * 源订阅弹窗：分「点播源 / 直播源」展示清单。
 * - 刷新：联网抓取最新清单，随后自动校验并删除不可用源；
 * - 校验点播源：只校验点播源，不通的自动删除；
 * - 校验直播源：只校验直播源，不通或频道数不足({@link SourceVerifier#MIN_LIVE_CHANNELS})的自动删除。
 */
public class SourceListDialog extends BaseDialog {

    public interface OnListener {
        void onApplyVod(String url);

        void onApplyLive(String url);
    }

    private final TvRecyclerView listView;
    private final TextView tabVod;
    private final TextView tabLive;
    private final TextView btnRefresh;
    private final TextView btnVerifyVod;
    private final TextView btnVerifyLive;
    private final TextView btnRestore;
    private final TextView btnClose;
    private final TextView tvEmpty;
    private final TextView tvTip;
    private final SourceListAdapter adapter;

    private OnListener listener;
    private int currentType = SourceItem.TYPE_VOD;
    private boolean busy;

    public SourceListDialog(@NonNull @NotNull Context context) {
        super(context);
        setContentView(R.layout.dialog_source_list);
        listView = findViewById(R.id.sourceList);
        tabVod = findViewById(R.id.tabVod);
        tabLive = findViewById(R.id.tabLive);
        btnRefresh = findViewById(R.id.btnRefresh);
        btnVerifyVod = findViewById(R.id.btnVerifyVod);
        btnVerifyLive = findViewById(R.id.btnVerifyLive);
        btnRestore = findViewById(R.id.btnRestore);
        btnClose = findViewById(R.id.btnClose);
        tvEmpty = findViewById(R.id.tvEmpty);
        tvTip = findViewById(R.id.tvTip);

        adapter = new SourceListAdapter(item -> applySource(item));
        listView.setAdapter(adapter);

        tabVod.setOnClickListener(v -> switchType(SourceItem.TYPE_VOD));
        tabLive.setOnClickListener(v -> switchType(SourceItem.TYPE_LIVE));
        btnRefresh.setOnClickListener(v -> doRefresh());
        btnVerifyVod.setOnClickListener(v -> verifyType(SourceItem.TYPE_VOD));
        btnVerifyLive.setOnClickListener(v -> verifyType(SourceItem.TYPE_LIVE));
        btnRestore.setOnClickListener(v -> doRestore());
        btnClose.setOnClickListener(v -> dismiss());

        switchType(SourceItem.TYPE_VOD);
    }

    public void setOnListener(OnListener listener) {
        this.listener = listener;
    }

    private void switchType(int type) {
        currentType = type;
        updateTabs();
        reload();
    }

    private void updateTabs() {
        boolean vod = currentType == SourceItem.TYPE_VOD;
        int active = getContext().getResources().getColor(R.color.color_02F8E1);
        int normal = getContext().getResources().getColor(R.color.dialog_text_primary);
        tabVod.setTextColor(vod ? active : normal);
        tabLive.setTextColor(vod ? normal : active);
    }

    private void reload() {
        List<SourceItem> data = SourceStore.getByType(currentType);
        adapter.setData(data);
        tvEmpty.setVisibility(data.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void applySource(SourceItem item) {
        String url = SourceStore.toAsciiUrl(item.getUrl());
        if (listener != null) {
            if (item.isLive()) {
                listener.onApplyLive(url);
            } else {
                listener.onApplyVod(url);
            }
        }
        dismiss();
    }

    /**
     * 刷新：抓取最新清单后校验全部源并删除不可用项。
     */
    private void doRefresh() {
        if (busy) {
            return;
        }
        busy = true;
        setRefreshText("更新中…");
        tvTip.setText("正在抓取各来源的最新清单…");
        SourceFetcher.refresh((ok, message, added) -> {
            if (!ok) {
                busy = false;
                setRefreshText("刷新");
                tvTip.setText(message);
                Toast.makeText(getContext(), message, Toast.LENGTH_SHORT).show();
                return;
            }
            startVerify(null, message);
        });
    }

    /**
     * 校验指定类型的源；type 为 null 表示校验全部（点播+直播）。
     */
    private void verifyType(Integer type) {
        if (busy) {
            return;
        }
        if (type == null) {
            startVerify(null, "");
            return;
        }
        List<SourceItem> targets = SourceStore.getByType(type);
        if (targets.isEmpty()) {
            String tip = type == SourceItem.TYPE_LIVE ? "直播源清单为空" : "点播源清单为空";
            tvTip.setText(tip);
            Toast.makeText(getContext(), tip, Toast.LENGTH_SHORT).show();
            return;
        }
        startVerify(type, "");
    }

    private void startVerify(final Integer type, String prefix) {
        busy = true;
        setRefreshText("校验中…");
        List<SourceItem> targets = type == null ? SourceStore.getAll() : SourceStore.getByType(type);
        final boolean vodOnly = type != null && type == SourceItem.TYPE_VOD;
        final boolean liveOnly = type != null && type == SourceItem.TYPE_LIVE;
        String scope = vodOnly ? "点播源" : (liveOnly ? "直播源" : "全部源");
        tvTip.setText(prefix.isEmpty() ? ("开始校验" + scope + "…") : (prefix + "，开始校验…"));
        SourceVerifier.verify(targets, new SourceVerifier.Callback() {
            @Override
            public void onProgress(int checked, int total) {
                tvTip.setText("正在校验 " + checked + "/" + total + " …");
            }

            @Override
            public void onFinish(SourceVerifier.Result result) {
                if (result.hasBad()) {
                    //不通的源自动删除；直播源频道数不足的同样删除
                    SourceStore.removeAll(result.badUrls);
                }
                busy = false;
                setRefreshText("刷新");
                reload();
                String msg = buildMessage(vodOnly, liveOnly, result);
                tvTip.setText(msg);
                Toast.makeText(getContext(), msg, Toast.LENGTH_LONG).show();
            }
        });
    }

    private String buildMessage(boolean vodOnly, boolean liveOnly, SourceVerifier.Result result) {
        String scope = vodOnly ? "点播源" : (liveOnly ? "直播源" : "全部源");
        if (result.total == 0) {
            return scope + "为空，无需校验";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(scope).append("校验完成：可用 ").append(result.available).append('/').append(result.total);
        int bad = result.badUrls.size();
        if (bad == 0) {
            return sb.toString();
        }
        sb.append("，已删除 ").append(bad).append(" 条");
        if (liveOnly && result.tooFewChannels > 0 && result.unreachable > 0) {
            sb.append("（不通 ").append(result.unreachable)
                    .append(" / 频道不足 ").append(result.tooFewChannels).append("）");
        } else if (result.tooFewChannels > 0) {
            sb.append("（均为频道数不足 ").append(SourceVerifier.MIN_LIVE_CHANNELS).append(" 个）");
        }
        return sb.toString();
    }

    /**
     * 恢复被校验删除的源。
     */
    private void doRestore() {
        if (busy) {
            return;
        }
        SourceStore.clearRemoved();
        reload();
        tvTip.setText("已恢复被删除的源");
        Toast.makeText(getContext(), "已恢复被删除的源", Toast.LENGTH_SHORT).show();
    }

    private void setRefreshText(String text) {
        btnRefresh.setText(text);
        int color = busy
                ? Color.parseColor("#80FFFFFF")
                : getContext().getResources().getColor(R.color.color_02F8E1);
        btnRefresh.setTextColor(color);
    }
}
