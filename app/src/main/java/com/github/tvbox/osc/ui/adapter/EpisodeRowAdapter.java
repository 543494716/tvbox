package com.github.tvbox.osc.ui.adapter;

import android.text.TextUtils;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.chad.library.adapter.base.BaseViewHolder;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.bean.DownloadTask;
import com.github.tvbox.osc.bean.DramaGroupItem;

import java.util.ArrayList;

/**
 * 「某部剧的集列表」适配器：集名 + 状态 + （下载中时）集名下方的进度条。
 */
public class EpisodeRowAdapter extends BaseQuickAdapter<DramaGroupItem.EpisodeItem, BaseViewHolder> {

    public EpisodeRowAdapter() {
        super(R.layout.item_episode_row, new ArrayList<>());
    }

    @Override
    protected void convert(BaseViewHolder helper, DramaGroupItem.EpisodeItem item) {
        if (item == null) {
            return;
        }
        helper.setText(R.id.tvEpName, TextUtils.isEmpty(item.name) ? "未命名" : item.name);
        TextView status = helper.getView(R.id.tvEpStatus);
        ProgressBar pb = helper.getView(R.id.pbEp);
        pb.setIndeterminate(false);
        pb.setVisibility(View.GONE);

        if (item.downloadTab && item.task != null) {
            DownloadTask t = item.task;
            boolean fb = t.fallbackVodCache; //下载失败转点播缓存
            switch (t.status) {
                case DownloadTask.STATUS_DONE:
                    status.setText(fb ? "已完成（下载转点播缓存）" : "已完成");
                    break;
                case DownloadTask.STATUS_RUNNING: {
                    int p = t.getProgress();
                    String head = fb ? "转点播缓存中" : "下载中";
                    status.setText(p > 0 ? (head + " " + p + "%") : head);
                    pb.setVisibility(View.VISIBLE);
                    if (p > 0) {
                        pb.setProgress(p);
                    } else {
                        pb.setIndeterminate(true);
                    }
                    break;
                }
                case DownloadTask.STATUS_PAUSED:
                    status.setText(fb ? "已暂停（转点播缓存）" : "已暂停");
                    pb.setVisibility(View.VISIBLE);
                    pb.setProgress(t.getProgress());
                    break;
                case DownloadTask.STATUS_ERROR:
                    status.setText(TextUtils.isEmpty(t.message) ? "失败" : "失败：" + t.message);
                    break;
                default:
                    status.setText("等待中");
                    break;
            }
        } else {
            status.setText("已缓存");
        }
    }
}
