package com.github.tvbox.osc.util;

import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import com.github.catvod.net.OkHttp;
import com.github.tvbox.osc.bean.SourceItem;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 源可用性校验：并发探测点播源/直播源是否可访问且内容有效。
 *
 * 判定规则：
 * - 点播源：能取到内容且看起来是 TVBox JSON 配置 / 苹果CMS XML / 多仓 txt 列表；
 * - 直播源：能取到内容，且频道数不少于 {@link #MIN_LIVE_CHANNELS}（只有 1 个频道的源视为无效）。
 */
public class SourceVerifier {

    /** 直播源至少需要包含的频道数，少于该值视为无效源 */
    public static final int MIN_LIVE_CHANNELS = 2;

    /** 单个源的最长等待时间(毫秒) */
    private static final long TIMEOUT_MS = 10000;
    /** 并发数，避免同时发出几十个请求 */
    private static final int THREADS = 8;

    /** 校验结果 */
    public static class Result {
        /** 参与校验的源总数 */
        public int total;
        /** 可用(保留)的源数量 */
        public int available;
        /** 请求不通的数量 */
        public int unreachable;
        /** 直播源频道数不足的数量 */
        public int tooFewChannels;
        /** 需要删除的源地址 */
        public final List<String> badUrls = new ArrayList<>();

        public boolean hasBad() {
            return !badUrls.isEmpty();
        }
    }

    public interface Callback {
        /** 已校验数量变化(主线程回调) */
        void onProgress(int checked, int total);

        /** 校验结束(主线程回调) */
        void onFinish(Result result);
    }

    private SourceVerifier() {
    }

    public static void verify(final List<SourceItem> items, final Callback callback) {
        final List<SourceItem> targets = new ArrayList<>();
        if (items != null) {
            for (SourceItem item : items) {
                //clan:// 等本地地址无法通过 HTTP 校验，保持原样
                if (item != null && item.getUrl().startsWith("http")) {
                    targets.add(item);
                }
            }
        }
        final int total = targets.size();
        final Result result = new Result();
        result.total = total;
        if (total == 0) {
            post(new Runnable() {
                @Override
                public void run() {
                    if (callback != null) {
                        callback.onFinish(result);
                    }
                }
            });
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                final ExecutorService pool = Executors.newFixedThreadPool(Math.min(THREADS, total));
                final AtomicInteger checked = new AtomicInteger();
                final AtomicInteger available = new AtomicInteger();
                final AtomicInteger unreachable = new AtomicInteger();
                final AtomicInteger tooFew = new AtomicInteger();
                final List<String> badUrls = Collections.synchronizedList(new ArrayList<String>());
                final CountDownLatch latch = new CountDownLatch(total);
                for (final SourceItem item : targets) {
                    pool.execute(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                String content = fetch(item);
                                if (TextUtils.isEmpty(content)) {
                                    unreachable.incrementAndGet();
                                    badUrls.add(item.getUrl());
                                } else if (item.isLive() && countLiveChannels(content) < MIN_LIVE_CHANNELS) {
                                    tooFew.incrementAndGet();
                                    badUrls.add(item.getUrl());
                                } else if (!item.isLive() && !isVodConfig(content)) {
                                    unreachable.incrementAndGet();
                                    badUrls.add(item.getUrl());
                                } else {
                                    available.incrementAndGet();
                                }
                            } catch (Throwable th) {
                                unreachable.incrementAndGet();
                                badUrls.add(item.getUrl());
                            } finally {
                                final int done = checked.incrementAndGet();
                                post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (callback != null) {
                                            callback.onProgress(done, total);
                                        }
                                    }
                                });
                                latch.countDown();
                            }
                        }
                    });
                }
                pool.shutdown();
                try {
                    latch.await();
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                result.available = available.get();
                result.unreachable = unreachable.get();
                result.tooFewChannels = tooFew.get();
                result.badUrls.addAll(badUrls);
                post(new Runnable() {
                    @Override
                    public void run() {
                        if (callback != null) {
                            callback.onFinish(result);
                        }
                    }
                });
            }
        }, "source-verifier").start();
    }

    /**
     * 拉取源内容：只有 HTTP 2xx 才算拉取成功，
     * 404/500 等错误响应体(往往是错误页)不能算"可用"，否则校验删不掉失效源。
     */
    private static String fetch(SourceItem item) {
        return fetch(item, 0);
    }

    private static String fetch(SourceItem item, long timeoutMs) {
        okhttp3.Response response = null;
        try {
            String url = SourceStore.toAsciiUrl(item.getUrl());
            okhttp3.Request request = new okhttp3.Request.Builder().url(url).build();
            okhttp3.OkHttpClient client = timeoutMs > 0 ? OkHttp.client(timeoutMs) : OkHttp.client();
            response = client.newCall(request).execute();
            if (!response.isSuccessful() || response.body() == null) {
                return "";
            }
            String content = response.body().string();
            return content == null ? "" : content.trim();
        } catch (Throwable th) {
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

    /**
     * 单个源的同步探测（供启动自动选源/故障切换按顺序逐个调用）。
     *
     * <p>判定标准与批量校验一致：点播源必须能拉取到合法配置内容；
     * 直播源必须能拉取到且频道数不少于 {@link #MIN_LIVE_CHANNELS}。
     * 非 http 地址(clan:// 等本地地址)无法探测，直接视为可用。
     *
     * @param item      待探测源
     * @param timeoutMs 连接/读取/写入超时(毫秒)，&lt;=0 使用默认超时
     * @return 是否可用
     */
    public static boolean probe(SourceItem item, long timeoutMs) {
        if (item == null || TextUtils.isEmpty(item.getUrl())) {
            return false;
        }
        if (!item.getUrl().startsWith("http")) {
            return true;
        }
        try {
            String content = fetch(item, timeoutMs);
            if (TextUtils.isEmpty(content)) {
                return false;
            }
            if (item.isLive()) {
                return countLiveChannels(content) >= MIN_LIVE_CHANNELS;
            }
            return isVodConfig(content);
        } catch (Throwable th) {
            return false;
        }
    }

    /**
     * 点播源内容判定：TVBox JSON 配置 / 苹果CMS XML / 多仓 txt 列表。
     *
     * <p>这里刻意从严：错误页、域名停放页、登录页都会被判为无效，
     * 这样"拉取失败"的源在校验时才会被剔除。
     */
    private static boolean isVodConfig(String text) {
        if (TextUtils.isEmpty(text)) {
            return false;
        }
        String lower = text.toLowerCase();
        //明显的网页/错误页直接判失败
        if (lower.contains("<html") || lower.contains("<!doctype") || lower.contains("<head>")
                || lower.contains("page not found") || lower.contains("domain for sale")
                || lower.contains("域名") && lower.contains("出售")) {
            return false;
        }
        if (text.contains("\"sites\"") || text.contains("\"urls\"") || text.contains("\"lives\"")) {
            return true;
        }
        if (text.startsWith("<?xml") || text.contains("<rss") || text.contains("<channel")
                || text.contains("vod_")) {
            return true;
        }
        if (text.startsWith("{")) {
            //纯 JSON：至少要像配置对象(含 "key": 结构)
            return text.contains("\":") && text.length() > 20;
        }
        if (text.startsWith("[")) {
            return text.length() > 20 && text.contains("http");
        }
        //多仓 txt：至少两行 http 地址
        return countHttpLines(text) >= 2;
    }

    /**
     * 统计以 http 开头的行数(多仓 txt 列表特征)
     */
    private static int countHttpLines(String text) {
        int count = 0;
        for (String raw : text.split("\n")) {
            String line = raw.trim().toLowerCase();
            if (line.startsWith("http://") || line.startsWith("https://")) {
                count++;
                if (count >= 2) {
                    return count;
                }
            }
        }
        return count;
    }

    /**
     * 统计直播源里的频道数量，兼容 m3u/m3u8 与 TVBox txt 两种格式。
     */
    public static int countLiveChannels(String content) {
        if (TextUtils.isEmpty(content)) {
            return 0;
        }
        int count = 0;
        for (String raw : content.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            //m3u: 每个频道一行 #EXTINF
            if (line.startsWith("#EXTINF")) {
                count++;
                continue;
            }
            //#EXTM3U / #genre# / 其它注释行
            if (line.startsWith("#")) {
                continue;
            }
            //txt: 频道名,播放地址
            int comma = line.indexOf(',');
            if (comma > 0 && comma < line.length() - 1) {
                String url = line.substring(comma + 1).trim();
                if (isPlayUrl(url)) {
                    count++;
                }
                continue;
            }
            if (isPlayUrl(line)) {
                count++;
            }
        }
        return count;
    }

    private static boolean isPlayUrl(String url) {
        if (TextUtils.isEmpty(url)) {
            return false;
        }
        String u = url.toLowerCase();
        return u.startsWith("http://")
                || u.startsWith("https://")
                || u.startsWith("rtmp://")
                || u.startsWith("rtsp://")
                || u.startsWith("rtp://")
                || u.startsWith("udp://")
                || u.startsWith("m3u8")
                || u.contains(".m3u8")
                || u.contains(".flv");
    }

    private static void post(Runnable runnable) {
        new Handler(Looper.getMainLooper()).post(runnable);
    }
}
