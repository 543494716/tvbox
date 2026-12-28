package com.github.tvbox.osc.bean;

import android.text.TextUtils;

import java.io.Serializable;
import java.text.DecimalFormat;

/**
 * 点播下载任务。
 *
 * <p>一个任务对应"某部剧集的某一集"，下载完成后文件保存在应用外部私有目录
 * (Android/data/包名/files/download)，不需要存储权限。
 */
public class DownloadTask implements Serializable {

    public static final int STATUS_WAITING = 0;
    public static final int STATUS_RUNNING = 1;
    public static final int STATUS_PAUSED = 2;
    public static final int STATUS_DONE = 3;
    public static final int STATUS_ERROR = 4;

    public String id = "";
    /** 剧名 */
    public String title = "";
    /** 集名 */
    public String episode = "";
    /** 站点 key */
    public String sourceKey = "";
    /** 播放线路 */
    public String playFlag = "";
    /** 站点原始播放标识(解析直链用) */
    public String pageUrl = "";
    /** 解析后的直链(解析一次后缓存，续传不再依赖站点) */
    public String url = "";
    /** 请求头 JSON */
    public String headerJson = "";
    /** 本地文件路径 */
    public String filePath = "";
    /** 封面图地址(下载页按剧集分组时显示) */
    public String cover = "";
    /** 详情页影视 id(用于从下载页点某一集回到详情页直接播放) */
    public String vodId = "";
    /** 失败原因 */
    public String message = "";
    /** 总大小(未知为 0) */
    public long totalSize;
    public long downloadedSize;
    /** HLS 分片进度 */
    public int segmentIndex;
    public int segmentTotal;
    public boolean hls;
    /** 分段(多连接)下载：文件总大小，0 表示不是分段任务 */
    public long parallelTotal;
    /** 分段(多连接)下载：段数 */
    public int parallelParts;
    /** 分段(多连接)下载：各段"下一个要写的绝对字节偏移"(逗号分隔)，用于暂停后续传 */
    public String parallelOffsets = "";
    public int status = STATUS_WAITING;
    /**
     * 是否由"播放自动缓存"自动创建。
     *
     * <p>这类任务只服务"当前正在播的那一集"：换播放源/换集时会自动暂停，
     * 切回去时再接着下；用户在下载页手动添加的任务不受影响。
     */
    public boolean autoCache;
    /** 下载失败后自动改为"点播缓存"方式缓存该集(下载转点播缓存) */
    public boolean fallbackVodCache;
    /** 是否已经尝试过"解析/嗅探拿直链"(避免失败后无限重试) */
    public boolean sniffTried;
    public long createTime = System.currentTimeMillis();

    public String getDisplayName() {
        return TextUtils.isEmpty(episode) ? title : title + "  " + episode;
    }

    public int getProgress() {
        if (status == STATUS_DONE) return 100;
        if (hls && segmentTotal > 0) {
            return (int) Math.min(100L, segmentIndex * 100L / segmentTotal);
        }
        if (totalSize > 0) {
            return (int) Math.min(100L, downloadedSize * 100L / totalSize);
        }
        return 0;
    }

    public boolean isDone() {
        return status == STATUS_DONE;
    }

    public boolean isRunning() {
        return status == STATUS_RUNNING;
    }

    /** 是否可以(重新)开始下载 */
    public boolean canStart() {
        return status != STATUS_RUNNING && status != STATUS_DONE;
    }

    public String getStatusText() {
        int progress = getProgress();
        String percent = progress > 0 ? " " + progress + "%" : "";
        switch (status) {
            case STATUS_RUNNING:
                return hls && segmentTotal > 0
                        ? "下载中 " + segmentIndex + "/" + segmentTotal + " 段" + percent
                        : "下载中" + percent;
            case STATUS_PAUSED:
                return "已暂停";
            case STATUS_DONE:
                return "已完成";
            case STATUS_ERROR:
                return TextUtils.isEmpty(message) ? "下载失败" : "失败：" + message;
            default:
                return "等待中";
        }
    }

    public String getSizeText() {
        if (status == STATUS_DONE) {
            return formatSize(downloadedSize);
        }
        if (totalSize > 0) {
            return formatSize(downloadedSize) + " / " + formatSize(totalSize);
        }
        return downloadedSize > 0 ? formatSize(downloadedSize) : "";
    }

    public static String formatSize(long size) {
        if (size <= 0) {
            return "0B";
        }
        if (size < 1024) {
            return size + "B";
        }
        if (size < 1024L * 1024) {
            return new DecimalFormat("0.0").format(size / 1024f) + "KB";
        }
        if (size < 1024L * 1024 * 1024) {
            return new DecimalFormat("0.0").format(size / 1024f / 1024f) + "MB";
        }
        return new DecimalFormat("0.00").format(size / 1024f / 1024f / 1024f) + "GB";
    }
}
