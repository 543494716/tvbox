package com.github.tvbox.osc.util;

import android.text.TextUtils;

import com.github.tvbox.osc.bean.SourceItem;
import com.orhanobut.hawk.Hawk;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.net.IDN;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 源订阅清单：内置 assets/source_list.json 为离线可用清单，
 * 手动刷新后把新结果保存到 filesDir/source_list.json，两者合并去重后对外提供。
 */
public class SourceStore {

    private static final String ASSET_NAME = "source_list.json";
    private static final String LOCAL_NAME = "source_list.json";
    /** 校验不通被删除的源 url（小写），持久化在 Hawk 中 */
    private static final String REMOVED_KEY = "source_removed";

    private static List<SourceItem> cache;

    private SourceStore() {
    }

    /**
     * 获取合并后的完整清单（内置 + 刷新结果，按 url 去重，并剔除已判定不可用的源）。
     */
    public static synchronized List<SourceItem> getAll() {
        if (cache == null) {
            List<String> removed = getRemoved();
            Map<String, SourceItem> seen = new LinkedHashMap<>();
            mergeInto(seen, parse(readAsset()));
            mergeInto(seen, parse(readLocal()));
            List<SourceItem> merged = new ArrayList<>();
            for (SourceItem item : seen.values()) {
                if (removed.contains(normalizeKey(item.getUrl()))) {
                    continue;
                }
                merged.add(item);
            }
            cache = merged;
        }
        return new ArrayList<>(cache);
    }

    /**
     * 把校验判定不通的源标记为删除（内置清单不可写，因此以"黑名单"方式持久化）。
     */
    public static synchronized void removeAll(Collection<String> urls) {
        if (urls == null || urls.isEmpty()) {
            return;
        }
        List<String> removed = getRemoved();
        boolean changed = false;
        for (String url : urls) {
            if (TextUtils.isEmpty(url)) {
                continue;
            }
            String key = normalizeKey(url);
            if (!removed.contains(key)) {
                removed.add(key);
                changed = true;
            }
        }
        if (changed) {
            Hawk.put(REMOVED_KEY, new ArrayList<>(removed));
            cache = null;
        }
    }

    /**
     * 恢复被校验删除的源。
     */
    public static synchronized void clearRemoved() {
        Hawk.put(REMOVED_KEY, new ArrayList<String>());
        cache = null;
    }

    /**
     * 已被删除(判定不可用)的源数量。
     */
    public static synchronized int getRemovedCount() {
        return getRemoved().size();
    }

    private static List<String> getRemoved() {
        try {
            ArrayList<String> list = Hawk.get(REMOVED_KEY, null);
            if (list == null) {
                return new ArrayList<>();
            }
            return list;
        } catch (Throwable th) {
            return new ArrayList<>();
        }
    }

    private static String normalizeKey(String url) {
        return url == null ? "" : url.trim().toLowerCase(Locale.US);
    }

    /**
     * 按类型获取清单。type 见 {@link SourceItem#TYPE_VOD} / {@link SourceItem#TYPE_LIVE}。
     */
    public static List<SourceItem> getByType(int type) {
        List<SourceItem> result = new ArrayList<>();
        for (SourceItem item : getAll()) {
            if (item.getType() == type) {
                result.add(item);
            }
        }
        return result;
    }

    /**
     * 只获取内置清单(assets/source_list.json)中指定类型的源，保持原始顺序，
     * 并剔除已被校验拉黑的源。供首次安装自动选源/故障切换按内置顺序依次尝试。
     */
    public static synchronized List<SourceItem> getBuiltinByType(int type) {
        List<String> removed = getRemoved();
        List<SourceItem> result = new ArrayList<>();
        Map<String, SourceItem> seen = new LinkedHashMap<>();
        mergeInto(seen, parse(readAsset()));
        for (SourceItem item : seen.values()) {
            if (item.getType() != type) {
                continue;
            }
            if (removed.contains(normalizeKey(item.getUrl()))) {
                continue;
            }
            result.add(item);
        }
        return result;
    }

    /**
     * 用刷新结果更新本地清单（与内置清单合并去重后落盘）。
     */
    public static synchronized void saveFetched(List<SourceItem> fetched) {
        if (fetched == null || fetched.isEmpty()) {
            return;
        }
        Map<String, SourceItem> seen = new LinkedHashMap<>();
        mergeInto(seen, getAll());
        mergeInto(seen, fetched);
        List<SourceItem> merged = new ArrayList<>(seen.values());
        cache = merged;
        writeLocal(merged);
    }

