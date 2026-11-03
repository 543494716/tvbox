package com.github.tvbox.osc.util;

import android.text.TextUtils;

import com.github.tvbox.osc.base.App;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;

/**
 * 详情(线路/集数)本地缓存。
 *
 * <p>历史记录/收藏点开详情页时，必须联网拉一次"剧集详情"才能显示线路和集数
 * (历史记录里存的播放进度不含剧集列表)，于是每次点开都要等网络、站点一慢就什么都点不了。
 *
 * <p>这里把详情接口的<b>原始返回文本</b>按 站点+影片id 缓存到本地：
 * 点开时先用缓存立刻渲染出线路/集数(可以马上选集播放)，网络返回后再刷新覆盖；
 * 断网或站点抽风时也能照常选集。
 *
 * <p>缓存文件：filesDir/detail_cache/&lt;MD5(站点|影片id)&gt;.json，内容 {"t":时间, "j":原始返回}
 */
public class DetailCache {

    private static final String DIR = "detail_cache";
    /** 缓存有效期 7 天 */
    private static final long TTL = 7L * 24 * 3600 * 1000L;
    /** 最多缓存多少个影片(超出按最久未更新淘汰) */
    private static final int MAX_FILES = 200;
    /** 原始返回太短的多半是错误提示，不缓存 */
    private static final int MIN_LENGTH = 50;

    private DetailCache() {
    }

    /** 是否已有可用的详情缓存 */
    public static boolean has(String sourceKey, String vodId) {
        return !TextUtils.isEmpty(loadJson(sourceKey, vodId));
    }

    /**
     * 保存详情接口的原始返回(站点+影片id 为键)
     */
    public static void saveJson(String sourceKey, String vodId, String json) {
        try {
            if (TextUtils.isEmpty(sourceKey) || TextUtils.isEmpty(vodId)
                    || TextUtils.isEmpty(json) || json.length() < MIN_LENGTH) {
                return;
            }
            File dir = dir();
            if (dir == null) {
                return;
            }
            JsonObject object = new JsonObject();
            object.addProperty("t", System.currentTimeMillis());
            object.addProperty("j", json);
            File file = new File(dir, fileName(sourceKey, vodId));
            FileOutputStream out = new FileOutputStream(file);
            try {
                out.write(object.toString().getBytes("UTF-8"));
                out.flush();
            } finally {
                close(out);
            }
            trimIfNeeded(dir);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 读取详情缓存，没有/已过期的返回空串
     */
    public static String loadJson(String sourceKey, String vodId) {
        try {
            if (TextUtils.isEmpty(sourceKey) || TextUtils.isEmpty(vodId)) {
                return "";
            }
            File dir = dir();
            if (dir == null) {
                return "";
            }
            File file = new File(dir, fileName(sourceKey, vodId));
            if (!file.exists()) {
                return "";
            }
            String text = readFile(file);
            if (TextUtils.isEmpty(text)) {
                return "";
            }
            JsonObject object = JsonParser.parseString(text).getAsJsonObject();
            long time = object.has("t") ? object.get("t").getAsLong() : 0L;
            if (time <= 0L || System.currentTimeMillis() - time > TTL) {
                file.delete();
                return "";
            }
            String json = object.has("j") ? object.get("j").getAsString() : "";
            return json == null ? "" : json;
        } catch (Throwable th) {
            return "";
        }
    }

    /** 清空详情缓存(清空缓存时调用) */
    public static void clear() {
        try {
            File dir = dir();
            if (dir == null) {
                return;
            }
            File[] files = dir.listFiles();
            if (files == null) {
                return;
            }
            for (File file : files) {
                file.delete();
            }
            LOG.i("echo-detail-cache-cleared:" + files.length);
        } catch (Throwable ignored) {
        }
    }

    private static String fileName(String sourceKey, String vodId) {
        return MD5.encode(sourceKey + "|" + vodId).toLowerCase(Locale.ROOT) + ".json";
    }

    private static File dir() {
        try {
            File dir = new File(App.getInstance().getFilesDir(), DIR);
            if (!dir.exists() && !dir.mkdirs() && !dir.exists()) {
                return null;
            }
            return dir;
        } catch (Throwable th) {
            return null;
        }
    }

    /** 超出上限时删掉最旧的缓存 */
    private static void trimIfNeeded(File dir) {
        try {
            File[] files = dir.listFiles();
            if (files == null || files.length <= MAX_FILES) {
                return;
            }
            Arrays.sort(files, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    return Long.compare(a.lastModified(), b.lastModified());
                }
            });
            for (int i = 0; i < files.length - MAX_FILES; i++) {
                files[i].delete();
            }
        } catch (Throwable ignored) {
        }
    }

    private static String readFile(File file) {
        FileInputStream in = null;
        try {
            in = new FileInputStream(file);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int len;
            while ((len = in.read(buffer)) > 0) {
                out.write(buffer, 0, len);
            }
            return new String(out.toByteArray(), "UTF-8");
        } catch (Throwable th) {
            return "";
        } finally {
            close(in);
        }
    }

    private static void close(java.io.Closeable closeable) {
        try {
            if (closeable != null) {
                closeable.close();
            }
        } catch (Throwable ignored) {
        }
    }
}
