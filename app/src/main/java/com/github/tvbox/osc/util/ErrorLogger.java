package com.github.tvbox.osc.util;

import android.text.TextUtils;

import com.orhanobut.hawk.Hawk;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 错误日志：集中记录"访问失败 / 播放失败 / 下载失败"，
 * 供 设置 - 错误日志 查看，便于定位"为什么打不开"等问题。
 *
 * <p>只保留最近 {@link #MAX_RECORDS} 条，最新的在最前。
 */
public class ErrorLogger {

    /** 网络/接口访问失败 */
    public static final String TYPE_ACCESS = "访问错误";
    /** 播放失败（解析失败、播放超时等） */
    public static final String TYPE_PLAY = "播放错误";
    /** 下载失败 */
    public static final String TYPE_DOWNLOAD = "下载错误";

    private static final String KEY = "error_log_records";
    private static final int MAX_RECORDS = 300;
    private static final int MAX_MESSAGE_LENGTH = 600;

    private ErrorLogger() {
    }

    public static void record(String type, String message) {
        record(type, message, null);
    }

    /**
     * 记录一条错误。type 用本类的常量，message 写清"什么地址/什么原因"。
     */
    public static void record(String type, String message, Throwable th) {
        try {
            String detail = buildMessage(message, th);
            LOG.i("echo-err " + type + " | " + detail);
            JSONArray history = load();
            JSONArray next = new JSONArray();
            JSONObject item = new JSONObject();
            item.put("time", System.currentTimeMillis());
            item.put("type", TextUtils.isEmpty(type) ? "错误" : type);
            item.put("msg", detail);
            next.put(item);
            int limit = Math.min(history.length(), MAX_RECORDS - 1);
            for (int i = 0; i < limit; i++) {
                JSONObject old = history.optJSONObject(i);
                if (old != null) {
                    next.put(old);
                }
            }
            Hawk.put(KEY, next.toString());
        } catch (Throwable ignored) {
        }
    }

    /**
     * 全部日志文本（最新在前），供查看页展示
     */
    public static String dump() {
        StringBuilder builder = new StringBuilder();
        for (String line : lines()) {
            if (builder.length() > 0) {
                builder.append('\n');
            }
            builder.append(line);
        }
        return builder.toString();
    }

    /**
     * 逐行日志文本（最新在前）
     */
    public static List<String> lines() {
        List<String> result = new ArrayList<>();
        try {
            JSONArray array = load();
            SimpleDateFormat format = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault());
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                String time = format.format(new Date(item.optLong("time", System.currentTimeMillis())));
                result.add(time + " [" + item.optString("type", "") + "] " + item.optString("msg", ""));
            }
        } catch (Throwable ignored) {
        }
        return result;
    }

    public static int size() {
        try {
            return load().length();
        } catch (Throwable th) {
            return 0;
        }
    }

    public static void clear() {
        try {
            Hawk.put(KEY, "[]");
            LOG.i("echo-err-clear");
        } catch (Throwable ignored) {
        }
    }

    private static String buildMessage(String message, Throwable th) {
        String detail = message == null ? "" : message.trim();
        if (th != null) {
            String tail = th.getClass().getSimpleName()
                    + (TextUtils.isEmpty(th.getMessage()) ? "" : (": " + th.getMessage()));
            detail = TextUtils.isEmpty(detail) ? tail : (detail + " | " + tail);
        }
        if (TextUtils.isEmpty(detail)) {
            detail = "未知错误";
        }
        if (detail.length() > MAX_MESSAGE_LENGTH) {
            detail = detail.substring(0, MAX_MESSAGE_LENGTH) + "...";
        }
        return detail;
    }

    private static JSONArray load() {
        try {
            String json = Hawk.get(KEY, "[]");
            if (TextUtils.isEmpty(json)) {
                return new JSONArray();
            }
            return new JSONArray(json);
        } catch (Throwable th) {
            return new JSONArray();
        }
    }
}
