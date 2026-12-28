package com.github.tvbox.osc.util.cache;

import android.text.TextUtils;

import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.MD5;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.orhanobut.hawk.Hawk;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import xyz.doikki.videoplayer.exo.ExoMediaSourceHelper;

/**
 * 点播缓存管理。
 *
 * <p>「点播缓存」不是另外下载文件，而是<b>播放时由播放器边播边把看过的数据写进本地缓存</b>；
 * 这里负责记录"哪些剧的哪些集看过了(=有缓存)"，供下载页按剧集分组展示、以及按保留集数淘汰。
 *
 * <ul>
 *     <li>缓存本体由 {@link ExoMediaSourceHelper} 的 SimpleCache 负责，key 用「集 key + '|' + 地址」；</li>
 *     <li>淘汰某一集时按前缀把它的缓存整体删掉；</li>
 *     <li>记录持久化在 Hawk。</li>
 * </ul>
 */
public class VodCacheManager {

    private static final String SP_KEY = "vod_cache_entries";
    private static VodCacheManager sInstance;

    private final List<Entry> entries = new ArrayList<>();
    private final Gson gson = new Gson();

    private VodCacheManager() {
        load();
    }

    public static synchronized VodCacheManager get() {
        if (sInstance == null) {
            sInstance = new VodCacheManager();
        }
        return sInstance;
    }

    /** 一条点播缓存记录：某部剧的某一集 */
    public static class Entry implements java.io.Serializable {
        public String sourceKey = "";
        public String playFlag = "";
        public String title = "";
        public String episode = "";
        public String cover = "";
        public String vodId = "";
        public long lastPlayed = 0;

        public String key() {
            return episodeKey(sourceKey, playFlag, title, episode);
        }

        public String getDisplayName() {
            return TextUtils.isEmpty(episode) ? title : title + "  " + episode;
        }
    }

    /** 按剧集分组，供下载页展示 */
    public static class Group {
        public String title = "";
        public String cover = "";
        public final List<Entry> episodes = new ArrayList<>();
    }

