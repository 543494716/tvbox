package com.github.tvbox.osc.ui.dialog;

import android.content.Context;
import android.content.DialogInterface;
import android.view.View;
import android.widget.TextView;

import androidx.annotation.NonNull;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.bean.DramaGroupItem;
import com.github.tvbox.osc.ui.adapter.EpisodeRowAdapter;
import com.github.tvbox.osc.util.download.DownloadStore;
import com.owen.tvrecyclerview.widget.TvRecyclerView;
import com.owen.tvrecyclerview.widget.V7LinearLayoutManager;

import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/**
 * 某部剧的"集列表"弹窗：只列已缓存/已下载的集；下载中的集在集名下方显示进度条并实时刷新；点某一集直接播放。
 */
public class EpisodePickDialog extends BaseDialog {

    public interface OnPick {
        void onPick(DramaGroupItem.EpisodeItem ep);
    }

    private final List<DramaGroupItem.EpisodeItem> data = new ArrayList<>();
    private final OnPick listener;
    private EpisodeRowAdapter adapter;
    private DownloadStore.OnChangedListener storeListener;

    public EpisodePickDialog(@NonNull @NotNull Context context, String title,
                             List<DramaGroupItem.EpisodeItem> eps, OnPick l) {
        super(context, R.style.CustomDialogStyleDim);
        if (eps != null) {
            data.addAll(eps);
        }
        this.listener = l;
        setCanceledOnTouchOutside(true);
        setCancelable(true);
        setContentView(R.layout.dialog_episode_pick);
        try {
            android.util.DisplayMetrics dm = getContext().getResources().getDisplayMetrics();
            int w = (int) (dm.widthPixels * 0.92f);
            getWindow().setLayout(w, android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        } catch (Throwable ignored) {
        }
        init(title);
    }

    private void init(String title) {
        TextView tvTitle = findViewById(R.id.tvEpTitle);
        if (tvTitle != null) {
            tvTitle.setText(title == null ? "" : title);
        }
        TvRecyclerView list = findViewById(R.id.rclEpisodes);
        TextView empty = findViewById(R.id.tvEpEmpty);
        adapter = new EpisodeRowAdapter();
        list.setLayoutManager(new V7LinearLayoutManager(getContext(), 1, false));
        list.setAdapter(adapter);
        adapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter a, View v, int pos) {
                if (pos >= 0 && pos < data.size()) {
                    if (listener != null) {
                        listener.onPick(data.get(pos));
                    }
                    dismiss();
                }
            }
        });
        adapter.setNewData(data);
        if (empty != null) {
            empty.setVisibility(data.isEmpty() ? View.VISIBLE : View.GONE);
        }
        View cancel = findViewById(R.id.btnEpCancel);
        if (cancel != null) {
            cancel.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dismiss();
                }
            });
        }
        //下载进度变化时刷新列表(集名下的进度条实时走)
        storeListener = new DownloadStore.OnChangedListener() {
            @Override
            public void onDownloadTasksChanged() {
                if (adapter != null) {
                    adapter.notifyDataSetChanged();
                }
            }
        };
        DownloadStore.get().addListener(storeListener);
        setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface dialog) {
                if (storeListener != null) {
                    DownloadStore.get().removeListener(storeListener);
                    storeListener = null;
                }
            }
        });
    }
}
