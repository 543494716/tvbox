package com.github.tvbox.osc.bean;

import java.util.ArrayList;
import java.util.List;

/**
 * 下载页里"一部剧"的分组条目。
 *
 * <p>下载页分成「点播缓存」和「下载缓存」两个界面，每个界面按剧集分组：
 * 一部剧一行(封面 + 剧名)，点进去只显示"已缓存/已下载"的那些集。
 */
public class DramaGroupItem {

    /** 剧名 */
    public String title = "";
    /** 封面 */
    public String cover = "";
    /** 站点 */
    public String sourceKey = "";
    /** 详情 id */
    public String vodId = "";
    /** true=下载缓存界面，false=点播缓存界面 */
    public boolean downloadTab;
    /** 该剧已有的集数 */
    public int episodeCount;
    /** 是否正在下载(下载缓存界面用) */
    public boolean downloading;
    /** 聚合进度(0~100，未知为0) */
    public int progress;

    public final List<EpisodeItem> episodes = new ArrayList<>();

    /** 一部剧里的某一集 */
    public static class EpisodeItem {
        public String name = "";
        public String playFlag = "";
        public String sourceKey = "";
        public String vodId = "";
        public String title = "";
        public String cover = "";
        public boolean downloadTab;
        /** 下载任务状态(下载缓存界面) */
        public int status;
        public int progress;
        public String sizeText = "";
        /** 下载缓存对应的任务(下载界面) */
        public DownloadTask task;
        /** 点播缓存对应的记录(缓存界面) */
        public com.github.tvbox.osc.util.cache.VodCacheManager.Entry entry;

        public String getDisplayName() {
            if (downloadTab && task != null) {
                String st = task.getStatusText();
                return android.text.TextUtils.isEmpty(st) ? name : name + "  " + st;
            }
            return name;
        }
    }
}
