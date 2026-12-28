package com.github.tvbox.osc.util;

/**
 * @author pj567
 * @date :2020/12/23
 * @description:
 */
public class HawkConfig {
    public static final String API_URL = "api_url";
    /** 用户手动选择的点播源(优先项；自动切换不改写；下次启动优先探测它) */
    public static final String SOURCE_VOD_MANUAL = "source_vod_manual";
    /** 用户手动选择的直播源(优先项) */
    public static final String SOURCE_LIVE_MANUAL = "source_live_manual";
    /** 上次成功使用的点播源(自动/手动探测成功后记录) */
    public static final String SOURCE_VOD_LAST = "source_vod_last";
    /** 上次成功使用的直播源 */
    public static final String SOURCE_LIVE_LAST = "source_live_last";
    public static final String EPG_URL = "epg_url";
    public static final String SHOW_PREVIEW = "show_preview";
    public static final String API_HISTORY = "api_history";
    public static final String API_LINE_LIST = "api_line_list";
    public static final String API_LINE_SOURCE = "api_line_source";
    public static final String LIVE_API_HISTORY = "live_api_history";
    public static final String EPG_HISTORY = "epg_history";
    public static final String HOME_API = "home_api";
    public static final String DEFAULT_PARSE = "parse_default";
    public static final String DEBUG_OPEN = "debug_open";
    public static final String PARSE_WEBVIEW = "parse_webview"; // true 系统 false xwalk
    public static final String IJK_CODEC = "ijk_codec";
    public static final String PLAY_TYPE = "play_type";//1 ijk 2 exo 10 MXPlayer
    public static final String LIVE_PLAY_TYPE = "live_play_type";//1 ijk 2 exo 10 MXPlayer
    public static final String PLAY_RENDER = "play_render"; //0 texture 2
    public static final String PLAY_SCALE = "play_scale"; //0 texture 2
    public static final String LIVE_PLAY_SCALE = "live_play_scale";
    public static final String PLAY_TIME_STEP = "play_time_step"; //0 texture 2
    public static final String DOH_URL = "doh_url";
    public static final int DEFAULT_HOME_REC = 1;
    public static final String HOME_REC = "home_rec"; // 0 豆瓣热播 1 数据源推荐 2 历史
    public static final String HISTORY_NUM = "history_num";
    public static final String HISTORY_MERGE = "history_merge";
    public static final String SEARCH_VIEW = "search_view"; // 0 列表 1 缩略图
    public static final String LIVE_CHANNEL = "last_live_channel_name";
    public static final String LIVE_CHANNEL_REVERSE = "live_channel_reverse";
    public static final String LIVE_CROSS_GROUP = "live_cross_group";
    public static final String LIVE_CONNECT_TIMEOUT = "live_connect_timeout";
    public static final String LIVE_SHOW_NET_SPEED = "live_show_net_speed";
    public static final String LIVE_SHOW_RESOLUTION = "live_show_resolution";
    public static final String LIVE_SHOW_TIME = "live_show_time";
    public static final String FAST_SEARCH_MODE = "fast_search_mode";
    public static final String SUBTITLE_TEXT_SIZE = "subtitle_text_size";
    public static final String SUBTITLE_TIME_DELAY = "subtitle_time_delay";
    public static final String SUBTITLE_EXO_SCALE = "subtitle_exo_scale";
    public static final String SUBTITLE_EXO_POSITION = "subtitle_exo_position";
    public static final String SOURCES_FOR_SEARCH = "checked_sources_for_search";
    public static final String HOME_REC_STYLE = "home_rec_style";
    public static final String NOW_DATE = "now_date"; //当前日期
    public static final String REMOTE_TVBOX = "remote_tvbox_host";
    public static final String IJK_CACHE_PLAY = "ijk_cache_play";
    public static final String PLAYER_IS_LIVE = "player_is_live";
    public static final String DOH_JSON = "doh_json";
    public static final String LIVE_GROUP_INDEX = "live_group_index";
    public static final String LIVE_GROUP_LIST = "live_group_list";
    public static final String LIVE_API_URL = "live_api_url";
    public static final String M3U8_PURIFY = "m3u8_purify";
    public static final String AUTO_SWITCH_LINE = "auto_switch_line";
    /** 点播缓存开关：播放时边播边把看过的数据缓存到本地(下次直接播缓存，不额外下载) */
    public static final String AUTO_CACHE_ON_PLAY = "auto_cache_on_play";
    /** 点播缓存保留集数(默认10)：超出后自动删最旧的整集缓存 */
    public static final String VOD_CACHE_KEEP_EPISODES = "vod_cache_keep_episodes";
    /** 每个下载任务的并发连接数(1~8，默认4)：很多服务端按连接限速，多连接能成倍提速 */
    public static final String DOWNLOAD_CONCURRENCY = "download_concurrency";
    /** 同时下载的任务数(1~5，默认2)：同时下几集 */
    public static final String DOWNLOAD_MAX_TASKS = "download_max_tasks";
    /** 自动换线默认值迁移标记(老版本默认开启，新版本默认关闭) */
    public static final String AUTO_SWITCH_LINE_MIGRATED = "auto_switch_line_migrated";
    public static final String SCREEN_DISPLAY = "screen_display";
    //屏幕方向 0:横屏 1:竖屏 2:自动(按设备类型:手机竖屏/TV横屏, 默认)
    public static final int SCREEN_ORIENTATION_LANDSCAPE = 0;
    public static final int SCREEN_ORIENTATION_PORTRAIT = 1;
    public static final int SCREEN_ORIENTATION_AUTO = 2;
    public static final int SCREEN_ORIENTATION_DEFAULT = SCREEN_ORIENTATION_AUTO;
    public static final String SCREEN_ORIENTATION = "screen_orientation";
    //源订阅相关
    public static final String SOURCE_LIST = "source_list";
    public static final String LIVE_WEB_HEADER = "live_web_header";
    public static final String DEFAULT_LOAD_LIVE = "DEFAULT_LOAD_LIVE";
    public static final String SEARCH_HISTORY = "search_history";
    public static final String DANMU_OPEN = "danmu_open";
    /** 播放时是否自动加载弹幕(源自带弹幕/自动搜索弹幕)，关掉后可在播放菜单里手动搜 */
    public static final String DANMU_AUTO_LOAD = "danmu_auto_load";
    public static final String DANMU_MAX_LINE = "danmu_max_line";
    public static final String DANMU_SPEED = "danmu_speed";
    public static final String DANMU_ALPHA = "danmu_alpha";
    public static final String DANMU_SIZE_SCALE = "danmu_size_scale";
    public static final String DANMU_RANDOM_COLOR = "danmu_random_color";
    public static final String DANMU_API = "danmu_api";
    public static boolean hotVodDelete;
}
