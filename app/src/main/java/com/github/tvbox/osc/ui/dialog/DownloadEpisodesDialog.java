package com.github.tvbox.osc.ui.dialog;

import android.content.Context;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.ui.adapter.DownloadEpisodeAdapter;
import com.github.tvbox.osc.util.FastClickCheckUtil;
import com.github.tvbox.osc.util.ScreenModeHelper;
import com.github.tvbox.osc.util.download.DownloadStore;
import com.owen.tvrecyclerview.widget.TvRecyclerView;
import com.owen.tvrecyclerview.widget.V7GridLayoutManager;

import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/**
 * 下载剧集选择弹窗：多选要下载哪几集。
 */
public class DownloadEpisodesDialog extends BaseDialog {

    public interface OnDownloadConfirmListener {
        void onConfirm(String playFlag, ArrayList<VodInfo.VodSeries> episodes);
    }

    private final VodInfo vodInfo;
    private final OnDownloadConfirmListener listener;
    private final List<VodInfo.VodSeries> seriesList = new ArrayList<>();

    private DownloadEpisodeAdapter adapter;
    private TextView tvSelectedCount;
    private String playFlag = "";

    public DownloadEpisodesDialog(@NonNull @NotNull Context context, VodInfo vodInfo,
                                 OnDownloadConfirmListener listener) {
        super(context, R.style.CustomDialogStyleDim);
        this.vodInfo = vodInfo;
        this.listener = listener;
        setCanceledOnTouchOutside(true);
        setCancelable(true);
        setContentView(R.layout.dialog_download_episodes);
        init();
    }

    private void init() {
        playFlag = vodInfo.playFlag == null ? "" : vodInfo.playFlag;
        if (vodInfo.seriesMap != null) {
            if (vodInfo.seriesMap.get(playFlag) == null && !vodInfo.seriesMap.isEmpty()) {
                //当前线路没有剧集时回退到第一条线路
                playFlag = vodInfo.seriesMap.keySet().iterator().next();
            }
            if (vodInfo.seriesMap.get(playFlag) != null) {
                seriesList.addAll(vodInfo.seriesMap.get(playFlag));
            }
        }
        for (VodInfo.VodSeries series : seriesList) {
            series.selected = false;
        }

        TextView title = findViewById(R.id.tvDownloadDialogTitle);
        title.setText(vodInfo.name + "（" + playFlag + "）共 " + seriesList.size() + " 集");
        TextView tip = findViewById(R.id.tvDownloadDialogTip);
        tip.setText("勾选要下载的剧集，保存目录：" + DownloadStore.getDownloadDir().getAbsolutePath());

        tvSelectedCount = findViewById(R.id.tvDownloadSelectedCount);
        adapter = new DownloadEpisodeAdapter();
        TvRecyclerView list = findViewById(R.id.mDownloadEpisodeList);
        list.setLayoutManager(new V7GridLayoutManager(getContext(), ScreenModeHelper.isPortrait() ? 2 : 4));
        list.setAdapter(adapter);
        adapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter baseQuickAdapter, View view, int position) {
                toggle(position);
            }
        });
        adapter.setNewData(seriesList);
        updateSelectedCount();

        findViewById(R.id.btnDownloadSelectAll).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                selectAll(true);
            }
        });
        findViewById(R.id.btnDownloadSelectInverse).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                selectAll(false);
            }
        });
        findViewById(R.id.btnDownloadCancel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                dismiss();
            }
        });
        findViewById(R.id.btnDownloadConfirm).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                confirm();
            }
        });
    }

    private void toggle(int position) {
        if (position < 0 || position >= adapter.getData().size()) {
            return;
        }
        VodInfo.VodSeries series = adapter.getData().get(position);
        series.selected = !series.selected;
        adapter.notifyItemChanged(position);
        updateSelectedCount();
    }

    /**
     * @param select true 全选，false 反选
     */
    private void selectAll(boolean select) {
        for (VodInfo.VodSeries series : adapter.getData()) {
            series.selected = select || !series.selected;
        }
        adapter.notifyDataSetChanged();
        updateSelectedCount();
    }

    private void updateSelectedCount() {
        tvSelectedCount.setText("已选 " + selectedList().size() + " 集");
    }

    private ArrayList<VodInfo.VodSeries> selectedList() {
        ArrayList<VodInfo.VodSeries> selected = new ArrayList<>();
        for (VodInfo.VodSeries series : seriesList) {
            if (series.selected) {
                selected.add(series);
            }
        }
        return selected;
    }

    private void confirm() {
        ArrayList<VodInfo.VodSeries> selected = selectedList();
        if (selected.isEmpty()) {
            Toast.makeText(getContext(), "请先勾选要下载的剧集", Toast.LENGTH_SHORT).show();
            return;
        }
        if (listener != null) {
            listener.onConfirm(playFlag, selected);
        }
        dismiss();
    }
}