    public static synchronized void clearCache() {
        cache = null;
    }

    /**
     * 把可能包含中文域名的地址转为可被 OkHttp 请求的 ASCII 形式。
     */
    public static String toAsciiUrl(String url) {
        if (TextUtils.isEmpty(url)) {
            return url;
        }
        try {
            int schemeIdx = url.indexOf("://");
            if (schemeIdx < 0) {
                return url;
            }
            String scheme = url.substring(0, schemeIdx + 3);
            String rest = url.substring(schemeIdx + 3);
            int slash = rest.indexOf('/');
            String authority = slash < 0 ? rest : rest.substring(0, slash);
            String path = slash < 0 ? "" : rest.substring(slash);
            String host = authority;
            String port = "";
            int colon = authority.lastIndexOf(':');
            if (colon > 0 && authority.lastIndexOf(']') < colon) {
                host = authority.substring(0, colon);
                port = authority.substring(colon);
            }
            boolean hasNonAscii = false;
            for (int i = 0; i < host.length(); i++) {
                if (host.charAt(i) > 127) {
                    hasNonAscii = true;
                    break;
                }
            }
            if (hasNonAscii) {
                host = IDN.toASCII(host);
            }
            return scheme + host + port + path;
        } catch (Throwable th) {
            return url;
        }
    }

    private static void mergeInto(Map<String, SourceItem> target, List<SourceItem> list) {
        if (list == null) {
            return;
        }
        for (SourceItem item : list) {
            if (item == null || TextUtils.isEmpty(item.getUrl())) {
                continue;
            }
            String key = item.getUrl().trim().toLowerCase();
            if (!target.containsKey(key)) {
                target.put(key, item);
            }
        }
    }

    private static List<SourceItem> parse(String json) {
        List<SourceItem> list = new ArrayList<>();
        if (TextUtils.isEmpty(json)) {
            return list;
        }
        try {
            JSONObject root = new JSONObject(json);
            list.addAll(parseArray(root.optJSONArray("vod"), SourceItem.TYPE_VOD));
            list.addAll(parseArray(root.optJSONArray("live"), SourceItem.TYPE_LIVE));
        } catch (Throwable th) {
            LOG.e("SourceStore parse error:" + th.getMessage());
        }
        return list;
    }

    private static List<SourceItem> parseArray(JSONArray array, int type) {
        List<SourceItem> list = new ArrayList<>();
        if (array == null) {
            return list;
        }
        for (int i = 0; i < array.length(); i++) {
            JSONObject obj = array.optJSONObject(i);
            if (obj == null) {
                continue;
            }
            String name = obj.optString("name", "");
            String url = obj.optString("url", "");
            String source = obj.optString("source", "");
            if (TextUtils.isEmpty(url)) {
                continue;
            }
            list.add(new SourceItem(name, url, type, source));
        }
        return list;
    }

    private static String readAsset() {
        try {
            return FileUtils.getAsOpen(ASSET_NAME);
        } catch (Throwable th) {
            return "";
        }
    }

    private static File localFile() {
        return new File(FileUtils.getFilePath(), LOCAL_NAME);
    }

    private static String readLocal() {
        try {
            File file = localFile();
            if (!file.exists()) {
                return "";
            }
            return new String(FileUtils.readSimple(file), "UTF-8");
        } catch (Throwable th) {
            return "";
        }
    }

    private static void writeLocal(List<SourceItem> list) {
        try {
            JSONObject root = new JSONObject();
            root.put("version", 1);
            root.put("updated", new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(new java.util.Date()));
            JSONArray vod = new JSONArray();
            JSONArray live = new JSONArray();
            for (SourceItem item : list) {
                JSONObject obj = new JSONObject();
                obj.put("name", item.getName());
                obj.put("url", item.getUrl());
                if (!TextUtils.isEmpty(item.getSource())) {
                    obj.put("source", item.getSource());
                }
                if (item.getType() == SourceItem.TYPE_LIVE) {
                    live.put(obj);
                } else {
                    vod.put(obj);
                }
            }
            root.put("vod", vod);
            root.put("live", live);
            FileUtils.saveCache(localFile(), root.toString());
        } catch (Throwable th) {
            LOG.e("SourceStore writeLocal error:" + th.getMessage());
        }
    }
}
