package com.github.tvbox.osc.bean;

/**
 * 源订阅条目：一条点播源(JSON/TXT 配置)或直播源(m3u/txt)地址。
 */
public class SourceItem {

    public static final int TYPE_VOD = 0;
    public static final int TYPE_LIVE = 1;

    private String name;
    private String url;
    private int type;
    /** 来源站点/仓库名称，用于分组展示与溯源 */
    private String source;

    public SourceItem() {
    }

    public SourceItem(String name, String url, int type, String source) {
        this.name = name;
        this.url = url;
        this.type = type;
        this.source = source;
    }

    public String getName() {
        return name == null ? "" : name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getUrl() {
        return url == null ? "" : url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public int getType() {
        return type;
    }

    public void setType(int type) {
        this.type = type;
    }

    public String getSource() {
        return source == null ? "" : source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public boolean isLive() {
        return type == TYPE_LIVE;
    }
}
