package com.github.tvbox.osc.ui.adapter;

import android.widget.CheckBox;
import android.widget.TextView;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.chad.library.adapter.base.BaseViewHolder;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.bean.VodInfo;

import java.util.ArrayList;

/**
 * 下载剧集勾选适配器(复用了 {@link VodInfo.VodSeries#selected} 作为勾选状态)
 */
public class DownloadEpisodeAdapter extends BaseQuickAdapter<VodInfo.VodSeries, BaseViewHolder> {

    public DownloadEpisodeAdapter() {
        super(R.layout.item_download_episode, new ArrayList<>());
    }

    @Override
    protected void convert(BaseViewHolder helper, VodInfo.VodSeries item) {
        if (item == null) {
            return;
        }
        CheckBox checkBox = helper.getView(R.id.cbDownloadEpisode);
        checkBox.setChecked(item.selected);
        //勾选图标由背景selector绘制，这里的"✓"仅在选中时显示
        checkBox.setTextColor(item.selected
                ? helper.itemView.getResources().getColor(R.color.color_FFFFFF)
                : android.graphics.Color.TRANSPARENT);
        TextView nameView = helper.getView(R.id.tvDownloadEpisodeName);
        //加序号，和详情页/播放页的选集列表保持一致(下载列表不分倒序，序号=顺序位置)
        nameView.setText(com.github.tvbox.osc.util.EpisodeName.withIndex(
                helper.getLayoutPosition() + 1, item.name));
        nameView.setTextColor(helper.itemView.getResources().getColor(
                item.selected ? R.color.color_02F8E1 : R.color.dialog_text_primary));
    }
}
