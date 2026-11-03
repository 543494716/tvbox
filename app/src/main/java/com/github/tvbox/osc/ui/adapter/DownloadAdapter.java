package com.github.tvbox.osc.ui.adapter;

import android.text.TextUtils;
import android.view.View;
import android.widget.CheckBox;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.chad.library.adapter.base.BaseViewHolder;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.bean.DownloadTask;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;

/**
 * 下载任务列表适配器，支持长按多选时显示勾选框。
 */
public class DownloadAdapter extends BaseQuickAdapter<DownloadTask, BaseViewHolder> {

    private boolean selectionMode = false;
    private Set<String> selectedIds = new HashSet<>();

    public DownloadAdapter() {
        super(R.layout.item_download, new ArrayList<>());
    }

    public void setSelectionState(boolean selectionMode, Set<String> selectedIds) {
        this.selectionMode = selectionMode;
        this.selectedIds = selectedIds == null ? new HashSet<String>() : selectedIds;
    }

    @Override
    protected void convert(BaseViewHolder helper, DownloadTask item) {
        if (item == null) {
            return;
        }
        boolean selected = selectionMode && selectedIds.contains(item.id);
        CheckBox checkBox = helper.getView(R.id.cbDownloadSelect);
        checkBox.setVisibility(selectionMode ? View.VISIBLE : View.GONE);
        checkBox.setChecked(selected);

        TextView titleView = helper.getView(R.id.tvDownloadTitle);
        titleView.setText(item.getDisplayName());
        titleView.setTextColor(helper.itemView.getResources().getColor(
                selected ? R.color.color_02F8E1 : android.R.color.white));

        helper.setText(R.id.tvDownloadStatus, item.getStatusText());
        TextView sizeView = helper.getView(R.id.tvDownloadSize);
        String sizeText = item.getSizeText();
        if (TextUtils.isEmpty(sizeText)) {
            sizeView.setVisibility(View.GONE);
        } else {
            sizeView.setVisibility(View.VISIBLE);
            sizeView.setText(sizeText);
        }
        ProgressBar progressBar = helper.getView(R.id.pbDownload);
        progressBar.setProgress(item.getProgress());
    }
}
