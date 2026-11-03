package com.github.tvbox.osc.ui.adapter;

import android.app.Activity;
import android.graphics.Color;
import android.view.View;
import android.widget.TextView;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.chad.library.adapter.base.BaseViewHolder;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.bean.VodInfo;
import com.owen.tvrecyclerview.widget.V7GridLayoutManager;

import java.util.ArrayList;

/**
 * @author pj567
 * @date :2020/12/22
 * @description:
 */
public class SeriesAdapter extends BaseQuickAdapter<VodInfo.VodSeries, BaseViewHolder> {
    private V7GridLayoutManager mGridLayoutManager;
    /** 剧集是否按倒序展示(倒序时列表位置与真实集号是反的，序号要反过来算) */
    private boolean reverseSort;

    public SeriesAdapter(V7GridLayoutManager gridLayoutManager) {
        super(R.layout.item_series, new ArrayList<>());
        this.mGridLayoutManager = gridLayoutManager;
    }

    /** 由详情页在设置数据/切换正倒序时同步，保证序号始终是真实集号 */
    public void setReverseSort(boolean reverseSort) {
        this.reverseSort = reverseSort;
    }

    @Override
    protected void convert(BaseViewHolder helper, VodInfo.VodSeries item) {
        TextView tvSeries = helper.getView(R.id.tvSeries);
        if (item.selected) {
            tvSeries.setTextColor(mContext.getResources().getColor(R.color.color_02F8E1));
        } else {
            tvSeries.setTextColor(Color.WHITE);
        }
        //集名前加序号：不少源的集名几乎一样(只有文件大小/后缀不同)，加了序号才能对上第几集
        int layoutPosition = helper.getLayoutPosition();
        int number = reverseSort ? getData().size() - layoutPosition : layoutPosition + 1;
        helper.setText(R.id.tvSeries, com.github.tvbox.osc.util.EpisodeName.withIndex(number, item.name));
        //显式按本页面资源设置字号，避免"某一集文字突然变大/变小"(AutoSize 密度被别的页面改错)
        com.github.tvbox.osc.util.TextSizeHelper.apply(tvSeries, R.dimen.ts_20);

        if (getData().size() == 1 && helper.getLayoutPosition() == 0) {
            helper.itemView.setNextFocusUpId(R.id.mGridViewFlag);
        }

        View mSeriesGroupTv = ((Activity) helper.itemView.getContext()).findViewById(R.id.mSeriesGroupTv);
        if (getData().size()>1 && mSeriesGroupTv != null && mSeriesGroupTv.getVisibility() == View.VISIBLE) {
            int spanCount = mGridLayoutManager.getSpanCount();
            int position = helper.getLayoutPosition();
            if (position < spanCount) {
                helper.itemView.setNextFocusUpId(R.id.mSeriesSortTv);
            }
//            int totalCount = getData().size();
//            int remainder = totalCount % spanCount;
//            int lastRowStart = remainder == 0 ? totalCount - spanCount : totalCount - remainder;
//
//            if (position >= lastRowStart) {
//                helper.itemView.setNextFocusDownId(R.id.tvPlay);
//            }
        }
        View mGridViewQuality = ((Activity) helper.itemView.getContext()).findViewById(R.id.mGridViewQuality);
        if (mGridViewQuality != null && mGridViewQuality.getVisibility() == View.VISIBLE && helper.getLayoutPosition() < mGridLayoutManager.getSpanCount()) {
            helper.itemView.setNextFocusUpId(R.id.mGridViewQuality);
        }
    }
}