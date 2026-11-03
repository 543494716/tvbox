package com.github.tvbox.osc.util;

/**
 * 剧集显示名工具：给集名前面按顺序加序号。
 *
 * <p>很多源的集名几乎一模一样(只有文件大小/分辨率后缀不同)，列表里根本看不出是第几集，
 * 所以在**显示时**统一补上序号。注意只在显示时拼接，不改动 {@code VodInfo.VodSeries.name}，
 * 避免影响"播放进度 key / 弹幕搜索 / 下载记录匹配"等依赖原始集名的地方。
 */
public class EpisodeName {

    /**
     * 给集名加序号。
     *
     * @param number 集号(从 1 开始；列表倒序展示时也要传真实的集号)
     * @param name   原始集名
     * @return 形如 {@code "3. 原始集名"}；集号非法时原样返回集名
     */
    public static String withIndex(int number, String name) {
        String value = name == null ? "" : name;
        if (number < 1) {
            return value;
        }
        return number + ". " + value;
    }
}
