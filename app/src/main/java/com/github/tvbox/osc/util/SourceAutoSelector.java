package com.github.tvbox.osc.util;

import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import com.github.tvbox.osc.bean.SourceItem;
import com.orhanobut.hawk.Hawk;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * 点播源/直播源启动自动选择与故障切换。
 *
 * <p>规则：
 * <ol>
 *     <li><b>首次安装</b>：点播源默认"饭太硬"、直播源默认"游魂"，按内置源列表顺序探测，
 *     不通则依次向后切换，直到找到可用的点播源与直播源；</li>
 *     <li><b>第二次及以后开机</b>：优先使用上次成功使用的源(持久化在
 *     {@link HawkConfig#API_URL} / {@link HawkConfig#LIVE_API_URL} 与
 *     {@link HawkConfig#SOURCE_VOD_LAST} / {@link HawkConfig#SOURCE_LIVE_LAST})；</li>
 *     <li><b>手动选择优先</b>：用户手动切换点播源/直播源后记录到
 *     {@link HawkConfig#SOURCE_VOD_MANUAL} / {@link HawkConfig#SOURCE_LIVE_MANUAL}，
 *     之后每次启动都优先探测该手动选择；只有它不可用时才自动切换到其他可用源，
 *     且不会覆盖手动选择记录（手动源恢复后下次启动会重新优先使用它）。</li>
 * </ol>
 *
 * <p>检测与切换规则：
 * <ul>
 *     <li>每个源探测超时 {@link #PROBE_TIMEOUT_MS}=8 秒（连接/读/写超时），
 *     判定标准复用 {@link SourceVerifier#probe(SourceItem, long)}：
 *     点播源需返回合法配置内容，直播源需能返回且频道数不少于
 *     {@link SourceVerifier#MIN_LIVE_CHANNELS}；</li>
 *     <li>点播与直播分别按顺序串行探测（两条链路互不阻塞，并行执行）；</li>
 *     <li>候选顺序：手动选择 → 上次使用/上次成功 → 内置默认(饭太硬/游魂) → 内置源列表原顺序；</li>
 *     <li>回退规则：只要有一个候选可用就选用第一个可用源并写回 API_URL/LIVE_API_URL 与 LAST；
 *     若全部不可用，则保留原有(手动/上次)值；若原本为空则写入默认首选地址，交回页面按原有逻辑提示网络错误，
 *     不改写手动选择记录。</li>
 * </ul>
 */
public class SourceAutoSelector {

    /** 单个源探测超时(毫秒) */
    public static final long PROBE_TIMEOUT_MS = 8000L;
    /** 首次安装默认点播源关键词 */
    public static final String DEFAULT_VOD_KEYWORD = "饭太硬";
    /** 首次安装默认直播源关键词 */
    public static final String DEFAULT_LIVE_KEYWORD = "游魂";

    public interface Callback {
        void onDone(Result result);
    }

    public static class Result {
        public String vodUrl = "";
        public String liveUrl = "";
        public String vodName = "";
        public String liveName = "";
        public boolean vodAvailable;
        public boolean liveAvailable;
        /** 本次启动是否发生了自动切换(原来已有选择且换成了别的可用源) */
        public boolean vodSwitched;
        public boolean liveSwitched;
        /** 启动前是否没有保存过点播/直播源(首次安装) */
        public boolean vodFirstBoot;
        public boolean liveFirstBoot;
    }

    private static class Selection {
        String url = "";
        String name = "";
        boolean available;
        boolean switched;
        boolean firstBoot;
        boolean manualUsed;
    }

    private SourceAutoSelector() {
    }

    /**
     * 后台异步执行自动选源(点播和直播并行探测)，完成后主线程回调。
     */
    public static void bootstrapAsync(final Callback callback) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Result result = bootstrap();
                post(new Runnable() {
                    @Override
                    public void run() {
                        if (callback != null) {
                            callback.onDone(result);
                        }
                    }
                });
            }
        }, "source-auto-selector").start();
    }

    /**
     * 仅异步探测点播源；回调返回 Result 中的点播字段。
     * 供首页启动使用：点播源探测完成后即可显示首页，不必等待直播源。
     */
    public static void bootstrapVodAsync(final Callback callback) {
        bootstrapTypeAsync(SourceItem.TYPE_VOD, callback);
    }

    /**
     * 仅异步探测直播源，供后台静默执行(不阻塞首页、不弹出提示)。
     */
    public static void bootstrapLiveAsync(final Callback callback) {
        bootstrapTypeAsync(SourceItem.TYPE_LIVE, callback);
    }

    private static void bootstrapTypeAsync(final int type, final Callback callback) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Result result = new Result();
                try {
                    Selection selection = resolve(type);
                    if (selection != null) {
                        if (type == SourceItem.TYPE_VOD) {
                            result.vodUrl = selection.url;
                            result.vodName = selection.name;
                            result.vodAvailable = selection.available;
                            result.vodSwitched = selection.switched;
                            result.vodFirstBoot = selection.firstBoot;
                        } else {
                            result.liveUrl = selection.url;
                            result.liveName = selection.name;
                            result.liveAvailable = selection.available;
                            result.liveSwitched = selection.switched;
                            result.liveFirstBoot = selection.firstBoot;
                        }
                    }
                } catch (Throwable th) {
                    LOG.i("echo-source-bootstrap-error:" + th.getMessage());
                }
                post(new Runnable() {
                    @Override
                    public void run() {
                        if (callback != null) {
                            callback.onDone(result);
                        }
                    }
                });
            }
        }, "source-auto-selector-" + (type == SourceItem.TYPE_VOD ? "vod" : "live")).start();
    }

    /**
     * 同步执行自动选源。点播与直播分别用独立线程探测，二者互不阻塞。
     */
    public static Result bootstrap() {
        Result result = new Result();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Selection> vodFuture = pool.submit(new Callable<Selection>() {
                @Override
                public Selection call() {
                    return resolve(SourceItem.TYPE_VOD);
                }
            });
            Future<Selection> liveFuture = pool.submit(new Callable<Selection>() {
                @Override
                public Selection call() {
                    return resolve(SourceItem.TYPE_LIVE);
                }
            });
            Selection vod = safeGet(vodFuture);
            Selection live = safeGet(liveFuture);
            if (vod != null) {
                result.vodUrl = vod.url;
                result.vodName = vod.name;
                result.vodAvailable = vod.available;
                result.vodSwitched = vod.switched;
                result.vodFirstBoot = vod.firstBoot;
            }
            if (live != null) {
                result.liveUrl = live.url;
                result.liveName = live.name;
                result.liveAvailable = live.available;
                result.liveSwitched = live.switched;
                result.liveFirstBoot = live.firstBoot;
            }
        } finally {
            pool.shutdownNow();
        }
        LOG.i("echo-source-bootstrap: vod=" + result.vodName + "/" + result.vodAvailable
                + " live=" + result.liveName + "/" + result.liveAvailable);
        return result;
    }

    private static Selection safeGet(Future<Selection> future) {
        try {
            return future.get();
        } catch (Throwable th) {
            LOG.i("echo-source-bootstrap-error:" + th.getMessage());
            return null;
        }
    }

    /**
     * 解析某一种类型(点播/直播)的源：按候选顺序探测，首个可用即采用并持久化。
     */
    private static Selection resolve(int type) {
        boolean isVod = type == SourceItem.TYPE_VOD;
        String currentKey = isVod ? HawkConfig.API_URL : HawkConfig.LIVE_API_URL;
        String manualKey = isVod ? HawkConfig.SOURCE_VOD_MANUAL : HawkConfig.SOURCE_LIVE_MANUAL;
        String lastKey = isVod ? HawkConfig.SOURCE_VOD_LAST : HawkConfig.SOURCE_LIVE_LAST;
        String defaultKeyword = isVod ? DEFAULT_VOD_KEYWORD : DEFAULT_LIVE_KEYWORD;

        String manual = safeString(Hawk.get(manualKey, ""));
        String current = safeString(Hawk.get(currentKey, ""));
        String last = safeString(Hawk.get(lastKey, ""));

        List<SourceItem> builtin = SourceStore.getBuiltinByType(type);
        SourceItem defaultItem = findDefaultItem(builtin, defaultKeyword);

        List<SourceItem> candidates = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        // 1. 手动选择优先
        addCandidate(candidates, seen, manual, "手动选择", type, builtin);
        // 2. 上次使用 / 上次成功
        addCandidate(candidates, seen, current, findNameByUrl(builtin, current, "上次使用"), type, builtin);
        addCandidate(candidates, seen, last, findNameByUrl(builtin, last, "上次成功"), type, builtin);
        // 3. 内置默认首选(饭太硬/游魂)
        if (defaultItem != null) {
            addCandidate(candidates, seen, defaultItem.getUrl(), defaultItem.getName(), type, builtin);
        }
        // 4. 内置源列表原顺序
        for (SourceItem item : builtin) {
            if (item != null) {
                addCandidate(candidates, seen, item.getUrl(), item.getName(), type, builtin);
            }
        }

        Selection selection = new Selection();
        selection.firstBoot = TextUtils.isEmpty(current) && TextUtils.isEmpty(manual) && TextUtils.isEmpty(last);

        SourceItem chosen = null;
        for (SourceItem candidate : candidates) {
            if (SourceVerifier.probe(candidate, PROBE_TIMEOUT_MS)) {
                chosen = candidate;
                break;
            }
        }

        if (chosen != null) {
            String url = chosen.getUrl();
            selection.url = url;
            selection.name = chosen.getName();
            selection.available = true;
            selection.switched = !TextUtils.isEmpty(current) && !url.equals(current);
            selection.manualUsed = !TextUtils.isEmpty(manual) && url.equals(manual);
            // 写回当前生效源与上次成功记录；不覆盖手动选择记录(manual 恢复后下次启动仍然优先)
            Hawk.put(currentKey, url);
            Hawk.put(lastKey, url);
            LOG.i("echo-source-picked:" + (isVod ? "vod" : "live") + " " + selection.name
                    + " switched=" + selection.switched + " manual=" + selection.manualUsed);
        } else {
            // 全部不可用时回退：保留已有(手动/上次)值；若原本为空则写入默认首选地址
            String fallback = current;
            if (TextUtils.isEmpty(fallback)) {
                fallback = manual;
            }
            if (TextUtils.isEmpty(fallback) && defaultItem != null) {
                fallback = defaultItem.getUrl();
            }
            if (TextUtils.isEmpty(fallback) && !builtin.isEmpty()) {
                fallback = builtin.get(0).getUrl();
            }
            selection.url = fallback;
            selection.name = findNameByUrl(builtin, fallback, defaultItem != null ? defaultItem.getName() : "默认源");
            selection.available = false;
            selection.switched = false;
            if (TextUtils.isEmpty(current) && !TextUtils.isEmpty(fallback)) {
                Hawk.put(currentKey, fallback);
            }
            LOG.i("echo-source-fallback:" + (isVod ? "vod" : "live") + " all unavailable, keep=" + selection.name);
        }
        return selection;
    }

    /**
     * 运行时故障切换：当前正在使用的源(通常手动选择或上次成功的源)拉取/解析失败时调用。
     *
     * <p>按与启动相同的优先级顺序（手动 → 上次 → 内置默认 → 内置列表顺序）
     * 跳过失败地址和本次已经尝试过的地址，逐个同步探测，返回第一个可用源。
     * 持久化由调用方通过 {@link #applyAutoChoice(int, SourceItem)} 完成，
     * 不会改写手动选择记录。
     *
     * @param type         源类型
     * @param failedUrl    刚刚失败的地址
     * @param excludedUrls 本次已尝试/已失败的地址集合(会被加入 failedUrl)
     * @return 下一个可用源；没有则返回 null
     */
    public static SourceItem findNextAvailable(int type, String failedUrl, Set<String> excludedUrls) {
        boolean isVod = type == SourceItem.TYPE_VOD;
        String currentKey = isVod ? HawkConfig.API_URL : HawkConfig.LIVE_API_URL;
        String manualKey = isVod ? HawkConfig.SOURCE_VOD_MANUAL : HawkConfig.SOURCE_LIVE_MANUAL;
        String lastKey = isVod ? HawkConfig.SOURCE_VOD_LAST : HawkConfig.SOURCE_LIVE_LAST;
        String defaultKeyword = isVod ? DEFAULT_VOD_KEYWORD : DEFAULT_LIVE_KEYWORD;

        String manual = safeString(Hawk.get(manualKey, ""));
        String current = safeString(Hawk.get(currentKey, ""));
        String last = safeString(Hawk.get(lastKey, ""));
        List<SourceItem> builtin = SourceStore.getBuiltinByType(type);
        SourceItem defaultItem = findDefaultItem(builtin, defaultKeyword);

        List<SourceItem> candidates = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        addCandidate(candidates, seen, manual, "手动选择", type, builtin);
        addCandidate(candidates, seen, current, findNameByUrl(builtin, current, "上次使用"), type, builtin);
        addCandidate(candidates, seen, last, findNameByUrl(builtin, last, "上次成功"), type, builtin);
        if (defaultItem != null) {
            addCandidate(candidates, seen, defaultItem.getUrl(), defaultItem.getName(), type, builtin);
        }
        for (SourceItem item : builtin) {
            if (item != null) {
                addCandidate(candidates, seen, item.getUrl(), item.getName(), type, builtin);
            }
        }

        Set<String> skipped = new HashSet<>();
        if (excludedUrls != null) {
            for (String url : excludedUrls) {
                String key = normalizeUrl(url);
                if (!key.isEmpty()) {
                    skipped.add(key);
                }
            }
        }
        String failedKey = normalizeUrl(failedUrl);
        if (!failedKey.isEmpty()) {
            skipped.add(failedKey);
        }
        for (SourceItem candidate : candidates) {
            String key = normalizeUrl(candidate.getUrl());
            if (skipped.contains(key)) {
                continue;
            }
            if (excludedUrls != null) {
                excludedUrls.add(candidate.getUrl());
            }
            if (SourceVerifier.probe(candidate, PROBE_TIMEOUT_MS)) {
                LOG.i("echo-source-next:" + (isVod ? "vod" : "live") + " " + candidate.getName());
                return candidate;
            }
            skipped.add(key);
        }
        return null;
    }

    /**
     * 运行时故障切换：把自动选中的源写为当前生效源和上次成功源(不覆盖手动优先项)。
     */
    public static String applyAutoChoice(int type, SourceItem chosen) {
        if (chosen == null || TextUtils.isEmpty(chosen.getUrl())) {
            return "";
        }
        boolean isVod = type == SourceItem.TYPE_VOD;
        String url = chosen.getUrl();
        Hawk.put(isVod ? HawkConfig.API_URL : HawkConfig.LIVE_API_URL, url);
        Hawk.put(isVod ? HawkConfig.SOURCE_VOD_LAST : HawkConfig.SOURCE_LIVE_LAST, url);
        LOG.i("echo-source-auto-switch:" + (isVod ? "vod" : "live") + " " + chosen.getName() + " -> " + url);
        return url;
    }

    private static String normalizeUrl(String url) {
        return url == null ? "" : url.trim().toLowerCase(Locale.US);
    }

    /** 找到内置默认首选：名称包含关键词的第一条，否则取列表第一条 */
    private static SourceItem findDefaultItem(List<SourceItem> builtin, String keyword) {
        if (builtin == null || builtin.isEmpty()) {
            return null;
        }
        for (SourceItem item : builtin) {
            if (item != null && item.getName().contains(keyword)) {
                return item;
            }
        }
        return builtin.get(0);
    }

    private static void addCandidate(List<SourceItem> out, Set<String> seen, String url, String name,
                                     int type, List<SourceItem> builtin) {
        String value = safeString(url);
        if (value.isEmpty()) {
            return;
        }
        String key = value.trim().toLowerCase(Locale.US);
        if (!seen.add(key)) {
            return;
        }
        String displayName = safeString(name);
        if (displayName.isEmpty()) {
            displayName = findNameByUrl(builtin, value, value);
        }
        out.add(new SourceItem(displayName, value, type, "auto"));
    }

    private static String findNameByUrl(List<SourceItem> builtin, String url, String fallback) {
        String target = safeString(url);
        if (!target.isEmpty() && builtin != null) {
            for (SourceItem item : builtin) {
                if (item != null && target.equalsIgnoreCase(item.getUrl())) {
                    return item.getName();
                }
            }
        }
        return fallback;
    }

    private static String safeString(String value) {
        return value == null ? "" : value.trim();
    }

    /**
     * 用户手动选择点播源：写入当前生效地址，并设为优先项(下次启动优先探测它)。
     */
    public static void setManualVod(String url) {
        String value = safeString(url);
        Hawk.put(HawkConfig.API_URL, value);
        Hawk.put(HawkConfig.SOURCE_VOD_MANUAL, value);
        if (!value.isEmpty()) {
            Hawk.put(HawkConfig.SOURCE_VOD_LAST, value);
        }
    }

    /**
     * 用户手动选择直播源：写入当前生效地址，并设为优先项。
     */
    public static void setManualLive(String url) {
        String value = safeString(url);
        Hawk.put(HawkConfig.LIVE_API_URL, value);
        Hawk.put(HawkConfig.SOURCE_LIVE_MANUAL, value);
        if (!value.isEmpty()) {
            Hawk.put(HawkConfig.SOURCE_LIVE_LAST, value);
        }
    }

    private static void post(Runnable runnable) {
        new Handler(Looper.getMainLooper()).post(runnable);
    }
}