    public static String episodeKey(String sourceKey, String playFlag, String title, String episode) {
        return MD5.string2MD5(nz(sourceKey) + "|" + nz(playFlag) + "|" + nz(title) + "|" + nz(episode));
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    public int getKeepCount() {
        int v = 10;
        try {
            v = Hawk.get(HawkConfig.VOD_CACHE_KEEP_EPISODES, 10);
        } catch (Throwable ignored) {
        }
        return v < 1 ? 1 : v;
    }

    public void setKeepCount(int n) {
        if (n < 1) n = 1;
        Hawk.put(HawkConfig.VOD_CACHE_KEEP_EPISODES, n);
    }

    /**
     * 记录"这一集看过了(已产生缓存)"。会更新最近播放时间并触发按保留集数淘汰。
     */
    public synchronized void notePlayed(String sourceKey, String playFlag, String title,
                                        String episode, String cover, String vodId) {
        if (TextUtils.isEmpty(title)) {
            return;
        }
        String key = episodeKey(sourceKey, playFlag, title, episode);
        Entry found = null;
        for (Entry e : entries) {
            if (key.equals(e.key())) {
                found = e;
                break;
            }
        }
        if (found == null) {
            found = new Entry();
            found.sourceKey = nz(sourceKey);
            found.playFlag = nz(playFlag);
            found.title = nz(title);
            found.episode = nz(episode);
            entries.add(found);
        }
        if (!TextUtils.isEmpty(cover)) {
            found.cover = cover;
        }
        if (!TextUtils.isEmpty(vodId)) {
            found.vodId = vodId;
        }
        found.lastPlayed = System.currentTimeMillis();
        persist();
        prune();
    }

    /** 最近播放的在前 */
    public List<Entry> getEntries() {
        List<Entry> list = new ArrayList<>(entries);
        Collections.sort(list, new java.util.Comparator<Entry>() {
            @Override
            public int compare(Entry a, Entry b) {
                return Long.compare(b.lastPlayed, a.lastPlayed);
            }
        });
        return list;
    }

    public List<Group> getGroups() {
        Map<String, Group> map = new LinkedHashMap<>();
        for (Entry e : getEntries()) {
            Group g = map.get(e.title);
            if (g == null) {
                g = new Group();
                g.title = e.title;
                g.cover = e.cover;
                map.put(e.title, g);
            }
            if (TextUtils.isEmpty(g.cover) && !TextUtils.isEmpty(e.cover)) {
                g.cover = e.cover;
            }
            g.episodes.add(e);
        }
        return new ArrayList<>(map.values());
    }

    public boolean hasEpisode(String sourceKey, String playFlag, String title, String episode) {
        String key = episodeKey(sourceKey, playFlag, title, episode);
        for (Entry e : entries) {
            if (key.equals(e.key())) {
                return true;
            }
        }
        return false;
    }

    /** 某剧的某一集是否有缓存(不区分线路/站点，供选集列表染色用) */
    public boolean hasEpisodeIgnoreFlag(String title, String episode) {
        if (TextUtils.isEmpty(title)) {
            return false;
        }
        for (Entry e : entries) {
            if (title.equals(e.title) && nz(episode).equals(e.episode)) {
                return true;
            }
        }
        return false;
    }

    /** 删除一集缓存(文件 + 记录) */
    public synchronized void removeEntry(Entry e) {
        if (e == null) {
            return;
        }
        entries.remove(e);
        persist();
        try {
            ExoMediaSourceHelper.getInstance(App.getInstance()).evictEpisode(e.key());
        } catch (Throwable ignored) {
        }
        deleteIjkEpisode(e.key());
    }

    /** 清空全部点播缓存(不碰手动下载) */
    public synchronized void clear() {
        entries.clear();
        persist();
        try {
            ExoMediaSourceHelper.getInstance(App.getInstance()).clearCache();
        } catch (Throwable ignored) {
        }
    }

    /** 只保留最新 N 集，其余整集缓存删掉 */
    public synchronized void prune() {
        int keep = getKeepCount();
        if (entries.size() <= keep) {
            return;
        }
        List<Entry> sorted = getEntries(); // 最近在前
        List<Entry> evict = new ArrayList<>();
        for (int i = keep; i < sorted.size(); i++) {
            evict.add(sorted.get(i));
        }
        for (Entry e : evict) {
            entries.remove(e);
            try {
                ExoMediaSourceHelper.getInstance(App.getInstance()).evictEpisode(e.key());
            } catch (Throwable ignored) {
            }
            deleteIjkEpisode(e.key());
        }
        persist();
    }

    // ==================== 播放器缓存目录(IJK 走本机代理缓存 / ijkio 文件缓存) ====================

    /** 点播缓存根目录(与 Exo 的 SimpleCache 同一根目录，清除缓存时一起删除) */
    public static File baseCacheDir() {
        File dir = App.getInstance().getExternalCacheDir();
        if (dir == null) {
            dir = App.getInstance().getCacheDir();
        }
        return new File(dir, "vod-play-cache");
    }

    /** IJK 走本机代理缓存时，某一集的缓存目录 */
    public static File ijkProxyDir(String key) {
        File dir = new File(new File(baseCacheDir(), "ijk-proxy"), key == null ? "default" : key);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    /** IJK 内置文件缓存(ijkio)目录 */
    public static File ijkIoDir() {
        File dir = new File(baseCacheDir(), "ijkio");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    /** 下载失败转"点播缓存"时，文件转存的目录(独立于点播缓存本体，清点播缓存不会误删它) */
    public static File download2CacheDir() {
        File base = App.getInstance().getExternalCacheDir();
        if (base == null) {
            base = App.getInstance().getCacheDir();
        }
        File dir = new File(base, "download2cache");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    /** 删除某一集的 IJK 相关缓存 */
    private void deleteIjkEpisode(String key) {
        if (TextUtils.isEmpty(key)) {
            return;
        }
        try {
            deleteDir(new File(new File(baseCacheDir(), "ijk-proxy"), key));
        } catch (Throwable ignored) {
        }
        try {
            File io = ijkIoDir();
            File[] files = io.listFiles();
            if (files != null) {
                for (File f : files) {
                    if (f.getName().startsWith(key + ".")) {
                        f.delete();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void deleteDir(File dir) {
        if (dir == null || !dir.exists()) {
            return;
        }
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isDirectory()) {
                    deleteDir(f);
                } else {
                    f.delete();
                }
            }
        }
        dir.delete();
    }

    private void load() {
        try {
            String json = Hawk.get(SP_KEY, "");
            if (!TextUtils.isEmpty(json)) {
                List<Entry> list = gson.fromJson(json, new TypeToken<List<Entry>>() {
                }.getType());
                if (list != null) {
                    entries.addAll(list);
                }
            }
        } catch (Throwable th) {
            th.printStackTrace();
        }
    }

    private void persist() {
        try {
            Hawk.put(SP_KEY, gson.toJson(entries));
        } catch (Throwable th) {
            th.printStackTrace();
        }
    }
}
