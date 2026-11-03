package com.github.tvbox.osc.util.download;

import android.text.TextUtils;

import com.github.catvod.crawler.Spider;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.util.DefaultConfig;
import com.github.tvbox.osc.util.OkGoHelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.Iterator;
import java.util.concurrent.TimeUnit;

import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 把"某一集"的站点播放标识解析成可下载的直链。
 *
 * <p>解析链路与 {@code PlayFragment} 保持一致：
 * <ul>
 *     <li>type 3(爬虫 jar/js/py)：调用 {@link Spider#playerContent}</li>
 *     <li>type 0/1(api/json 源)：拼接 playUrl 前缀 + 播放标识</li>
 *     <li>type 4(播放接口)：请求 api?play=xx&amp;flag=xx</li>
 * </ul>
 * 返回结果里 {@link Target#needParse} 为 true 表示该线路必须经过解析(嗅探)才能拿到视频，
 * 这种线路无法直接下载，会给出提示。
 */
public class PlayUrlResolver {

    private static final String DEFAULT_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/138.0.0.0 Safari/537.36";

    private static OkHttpClient fallbackClient;

    public static class Target {
        public String url = "";
        public HashMap<String, String> headers = new HashMap<>();
        public boolean needParse;
        public String message = "";
    }

    private PlayUrlResolver() {
    }

    public static Target resolve(String sourceKey, String playFlag, String pageUrl) {
        Target target = new Target();
        try {
            SourceBean sourceBean = ApiConfig.get().getSource(sourceKey);
            if (sourceBean == null) {
                target.message = "未找到该播放源";
                return target;
            }
            int type = sourceBean.getType();
            if (type == 3) {
                Spider spider = ApiConfig.get().getCSP(sourceBean);
                if (spider == null) {
                    target.message = "该源爬虫未就绪";
                    return target;
                }
                String json = spider.playerContent(playFlag, pageUrl, ApiConfig.get().getVipParseFlags());
                if (TextUtils.isEmpty(json)) {
                    target.message = "该集未获取到播放地址";
                    return target;
                }
                parsePlayerJson(target, new JSONObject(json));
            } else if (type == 0 || type == 1) {
                target.url = sourceBean.getPlayerUrl().trim() + pageUrl;
                if (!looksDownloadable(target.url)) {
                    target.needParse = true;
                    target.message = "该线路需要解析后才能播放，暂不支持下载";
                }
            } else if (type == 4) {
                String json = requestPlayApi(sourceBean.getApi(), sourceBean.getExt(), pageUrl, playFlag);
                if (TextUtils.isEmpty(json)) {
                    target.message = "该集未获取到播放地址";
                    return target;
                }
                parsePlayerJson(target, new JSONObject(json));
            } else {
                target.message = "该类型播放源暂不支持下载";
            }
        } catch (Throwable th) {
            target.message = "解析播放地址失败：" + readableMessage(th);
        }
        if (!TextUtils.isEmpty(target.url) && target.headers.isEmpty()) {
            target.headers.put("User-Agent", DEFAULT_UA);
        }
        return target;
    }

    public static String headersToJson(HashMap<String, String> headers) {
        if (headers == null || headers.isEmpty()) {
            return "";
        }
        JSONObject object = new JSONObject();
        for (String key : headers.keySet()) {
            try {
                object.put(key, headers.get(key));
            } catch (Throwable ignored) {
            }
        }
        return object.toString();
    }

    public static HashMap<String, String> jsonToHeaders(String json) {
        HashMap<String, String> headers = new HashMap<>();
        if (TextUtils.isEmpty(json)) {
            return headers;
        }
        try {
            JSONObject object = new JSONObject(json);
            Iterator<String> keys = object.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                headers.put(key, object.optString(key, ""));
            }
        } catch (Throwable ignored) {
        }
        return headers;
    }

    private static void parsePlayerJson(Target target, JSONObject object) {
        if (object == null) {
            target.message = "该集未获取到播放地址";
            return;
        }
        String playUrlPrefix = object.optString("playUrl", "");
        String url = object.optString("url", "");
        if (url.startsWith("[")) {
            try {
                JSONArray array = new JSONArray(url);
                url = array.length() > 0 ? array.optString(0, "") : "";
            } catch (Throwable ignored) {
            }
        }
        String msg = object.optString("msg", "");
        if (TextUtils.isEmpty(url)) {
            target.needParse = true;
            target.message = TextUtils.isEmpty(msg) ? "该线路需要解析后才能播放，暂不支持下载" : msg;
            return;
        }
        target.url = playUrlPrefix + url;
        target.headers = readHeaders(object);
        boolean parse = object.optString("parse", "1").equals("1");
        boolean jx = object.optString("jx", "0").equals("1");
        if ((parse || jx) && !looksDownloadable(target.url)) {
            target.needParse = true;
            target.message = "该线路需要解析后才能播放，暂不支持下载";
        }
    }

    private static boolean looksDownloadable(String url) {
        if (TextUtils.isEmpty(url)) {
            return false;
        }
        return url.contains(".m3u8") || DefaultConfig.isVideoFormat(url);
    }

    private static HashMap<String, String> readHeaders(JSONObject object) {
        HashMap<String, String> headers = new HashMap<>();
        appendHeaders(headers, object.opt("header"));
        appendHeaders(headers, object.opt("headers"));
        return headers;
    }

    private static void appendHeaders(HashMap<String, String> headers, Object rawHeaders) {
        if (rawHeaders == null || rawHeaders == JSONObject.NULL) {
            return;
        }
        try {
            JSONObject json = null;
            if (rawHeaders instanceof JSONObject) {
                json = (JSONObject) rawHeaders;
            } else if (rawHeaders instanceof String) {
                String text = ((String) rawHeaders).trim();
                if (!TextUtils.isEmpty(text)) {
                    json = new JSONObject(text);
                }
            }
            if (json == null) {
                return;
            }
            Iterator<String> keys = json.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                if (!TextUtils.isEmpty(key)) {
                    headers.put(key, json.optString(key, ""));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static String requestPlayApi(String api, String ext, String pageUrl, String playFlag) {
        if (TextUtils.isEmpty(api)) {
            return "";
        }
        Response response = null;
        try {
            HttpUrl httpUrl = HttpUrl.parse(api);
            if (httpUrl == null) {
                return "";
            }
            HttpUrl.Builder builder = httpUrl.newBuilder()
                    .addQueryParameter("play", pageUrl)
                    .addQueryParameter("flag", playFlag);
            if (!TextUtils.isEmpty(ext)) {
                builder.addQueryParameter("extend", ext);
            }
            Request request = new Request.Builder().url(builder.build()).build();
            response = client().newCall(request).execute();
            ResponseBody body = response.body();
            return body == null ? "" : body.string();
        } catch (Throwable th) {
            th.printStackTrace();
            return "";
        } finally {
            if (response != null) {
                try {
                    response.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static OkHttpClient client() {
        OkHttpClient base = OkGoHelper.getDefaultClient();
        if (base != null) {
            return base;
        }
        if (fallbackClient == null) {
            fallbackClient = new OkHttpClient.Builder()
                    .connectTimeout(15, TimeUnit.SECONDS)
                    .readTimeout(20, TimeUnit.SECONDS)
                    .build();
        }
        return fallbackClient;
    }

    private static String readableMessage(Throwable th) {
        String message = th.getMessage();
        return TextUtils.isEmpty(message) ? th.toString() : message;
    }
}
