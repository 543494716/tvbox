package com.github.tvbox.osc.ui.adapter;

import android.text.TextUtils;
import android.view.View;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.chad.library.adapter.base.BaseViewHolder;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.bean.DramaGroupItem;
import com.github.tvbox.osc.util.ImgUtil;

import java.util.ArrayList;

/**
 * 下载页按剧集分组的列表适配器：一部剧一行(封面 + 剧名 + 集数/进度)。
 */
public class DramaAdapter extends BaseQuickAdapter<DramaGroupItem, BaseViewHolder> {

    public DramaAdapter() {
        super(R.layout.item_drama, new ArrayList<>());
    }

    @Override
    protected void convert(BaseViewHolder helper, DramaGroupItem item) {
        if (item == null) {
            return;
        }
        ImageView cover = helper.getView(R.id.ivDramaCover);
        if (!TextUtils.isEmpty(item.cover)) {
            ImgUtil.load(item.cover, cover, 0, 0, 0, item.title, ImageView.ScaleType.CENTER_CROP);
        } else {
            cover.setImageDrawable(ImgUtil.createTextDrawable(item.title));
        }

        TextView title = helper.getView(R.id.tvDramaTitle);
        title.setText(TextUtils.isEmpty(item.title) ? "未命名" : item.title);

        String info;
        if (item.downloadTab) {
            info = "已下载 " + item.episodeCount + " 集";
            if (item.downloading) {
                info += " · 下载中" + (item.progress > 0 ? " " + item.progress + "%" : "");
            }
        } else {
            info = "已缓存 " + item.episodeCount + " 集";
        }
        helper.setText(R.id.tvDramaInfo, info);

        ProgressBar pb = helper.getView(R.id.pbDrama);
        if (item.downloadTab && item.downloading) {
            pb.setVisibility(View.VISIBLE);
            if (item.progress > 0) {
                //已知进度：显示确定进度条(修复"下载时不显示进度条")
                pb.setIndeterminate(false);
                pb.setProgress(item.progress);
            } else {
                //总大小未知(分块/HLS)：显示不确定进度条，至少让人看到在下载
                pb.setIndeterminate(true);
            }
        } else {
            pb.setVisibility(View.GONE);
        }
    }
}
