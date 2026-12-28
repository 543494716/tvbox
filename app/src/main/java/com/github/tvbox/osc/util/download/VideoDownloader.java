package com.github.tvbox.osc.util.download;

import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.widget.Toast;

import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.bean.DownloadTask;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.OkGoHelper;
import com.github.tvbox.osc.util.cache.VodCacheManager;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import okhttp3.Headers;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 视频下载引擎。
 *
 * <p>支持：
 * <ul>
 *     <li>普通直链(mp4/flv/ts...)：按 Range 断点续传</li>
 *     <li>HLS(m3u8)：自动选码率最高的子列表，逐分片下载并合并为一个 .ts，
 *     支持 AES-128 分片解密</li>
 *     <li>同时下载任务数可调(设置-同时下载任务数 1~5，默认 2)，超出名额的任务排队；
 *     单个任务内部分片串行</li>
 * </ul>
 */
public class VideoDownloader {

    private static final String TAG = "echo-download";
    private static final long PROGRESS_NOTIFY_INTERVAL = 800L;
    private static final int BUFFER_SIZE = 256 * 1024;
    /** 每个下载任务的并发连接数默认值(设置-下载并发数可调 1~8) */
    private static final int DEFAULT_DOWNLOAD_CONCURRENCY = 4;
    /** 并发连接数上限 */
    private static final int MAX_DOWNLOAD_CONCURRENCY = 8;
    /** 同时下载任务数默认值(设置-同时下载任务数可调 1~5) */
    private static final int DEFAULT_DOWNLOAD_TASKS = 2;
    /** 同时下载任务数上限 */
    private static final int MAX_DOWNLOAD_TASKS = 5;

    /**
     * 当前设置的"同时下载任务数"：同时下几集。
     *
     * <p>调小后正在下载的任务不会被中断，新加入的任务排队等待名额；
     * 调大则排队中的任务会立刻占上名额开始下。
     */
    private static int maxDownloadTasks() {
        int value = DEFAULT_DOWNLOAD_TASKS;
        try {
            value = com.orhanobut.hawk.Hawk.get(
                    com.github.tvbox.osc.util.HawkConfig.DOWNLOAD_MAX_TASKS,
                    DEFAULT_DOWNLOAD_TASKS);
        } catch (Throwable ignored) {
        }
        if (value < 1) {
            value = 1;
        }
        if (value > MAX_DOWNLOAD_TASKS) {
            value = MAX_DOWNLOAD_TASKS;
        }
        return value;
    }

    /** 供设置界面显示的当前同时下载任务数 */
    public static int getMaxDownloadTasks() {
        return maxDownloadTasks();
    }

    /**
     * 当前设置的"下载并发数"：每个任务同时开几条连接。
     *
     * <p>很多 CDN/网盘对<b>单条连接</b>限速(常见 1~3MB/s)，而播放器是多连接/多分片并发拉取，
     * 所以会出现"播放 30MB/s、下载只有 2MB/s"。多连接、分片并发都能成倍提速；
     * 设成 1(单连接)最省带宽，但也最慢。
     */
    private static int parallelConnections() {
        int value = DEFAULT_DOWNLOAD_CONCURRENCY;
        try {
            value = com.orhanobut.hawk.Hawk.get(
                    com.github.tvbox.osc.util.HawkConfig.DOWNLOAD_CONCURRENCY,
                    DEFAULT_DOWNLOAD_CONCURRENCY);
        } catch (Throwable ignored) {
        }
        if (value < 1) {
            value = 1;
        }
        if (value > MAX_DOWNLOAD_CONCURRENCY) {
            value = MAX_DOWNLOAD_CONCURRENCY;
        }
        return value;
    }

    /** 供设置界面显示的当前并发数 */
    public static int getDownloadConcurrency() {
        return parallelConnections();
    }
    /** 小于该大小不做分段(分段收益低，还要多一次探测请求) */
    private static final long FILE_PARALLEL_MIN_SIZE = 16L * 1024 * 1024;
    /** 单个分段下载失败时的重试次数 */
    private static final int PART_MAX_RETRY = 4;
    /** 分段续传时往回退的字节数(避免上次"写了但没落盘"的位置留空洞) */
    private static final long RESUME_BACKOFF = 1024L * 1024L;
    private static final int MAX_SEGMENTS = 20000;
    private static final String DEFAULT_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/138.0.0.0 Safari/537.36";

    private static VideoDownloader instance;

    /** 任务线程池：线程数按上限开，真正的"同时下载任务数"由调度器按 1 秒粒度检查后再派发 */
    private final ExecutorService pool = Executors.newFixedThreadPool(MAX_DOWNLOAD_TASKS);
    /** 当前真正在下载的任务数 */
    private final java.util.concurrent.atomic.AtomicInteger runningTaskCount =
            new java.util.concurrent.atomic.AtomicInteger();
    /** 下载调度锁：待执行队列、手动优先调度、执行令牌都在它保护下 */
    private final Object schedulerLock = new Object();
    /** 待调度的任务(状态为 RUNNING 但还没占到下载名额)；手动下载排在最前面 */
    private final List<DownloadTask> pendingTasks = new ArrayList<>();
    private final Set<String> runningIds = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    /** 每个任务当前有效的执行令牌：暂停/重开时会更换，旧 worker 据此自行退出不会再写文件 */
    private final Map<String, Long> runTokens = new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong tokenSeq =
            new java.util.concurrent.atomic.AtomicLong();
    private final OkHttpClient client;

    private VideoDownloader() {
        OkHttpClient base = OkGoHelper.getDefaultClient();
        if (base != null) {
            client = base.newBuilder()
                    .connectTimeout(20, TimeUnit.SECONDS)
                    .readTimeout(30, TimeUnit.SECONDS)
                    .writeTimeout(30, TimeUnit.SECONDS)
                    .build();
        } else {
            client = new OkHttpClient.Builder()
                    .connectTimeout(20, TimeUnit.SECONDS)
                    .readTimeout(30, TimeUnit.SECONDS)
                    .writeTimeout(30, TimeUnit.SECONDS)
                    .build();
        }
    }

    public static synchronized VideoDownloader get() {
        if (instance == null) {
            instance = new VideoDownloader();
        }
        return instance;
    }

    /**
     * 创建一个下载任务(未入队)
     */
    public DownloadTask createTask(String sourceKey, String playFlag, String title, String episode, String pageUrl) {
        DownloadTask task = new DownloadTask();
        task.id = UUID.randomUUID().toString().replace("-", "");
        task.sourceKey = sourceKey == null ? "" : sourceKey;
        task.playFlag = playFlag == null ? "" : playFlag;
        task.title = title == null ? "" : title;
        task.episode = episode == null ? "" : episode;
        task.pageUrl = pageUrl == null ? "" : pageUrl;
        return task;
    }

    /**
     * 加入任务列表并开始下载
     */
    public void enqueue(DownloadTask task) {
        if (task == null) {
            return;
        }
        DownloadStore.get().add(task);
        start(task);
    }

    public void start(DownloadTask task) {
        if (task == null || task.isDone()) {
            return;
        }
        synchronized (schedulerLock) {
            Long token = runTokens.get(task.id);
            if (token != null && task.status == DownloadTask.STATUS_RUNNING) {
                //本来就在下
                return;
            }
            if (task.status != DownloadTask.STATUS_RUNNING) {
                //失败/暂停后重新开始：允许再次尝试解析/嗅探拿直链
                task.sniffTried = false;
            }
            task.status = DownloadTask.STATUS_RUNNING;
            task.message = "";
            if (!pendingTasks.contains(task)) {
                pendingTasks.add(task);
            }
            dispatchLocked();
        }
        DownloadStore.get().update(task);
    }

    /** 取出下一个可调度的任务：手动下载优先，其次按加入顺序的自动缓存 */
    private DownloadTask pickNextLocked() {
        DownloadTask firstAuto = null;
        for (DownloadTask task : pendingTasks) {
            if (task == null || task.isDone() || task.status != DownloadTask.STATUS_RUNNING) {
                continue;
            }
            if (runningIds.contains(task.id)) {
                //旧 worker 还在收尾，等它结束(它会再触发一次 dispatch)
                continue;
            }
            if (!task.autoCache) {
                return task;
            }
            if (firstAuto == null) {
                firstAuto = task;
            }
        }
        return firstAuto;
    }

    /**
     * 按"同时下载任务数"把待执行任务派发给线程池。
     * 必须在持有 {@link #schedulerLock} 时调用。
     */
    private void dispatchLocked() {
        for (int i = pendingTasks.size() - 1; i >= 0; i--) {
            DownloadTask task = pendingTasks.get(i);
            if (task == null || task.isDone() || task.status != DownloadTask.STATUS_RUNNING) {
                pendingTasks.remove(i);
            }
        }
        while (runningTaskCount.get() < maxDownloadTasks()) {
            DownloadTask next = pickNextLocked();
            if (next == null) {
                break;
            }
            pendingTasks.remove(next);
            final long workerToken = tokenSeq.incrementAndGet();
            runTokens.put(next.id, workerToken);
            runningIds.add(next.id);
            runningTaskCount.incrementAndGet();
            final DownloadTask target = next;
            try {
                pool.execute(new Runnable() {
                    @Override
                    public void run() {
                        runTask(target, workerToken);
                    }
                });
            } catch (Throwable th) {
                runningIds.remove(target.id);
                runTokens.remove(target.id);
                if (runningTaskCount.get() > 0) {
                    runningTaskCount.decrementAndGet();
                }
                fail(target, readableError(th));
            }
        }
    }

    /** 该任务当前是否仍由这个 worker 负责(没被暂停、也没被重新开始) */
    private boolean isActive(DownloadTask task, long token) {
        if (task == null || task.isDone() || task.status != DownloadTask.STATUS_RUNNING) {
            return false;
        }
        Long current = runTokens.get(task.id);
        return current != null && current.longValue() == token;
    }

    /**
     * 判断当前 worker 是否仍是这个任务的有效执行者。
     *
     * <p>与 {@link #isActive} 不同：这里不看 task.status。下载失败后 fail() 会把状态改成 ERROR，
     * 此时 worker 还没退出(仍是当前令牌)，还需要继续尝试"解析/嗅探兜底"等恢复逻辑。
     */
    private boolean isWorkerAlive(DownloadTask task, long token) {
        if (task == null || task.isDone()) {
            return false;
        }
        Long current = runTokens.get(task.id);
        return current != null && current.longValue() == token;
    }

    private void runTask(DownloadTask task, long workerToken) {
        try {
            if (isActive(task, workerToken)) {
                download(task, workerToken);
            }
        } finally {
            synchronized (schedulerLock) {
                Long current = runTokens.get(task.id);
                if (current != null && current.longValue() == workerToken) {
                    runTokens.remove(task.id);
                }
                runningIds.remove(task.id);
                if (runningTaskCount.get() > 0) {
                    runningTaskCount.decrementAndGet();
                }
            }
            DownloadStore.get().persist();
            DownloadStore.get().notifyChanged();
            synchronized (schedulerLock) {
                //收尾期间被重新 start() 了：重新排进待调度队列
                if (task.status == DownloadTask.STATUS_RUNNING && !task.isDone()
                        && !pendingTasks.contains(task) && !runningIds.contains(task.id)) {
                    pendingTasks.add(task);
                }
                dispatchLocked();
            }
        }
    }

    public void pause(DownloadTask task) {
        if (task == null || task.isDone()) {
            return;
        }
        synchronized (schedulerLock) {
            task.status = DownloadTask.STATUS_PAUSED;
            pendingTasks.remove(task);
            //作废当前 worker 令牌：正在读流的 worker 会尽快退出并保留断点
            runTokens.remove(task.id);
        }
        DownloadStore.get().update(task);
    }

    /**
     * 删除任务，可选删除已下载文件
     */
    public void remove(DownloadTask task, boolean deleteFile) {
        if (task == null) {
            return;
        }
        pause(task);
        DownloadStore.get().remove(task, deleteFile);
    }

    public void pauseAll() {
        for (DownloadTask task : DownloadStore.get().getTasks()) {
            if (task.isRunning()) {
                pause(task);
            }
        }
    }

    public void startAll() {
        for (DownloadTask task : DownloadStore.get().getTasks()) {
            if (task.canStart()) {
                start(task);
            }
        }
    }

    // ==================== 下载实现 ====================

    private void download(DownloadTask task, long token) {
        try {
            if (!isActive(task, token)) {
                return;
            }
            //记住这次用的是不是"上次保存的地址"：进程被杀/放置太久后，直链常已过期
            String savedUrl = TextUtils.isEmpty(task.url) ? "" : task.url;
            if (TextUtils.isEmpty(task.url)) {
                PlayUrlResolver.Target base = PlayUrlResolver.resolve(task.sourceKey, task.playFlag, task.pageUrl);
                if (!isWorkerAlive(task, token)) {
                    return; // 解析期间被暂停/删除/替换了 worker
                }
                if (base == null || TextUtils.isEmpty(base.url)) {
                    String msg = base == null || TextUtils.isEmpty(base.message) ? "解析播放地址失败" : base.message;
                    if (base != null) {
                        msg = msg + "（resolve地址为空, raw=" + (base.rawUrl == null ? "" : base.rawUrl)
                                + ", prefix=" + (base.playUrlPrefix == null ? "" : base.playUrlPrefix) + "）";
                    }
                    fail(task, msg);
                    return;
                }
                if (!base.needParse) {
                    task.url = base.url;
                    task.headerJson = PlayUrlResolver.headersToJson(base.headers);
                    DownloadStore.get().update(task);
                } else {
                    LOG.i(TAG + "-need-parse:" + task.getDisplayName() + " msg=" + base.message);
                    task.message = "正在解析/嗅探直链...";
                    DownloadStore.get().update(task);
                    PlayUrlResolver.Target resolved = PlayUrlResolver.resolveForDownload(base, task.sourceKey, task.playFlag, false);
                    if (!isWorkerAlive(task, token)) {
                        return;
                    }
                    if (resolved == null || TextUtils.isEmpty(resolved.url)) {
                        String msg = TextUtils.isEmpty(base.message) ? "该线路需要解析后才能播放，暂不支持下载" : base.message;
                        String detail = PlayUrlResolver.getLastError();
                        if (!TextUtils.isEmpty(detail)) {
                            msg = msg + "（" + detail + "）";
                        }
                        fail(task, msg);
                        return;
                    }
                    task.url = resolved.url;
                    task.headerJson = PlayUrlResolver.headersToJson(resolved.headers);
                    task.fallbackVodCache = true;
                    task.sniffTried = true;
                    task.status = DownloadTask.STATUS_RUNNING;
                    task.message = "";
                    DownloadStore.get().update(task);
                }
            }
            if (TextUtils.isEmpty(task.filePath)) {
                //同一部剧同一集在不同线路下会算出同名文件，两个任务共用会互相覆盖，
                //这里让后来的任务换一个名字，谁也不动谁的文件
                task.filePath = avoidFilePathConflict(task, buildFilePath(task));
            }
            runDownload(task, token);
            if (task.status == DownloadTask.STATUS_ERROR && isWorkerAlive(task, token) && !task.sniffTried) {
                //直接下载失败(例如返回网页/需要解析)：重新走一次解析/嗅探，拿到真正直链后按"下载转点播缓存"再下
                String oldMsg = task.message;
                task.sniffTried = true;
                task.status = DownloadTask.STATUS_RUNNING;
                task.message = "正在解析/嗅探直链...";
                DownloadStore.get().update(task);
                LOG.i(TAG + "-try-parse-sniff:" + task.getDisplayName() + " reason=" + task.message);
                PlayUrlResolver.Target base = PlayUrlResolver.resolve(task.sourceKey, task.playFlag, task.pageUrl);
                PlayUrlResolver.Target resolved = base == null ? null
                        : PlayUrlResolver.resolveForDownload(base, task.sourceKey, task.playFlag, true);
                if (!isWorkerAlive(task, token)) {
                    return; // 嗅探期间被暂停/删除
                }
                if (resolved != null && !TextUtils.isEmpty(resolved.url)) {
                    task.url = resolved.url;
                    task.headerJson = PlayUrlResolver.headersToJson(resolved.headers);
                    task.fallbackVodCache = true;
                    resetProgress(task);
                    task.filePath = "";
                    task.message = "";
                    task.status = DownloadTask.STATUS_RUNNING;
                    DownloadStore.get().update(task);
                    LOG.i(TAG + "-fallback-vodcache:" + task.getDisplayName() + " -> " + resolved.url);
                    return;
                }
                String detail = PlayUrlResolver.getLastError();
                String finalMsg = TextUtils.isEmpty(oldMsg) ? "解析/嗅探失败" : oldMsg;
                if (!TextUtils.isEmpty(detail)) {
                    finalMsg = finalMsg + "（" + detail + "）";
                }
                fail(task, finalMsg);
                return;
            }
            if (task.status == DownloadTask.STATUS_ERROR && !TextUtils.isEmpty(savedUrl)
                    && !task.fallbackVodCache && isWorkerAlive(task, token)) {
                retryAfterResolve(task, savedUrl, token);
            }
            //仍失败且还没尝试过解析/嗅探：转"点播缓存"方式(换到点播缓存目录、单连接)再缓存一次(只一次)
            if (task.status == DownloadTask.STATUS_ERROR && !task.fallbackVodCache && !task.sniffTried
                    && !TextUtils.isEmpty(task.url) && isWorkerAlive(task, token)) {
                LOG.i(TAG + "-fallback-vodcache:" + task.getDisplayName() + " reason=" + task.message);
                task.fallbackVodCache = true;
                resetProgress(task);
                task.filePath = "";
                task.message = "";
                task.status = DownloadTask.STATUS_RUNNING; // 让本次 worker 收尾时重新入队
                DownloadStore.get().update(task);
            }
        } catch (Throwable th) {
            LOG.i(TAG + "-error:" + th);
            if (isWorkerAlive(task, token)) {
                fail(task, readableError(th));
            }
        }
    }

    /** 解析(或重新解析)播放地址，成功后写入任务的 url / 请求头 */
    private boolean resolvePlayUrl(DownloadTask task) {
        try {
            PlayUrlResolver.Target target = PlayUrlResolver.resolve(task.sourceKey, task.playFlag, task.pageUrl);
            if (target.needParse || TextUtils.isEmpty(target.url)) {
                fail(task, TextUtils.isEmpty(target.message) ? "解析播放地址失败" : target.message);
                return false;
            }
            task.url = target.url;
            task.headerJson = PlayUrlResolver.headersToJson(target.headers);
            LOG.i(TAG + "-resolved:" + task.getDisplayName() + " -> " + task.url);
            return true;
        } catch (Throwable th) {
            fail(task, readableError(th));
            return false;
        }
    }

    private void runDownload(DownloadTask task, long token) throws Exception {
        LOG.i(TAG + "-start:" + task.getDisplayName() + " -> " + task.url);
        if (task.url.contains(".m3u8")) {
            downloadHls(task, null, token);
        } else {
            downloadFile(task, null, token);
        }
    }

    /**
     * 下载失败后的自动恢复。
     *
     * <p>痛点：下载中途 App 被系统清掉，过一会儿再点"继续"时，任务里保存的直链
     * (尤其网盘/带签名的地址)往往已过期，于是直接报错；用户只能"删除任务再重新下载"。
     * 这里自动做掉这件事：
     * <ol>
     *     <li>重新解析一次播放地址：地址变了就用新地址继续下载(保留进度)；</li>
     *     <li>地址没变：可能只是瞬时网络错误，原地址再试一次；</li>
     *     <li>换了新地址仍然失败且已有进度：清掉旧断点从头下。</li>
     * </ol>
     */
    private void retryAfterResolve(DownloadTask task, String oldUrl, long token) {
        try {
            if (!isActive(task, token)) {
                return;
            }
            String oldMessage = task.message;
            task.status = DownloadTask.STATUS_RUNNING;
            task.message = "";
            if (!resolvePlayUrl(task)) {
                return;
            }
            if (!isActive(task, token)) {
                return;
            }
            if (TextUtils.equals(oldUrl, task.url)) {
                LOG.i(TAG + "-retry-same-url:" + task.getDisplayName());
                runDownload(task, token);
                return;
            }
            LOG.i(TAG + "-retry-new-url:" + task.getDisplayName());
            runDownload(task, token);
            if (task.status == DownloadTask.STATUS_ERROR && task.downloadedSize > 0
                    && isActive(task, token)) {
                //换了新地址还是不行：把旧断点清掉从头下(等于用户手动"删除+重新下载")
                LOG.i(TAG + "-retry-from-scratch:" + task.getDisplayName());
                resetProgress(task);
                task.status = DownloadTask.STATUS_RUNNING;
                task.message = "";
                DownloadStore.get().update(task);
                runDownload(task, token);
            }
            if (task.status == DownloadTask.STATUS_ERROR && TextUtils.isEmpty(task.message)) {
                fail(task, oldMessage);
            }
        } catch (Throwable th) {
            if (isActive(task, token)) {
                fail(task, readableError(th));
            }
        }
    }

    /** 清掉任务的全部续传状态(文件 + 分段偏移 + 已下大小)，从头下载 */
    private void resetProgress(DownloadTask task) {
        try {
            resetParallelState(task);
            task.downloadedSize = 0;
            task.segmentIndex = 0;
            task.segmentTotal = 0;
            task.hls = false;
            if (!TextUtils.isEmpty(task.filePath)) {
                File file = new File(task.filePath);
                if (file.exists()) {
                    file.delete();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 普通文件下载(支持 Range 断点续传)
     */
    private void downloadFile(DownloadTask task, String playlistText, long token) throws Exception {
        if (!isActive(task, token)) {
            return;
        }
        File file = new File(task.filePath);
        if (file.exists() && task.downloadedSize <= 0) {
            task.downloadedSize = file.length();
        }
        if (!file.exists() && task.downloadedSize > 0) {
            //文件被删了但任务里还存着进度：不能当断点用，否则会拼出损坏文件
            LOG.i(TAG + "-resume-file-missing:" + task.getDisplayName());
            resetProgress(task);
        }
        Request.Builder builder = new Request.Builder().url(task.url).headers(headers(task));
        boolean resume = task.downloadedSize > 0;
        if (resume && isParallelResumable(task, file)) {
            //上次是多连接分段下载：按各段记录的偏移继续下(分段文件不能当单连接的断点用)
            if (downloadFileParallel(task, file, task.parallelTotal, token)) {
                return;
            }
            if (!isActive(task, token)) {
                //又暂停了：分段进度已保存在任务里(parallelOffsets)，文件保留，下次继续
                return;
            }
            //分段续传失败(服务端不让跨段等)：清掉重来
            LOG.i(TAG + "-parallel-resume-fallback:" + task.getDisplayName());
            resetParallelState(task);
            task.downloadedSize = 0;
            resume = false;
            if (file.exists()) {
                file.delete();
            }
        } else if (resume && task.parallelParts > 1) {
            //分段信息已失效(文件被删/大小不对)：不能当断点续传，从头下
            LOG.i(TAG + "-parallel-state-invalid:" + task.getDisplayName());
            resetParallelState(task);
            task.downloadedSize = 0;
            resume = false;
            if (file.exists()) {
                file.delete();
            }
        } else if (!resume) {
            //未续传：先探测服务端是否支持 Range，支持则直接走多连接分段下载(单连接常被限速)
            long parallelTotal = probeTotalSize(task);
            if (!task.fallbackVodCache && parallelTotal >= FILE_PARALLEL_MIN_SIZE) {
                if (downloadFileParallel(task, file, parallelTotal, token)) {
                    return;
                }
                if (!isActive(task, token)) {
                    //已暂停：保留分段进度与文件，下次继续
                    return;
                }
                //分段失败(服务端不让跨段/部分连接被限流)：清掉重来，走下面的单连接方式
                LOG.i(TAG + "-parallel-fallback:" + task.getDisplayName());
                resetParallelState(task);
                task.downloadedSize = 0;
                if (file.exists()) {
                    file.delete();
                }
            }
        }
        if (resume) {
            builder.header("Range", "bytes=" + task.downloadedSize + "-");
        }
        Response response = client.newCall(builder.build()).execute();
        try {
            String contentType = response.header("Content-Type", "");
            String lowerType = contentType == null ? "" : contentType.toLowerCase();
            if (lowerType.contains("mpegurl")) {
                String text = response.body() == null ? "" : response.body().string();
                downloadHls(task, text, token);
                return;
            }
            if (response.code() != 200 && response.code() != 206) {
                fail(task, "服务器返回 " + response.code());
                return;
            }
            if (lowerType.contains("text/html") || lowerType.contains("application/json")) {
                fail(task, "该线路需要解析后才能播放，暂不支持下载");
                return;
            }
            if (response.code() == 200 && resume) {
                //服务端不支持断点续传，从零开始
                task.downloadedSize = 0;
                if (file.exists()) {
                    file.delete();
                }
            }
            ResponseBody body = response.body();
            if (body == null) {
                fail(task, "服务器无响应内容");
                return;
            }
            long contentLength = body.contentLength();
            if (contentLength > 0) {
                task.totalSize = task.downloadedSize + contentLength;
            } else {
                task.totalSize = 0;
            }
            DownloadStore.get().update(task);
            BufferedInputStream in = new BufferedInputStream(body.byteStream(), BUFFER_SIZE);
            if (!lowerType.contains("video") && !lowerType.contains("octet-stream")) {
                //内容类型不可信时，检查开头是否是 HTML 页面
                in.mark(1024);
                byte[] head = new byte[512];
                int headLen = in.read(head);
                if (looksLikeHtml(head, headLen)) {
                    fail(task, "该线路需要解析后才能播放，暂不支持下载");
                    return;
                }
                in.reset();
            }
            //不要在 "rws" 模式下写文件：它要求每次 write 都同步刷盘，实测会把下载速度压到比播放还慢；
            //"rw" 走内核页缓存，速度正常，文件关闭时数据同样会落盘
            RandomAccessFile out = new RandomAccessFile(file, "rw");
            try {
                out.seek(task.downloadedSize);
                byte[] buffer = new byte[BUFFER_SIZE];
                long lastNotify = 0;
                long lastPersist = 0;
                int len;
                while ((len = in.read(buffer)) > 0) {
                    if (!isActive(task, token)) {
                        break;
                    }
                    out.write(buffer, 0, len);
                    task.downloadedSize += len;
                    long now = System.currentTimeMillis();
                    if (now - lastNotify >= PROGRESS_NOTIFY_INTERVAL) {
                        lastNotify = now;
                        DownloadStore.get().notifyChanged();
                    }
                    //每 5 秒把进度落盘一次，进程被杀后可以从断点继续
                    if (now - lastPersist >= 5000L) {
                        lastPersist = now;
                        DownloadStore.get().persist();
                    }
                }
            } finally {
                closeQuietly(out);
                closeQuietly(in);
            }
            //暂停/结束时把已下进度落盘：下次按 Range 续传(不丢进度)
            DownloadStore.get().persist();
            if (isActive(task, token)) {
                task.status = DownloadTask.STATUS_DONE;
                task.message = "";
                if (task.totalSize <= 0) {
                    task.totalSize = task.downloadedSize;
                }
            }
        } finally {
            closeQuietly(response);
        }
    }

    /**
     * 探测文件总大小，顺便验证服务端是否支持 Range。
     *
     * <p>用 {@code Range: bytes=0-0} 而不是 HEAD：不少 CDN/网盘不实现 HEAD，
     * 但对 Range 请求支持得很好；返回 206 且带 Content-Range 才认为支持分段。
     *
     * @return 文件总字节数；无法确定/不支持返回 0
     */
    private long probeTotalSize(DownloadTask task) {
        Response response = null;
        try {
            Request request = new Request.Builder().url(task.url).headers(headers(task))
                    .header("Range", "bytes=0-0").build();
            response = client.newCall(request).execute();
            if (response.code() != 206) {
                return 0;
            }
            String contentRange = response.header("Content-Range", "");
            int slash = contentRange == null ? -1 : contentRange.lastIndexOf('/');
            if (slash <= 0) {
                return 0;
            }
            String total = contentRange.substring(slash + 1).trim();
            if (TextUtils.isEmpty(total) || "*".equals(total)) {
                return 0;
            }
            long size = Long.parseLong(total);
            task.totalSize = size;
            return size;
        } catch (Throwable th) {
            return 0;
        } finally {
            closeQuietly(response);
        }
    }

    /**
     * 多连接分段下载普通文件(把文件按字节切成若干段并行下载)。
     *
     * <p>为什么能提速：很多服务端按<b>连接</b>限速，单连接 1~3MB/s，多连接就能叠加。
     *
     * <p><b>断点续传</b>：各段进度(下一段要写的绝对偏移)存在
     * {@link DownloadTask#parallelOffsets}，暂停/被杀后下次按偏移继续，进度不会清零。
     *
     * @return true 表示已完整下载完成；false 表示失败或被暂停(需由调用方判断)
     */
    private boolean downloadFileParallel(final DownloadTask task, final File file, final long total, final long token) {
        if (file == null || total <= 0 || !isActive(task, token)) {
            return false;
        }
        //续传时沿用上次的段数，保证段边界与已下数据一致
        int parts = task.parallelParts > 1 ? task.parallelParts : parallelConnections();
        //太小的文件按段数太少也不划算
        long minPart = FILE_PARALLEL_MIN_SIZE / 2;
        if (total / parts < minPart) {
            parts = (int) Math.max(2, total / minPart);
        }
        if (parts < 2) {
            return false;
        }
        final long partSize = (total + parts - 1) / parts;
        //各段"下一个要写的偏移"：首次从段起点开始；续传时从任务里记录的偏移继续
        final long[] next = new long[parts];
        long[] saved = parseOffsets(task.parallelOffsets, parts);
        long doneBytes = 0;
        for (int i = 0; i < parts; i++) {
            long start = i * partSize;
            long end = Math.min(total - 1, start + partSize - 1);
            long pos = saved == null ? start : saved[i];
            if (pos < start || pos > end + 1) {
                pos = start;
            } else if (saved != null && pos > start) {
                //续传时往回退一点点，避免上次"写了但没来得及落盘"的位置留下空洞
                pos = Math.max(start, pos - RESUME_BACKOFF);
            }
            next[i] = pos;
            doneBytes += pos - start;
        }
        if (doneBytes >= total) {
            if (isActive(task, token)) {
                finishParallel(task, total);
            }
            return true;
        }
        task.parallelTotal = total;
        task.parallelParts = parts;
        task.parallelOffsets = joinOffsets(next);
        task.downloadedSize = doneBytes;
        DownloadStore.get().update(task);

        //先把文件撑到目标大小，各段直接 seek 写入
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(file, "rw");
            raf.setLength(total);
        } catch (Throwable th) {
            LOG.i(TAG + "-parallel-prepare-fail:" + th.getMessage());
            return false;
        } finally {
            closeQuietly(raf);
        }

        final ExecutorService partPool = Executors.newFixedThreadPool(parts);
        final java.util.concurrent.atomic.AtomicLong progress =
                new java.util.concurrent.atomic.AtomicLong(doneBytes);
        final java.util.concurrent.atomic.AtomicBoolean failed =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        List<java.util.concurrent.Future<Boolean>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < parts; i++) {
                final int index = i;
                final long start = i * partSize;
                final long end = Math.min(total - 1, start + partSize - 1);
                if (next[index] > end) {
                    continue;   //这一段已经下完
                }
                futures.add(partPool.submit(new java.util.concurrent.Callable<Boolean>() {
                    @Override
                    public Boolean call() {
                        return downloadPart(task, file, index, start, end, next, progress, failed, token);
                    }
                }));
            }
            boolean allOk = true;
            for (java.util.concurrent.Future<Boolean> future : futures) {
                try {
                    if (!future.get()) {
                        allOk = false;
                    }
                } catch (Throwable th) {
                    allOk = false;
                }
            }
            //不管是下完、失败还是被暂停，都把各段偏移记下来，下次才能续传
            task.parallelOffsets = joinOffsets(next);
            task.downloadedSize = progress.get();
            DownloadStore.get().update(task);
            DownloadStore.get().persist();
            if (!isActive(task, token)) {
                //暂停：保留文件和各段偏移，下次从这里继续(进度不清零)
                LOG.i(TAG + "-parallel-paused:" + task.getDisplayName()
                        + " downloaded=" + task.downloadedSize + "/" + total);
                return false;
            }
            if (!allOk || failed.get()) {
                return false;
            }
            finishParallel(task, total);
            return true;
        } finally {
            partPool.shutdownNow();
        }
    }

    /** 分段下载完成：置为已完成并清掉分段状态(文件已完整) */
    private void finishParallel(DownloadTask task, long total) {
        task.downloadedSize = total;
        task.totalSize = total;
        task.status = DownloadTask.STATUS_DONE;
        task.message = "";
        resetParallelState(task);
        DownloadStore.get().update(task);
        LOG.i(TAG + "-parallel-done:" + task.getDisplayName() + " size=" + total);
    }

    /** 任务里的分段信息是否还能续传(段数/总大小/各段偏移齐全，且文件在) */
    private boolean isParallelResumable(DownloadTask task, File file) {
        try {
            if (task == null || task.parallelParts < 2 || task.parallelTotal <= 0) {
                return false;
            }
            if (TextUtils.isEmpty(task.parallelOffsets) || file == null || !file.exists()) {
                return false;
            }
            return file.length() >= task.parallelTotal;
        } catch (Throwable th) {
            return false;
        }
    }

    private static void resetParallelState(DownloadTask task) {
        if (task == null) {
            return;
        }
        task.parallelTotal = 0;
        task.parallelParts = 0;
        task.parallelOffsets = "";
    }

    private static long[] parseOffsets(String csv, int parts) {
        try {
            if (TextUtils.isEmpty(csv)) {
                return null;
            }
            String[] items = csv.split(",");
            if (items.length != parts) {
                return null;
            }
            long[] result = new long[parts];
            for (int i = 0; i < parts; i++) {
                result[i] = Long.parseLong(items[i].trim());
            }
            return result;
        } catch (Throwable th) {
            return null;
        }
    }

    private static String joinOffsets(long[] next) {
        if (next == null || next.length == 0) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < next.length; i++) {
            if (i > 0) {
                builder.append(',');
            }
            builder.append(next[i]);
        }
        return builder.toString();
    }

    /**
     * 下载一个字节段 [start, end]，失败自动重试(从已下到的位置继续)。
     *
     * @param next 各段进度(绝对偏移)，写完一块就更新它，便于暂停后续传
     * @return 该段是否完整下载成功
     */
    private boolean downloadPart(DownloadTask task, File file, int index, long start, long end,
                                 long[] next,
                                 java.util.concurrent.atomic.AtomicLong progress,
                                 java.util.concurrent.atomic.AtomicBoolean failed,
                                 long token) {
        long pos = next[index];
        int attempt = 0;
        while (pos <= end && isActive(task, token) && !failed.get()) {
            if (++attempt > PART_MAX_RETRY) {
                break;
            }
            Response response = null;
            RandomAccessFile out = null;
            try {
                Request request = new Request.Builder().url(task.url).headers(headers(task))
                        .header("Range", "bytes=" + pos + "-" + end).build();
                response = client.newCall(request).execute();
                if (response.code() != 206) {
                    //服务端不给分段：整单交给单连接兜底
                    LOG.i(TAG + "-part-no-range:" + response.code());
                    failed.set(true);
                    return false;
                }
                ResponseBody body = response.body();
                if (body == null) {
                    continue;
                }
                out = new RandomAccessFile(file, "rw");
                out.seek(pos);
                InputStream in = body.byteStream();
                byte[] buffer = new byte[BUFFER_SIZE];
                long lastNotify = 0;
                long lastPersist = 0;
                int len;
                while ((len = in.read(buffer)) > 0) {
                    if (!isActive(task, token) || failed.get()) {
                        return false;
                    }
                    //有些服务端会忽略结束位置，这里自己截断，避免越界写
                    if (pos + len > end + 1) {
                        len = (int) (end + 1 - pos);
                    }
                    if (len <= 0) {
                        break;
                    }
                    out.write(buffer, 0, len);
                    pos += len;
                    next[index] = pos;
                    progress.addAndGet(len);
                    long now = System.currentTimeMillis();
                    if (now - lastNotify >= PROGRESS_NOTIFY_INTERVAL) {
                        lastNotify = now;
                        task.downloadedSize = progress.get();
                        DownloadStore.get().notifyChanged();
                    }
                    if (now - lastPersist >= 5000L) {
                        lastPersist = now;
                        //各段偏移一起落盘：暂停/进程被杀后可以按偏移直接续传
                        task.parallelOffsets = joinOffsets(next);
                        DownloadStore.get().persist();
                    }
                }
            } catch (Throwable th) {
                LOG.i(TAG + "-part-retry:" + start + "-" + end + " " + th.getMessage());
            } finally {
                closeQuietly(out);
                closeQuietly(response);
            }
        }
        boolean ok = pos > end;
        if (!ok && isActive(task, token)) {
            failed.set(true);
        }
        return ok;
    }

    /**
     * HLS 下载：合并全部分片为一个 ts 文件
     */
    private void downloadHls(DownloadTask task, String playlistText, long token) throws Exception {
        if (!isActive(task, token)) {
            return;
        }
        task.hls = true;
        String playlistUrl = task.url;
        String text = playlistText;
        if (TextUtils.isEmpty(text)) {
            text = fetchText(task, playlistUrl);
        }
        if (TextUtils.isEmpty(text) || !text.contains("#EXTM3U")) {
            fail(task, "m3u8 解析失败");
            return;
        }
        if (text.contains("#EXT-X-STREAM-INF")) {
            String variant = pickBestVariant(text, playlistUrl);
            if (TextUtils.isEmpty(variant)) {
                fail(task, "m3u8 子列表解析失败");
                return;
            }
            text = fetchText(task, variant);
            playlistUrl = variant;
            if (TextUtils.isEmpty(text) || !text.contains("#EXTM3U")) {
                fail(task, "m3u8 子列表解析失败");
                return;
            }
        }
        List<String> segments = new ArrayList<>();
        Map<Integer, String[]> keyOfSegment = new HashMap<>();
        String currentKeyUri = null;
        String currentIv = null;
        for (String raw : text.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("#EXT-X-KEY:")) {
                String method = attr(line, "METHOD");
                if (method == null || "NONE".equalsIgnoreCase(method)) {
                    currentKeyUri = null;
                    currentIv = null;
                } else if (method.toUpperCase().startsWith("AES")) {
                    currentKeyUri = resolveUrl(playlistUrl, attr(line, "URI"));
                    currentIv = attr(line, "IV");
                } else {
                    fail(task, "该视频使用 " + method + " 加密，暂不支持下载");
                    return;
                }
                continue;
            }
            if (line.startsWith("#")) {
                continue;
            }
            segments.add(resolveUrl(playlistUrl, line));
            if (!TextUtils.isEmpty(currentKeyUri)) {
                keyOfSegment.put(segments.size() - 1, new String[]{currentKeyUri, currentIv});
            }
            if (segments.size() >= MAX_SEGMENTS) {
                break;
            }
        }
        if (segments.isEmpty()) {
            fail(task, "m3u8 没有可下载的分片");
            return;
        }
        File file = new File(task.filePath);
        //暂停后续传：文件是按分片顺序追加的，把文件截断到已写入长度，再从上次的分片继续
        int startSegment = 0;
        if (task.segmentIndex > 0 && task.downloadedSize > 0 && file.exists()) {
            try {
                if (file.length() >= task.downloadedSize) {
                    RandomAccessFile raf = new RandomAccessFile(file, "rw");
                    try {
                        raf.setLength(task.downloadedSize);
                    } finally {
                        closeQuietly(raf);
                    }
                    startSegment = Math.min(task.segmentIndex, segments.size());
                }
            } catch (Throwable th) {
                startSegment = 0;
            }
        }
        if (startSegment <= 0) {
            if (file.exists()) {
                file.delete();
            }
            task.downloadedSize = 0;
            task.segmentIndex = 0;
        }
        task.segmentTotal = segments.size();
        DownloadStore.get().update(task);
        if (startSegment > 0) {
            LOG.i(TAG + "-hls-resume:" + task.getDisplayName() + " from " + startSegment + "/" + segments.size());
        }
        //并发预取下几个分片(按顺序写入)，并给输出加缓冲：
        //串行"下一个分片等上一个下完" + 无缓冲小块写，会让下载比边播边缓冲还慢
        final int window = task.fallbackVodCache ? 1 : parallelConnections();
        ExecutorService segmentPool = Executors.newFixedThreadPool(window);
        Map<Integer, java.util.concurrent.Future<byte[]>> pending = new HashMap<>();
        int nextSegment = startSegment;
        try {
            BufferedOutputStream out = new BufferedOutputStream(new FileOutputStream(file, true), BUFFER_SIZE);
            try {
                byte[] cachedKey = null;
                String cachedKeyUri = null;
                long lastNotify = 0;
                while (nextSegment < segments.size() && pending.size() < window) {
                    pending.put(nextSegment, submitSegment(segmentPool, task, segments.get(nextSegment)));
                    nextSegment++;
                }
                for (int i = startSegment; i < segments.size(); i++) {
                    if (!isActive(task, token)) {
                        break;
                    }
                    java.util.concurrent.Future<byte[]> future = pending.remove(i);
                    byte[] data = future == null ? null : future.get();
                    if (data == null) {
                        fail(task, "分片下载失败(" + (i + 1) + "/" + segments.size() + ")");
                        return;
                    }
                    String[] keyInfo = keyOfSegment.get(i);
                    if (keyInfo != null && !TextUtils.isEmpty(keyInfo[0])) {
                        if (cachedKey == null || !keyInfo[0].equals(cachedKeyUri)) {
                            cachedKey = fetchBytes(task, keyInfo[0]);
                            cachedKeyUri = keyInfo[0];
                        }
                        if (cachedKey == null) {
                            fail(task, "分片密钥获取失败");
                            return;
                        }
                        data = decrypt(data, cachedKey, ivOf(keyInfo[1], i));
                    }
                    out.write(data);
                    task.downloadedSize += data.length;
                    task.segmentIndex = i + 1;
                    long now = System.currentTimeMillis();
                    if (now - lastNotify >= PROGRESS_NOTIFY_INTERVAL) {
                        lastNotify = now;
                        //刷盘 + 通知进度，避免进度"卡着不动"
                        out.flush();
                        DownloadStore.get().notifyChanged();
                    }
                    if (nextSegment < segments.size()) {
                        pending.put(nextSegment, submitSegment(segmentPool, task, segments.get(nextSegment)));
                        nextSegment++;
                    }
                }
                out.flush();
            } finally {
                closeQuietly(out);
            }
        } finally {
            for (java.util.concurrent.Future<byte[]> future : pending.values()) {
                future.cancel(true);
            }
            pending.clear();
            segmentPool.shutdownNow();
        }
        //暂停/结束时把分片进度落盘：下次从这一片继续(不丢进度)
        DownloadStore.get().persist();
        if (isActive(task, token)) {
            task.status = DownloadTask.STATUS_DONE;
            task.message = "";
            task.totalSize = task.downloadedSize;
        }
    }

    // ==================== 网络与工具 ====================

    private String fetchText(DownloadTask task, String url) {
        Response response = null;
        try {
            Request request = new Request.Builder().url(url).headers(headers(task)).build();
            response = client.newCall(request).execute();
            ResponseBody body = response.body();
            return body == null ? "" : body.string();
        } catch (Throwable th) {
            LOG.i(TAG + "-fetchText-fail:" + th);
            return "";
        } finally {
            closeQuietly(response);
        }
    }

    private byte[] fetchBytes(DownloadTask task, String url) {
        Response response = null;
        try {
            Request request = new Request.Builder().url(url).headers(headers(task)).build();
            response = client.newCall(request).execute();
            if (!response.isSuccessful()) {
                return null;
            }
            ResponseBody body = response.body();
            if (body == null) {
                return null;
            }
            InputStream in = body.byteStream();
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] data = new byte[64 * 1024];
            int len;
            while ((len = in.read(data)) > 0) {
                buffer.write(data, 0, len);
            }
            return buffer.toByteArray();
        } catch (Throwable th) {
            LOG.i(TAG + "-fetchBytes-fail:" + th);
            return null;
        } finally {
            closeQuietly(response);
        }
    }

    private Headers headers(DownloadTask task) {
        Headers.Builder builder = new Headers.Builder();
        HashMap<String, String> map = PlayUrlResolver.jsonToHeaders(task.headerJson);
        boolean hasUserAgent = false;
        for (Map.Entry<String, String> entry : map.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (TextUtils.isEmpty(key) || value == null) {
                continue;
            }
            if ("user-agent".equalsIgnoreCase(key)) {
                hasUserAgent = true;
            }
            try {
                // 用 set 避免大小写不同(如 User-Agent 与 user-agent)导致重复请求头
                builder.set(key, value.trim());
            } catch (Throwable ignored) {
            }
        }
        if (!hasUserAgent) {
            builder.add("User-Agent", DEFAULT_UA);
        }
        return builder.build();
    }

    private static String pickBestVariant(String playlist, String baseUrl) {
        String best = "";
        long bestBandwidth = -1;
        String[] lines = playlist.split("\\r?\\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (!line.startsWith("#EXT-X-STREAM-INF")) {
                continue;
            }
            String bandwidth = attr(line, "BANDWIDTH");
            long value = 0;
            try {
                value = Long.parseLong(bandwidth);
            } catch (Throwable ignored) {
            }
            for (int j = i + 1; j < lines.length; j++) {
                String next = lines[j].trim();
                if (next.isEmpty() || next.startsWith("#")) {
                    continue;
                }
                if (value > bestBandwidth) {
                    bestBandwidth = value;
                    best = resolveUrl(baseUrl, next);
                }
                break;
            }
        }
        return best;
    }

    private static String attr(String line, String name) {
        String key = name + "=";
        int start = line.indexOf(key);
        if (start < 0) {
            return null;
        }
        start += key.length();
        if (start >= line.length()) {
            return null;
        }
        if (line.charAt(start) == '"') {
            int end = line.indexOf('"', start + 1);
            return end > start ? line.substring(start + 1, end) : null;
        }
        int end = line.indexOf(',', start);
        if (end < 0) {
            end = line.length();
        }
        return line.substring(start, end).trim();
    }

    private static String resolveUrl(String base, String uri) {
        if (TextUtils.isEmpty(uri)) {
            return "";
        }
        if (uri.startsWith("http://") || uri.startsWith("https://")) {
            return uri;
        }
        HttpUrl httpUrl = HttpUrl.parse(base);
        if (httpUrl == null) {
            return uri;
        }
        HttpUrl resolved = httpUrl.resolve(uri);
        return resolved == null ? uri : resolved.toString();
    }

    private static byte[] ivOf(String ivHex, int index) {
        if (!TextUtils.isEmpty(ivHex)) {
            String hex = ivHex.trim();
            if (hex.startsWith("0x") || hex.startsWith("0X")) {
                hex = hex.substring(2);
            }
            if (hex.length() >= 32) {
                try {
                    byte[] iv = new byte[16];
                    for (int i = 0; i < 16; i++) {
                        iv[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
                    }
                    return iv;
                } catch (Throwable ignored) {
                }
            }
        }
        byte[] iv = new byte[16];
        long value = index;
        for (int i = 15; i >= 0; i--) {
            iv[i] = (byte) (value & 0xFF);
            value >>= 8;
        }
        return iv;
    }

    private static byte[] decrypt(byte[] data, byte[] key, byte[] iv) throws Exception {
        try {
            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            return cipher.doFinal(data);
        } catch (Throwable th) {
            Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            return cipher.doFinal(data);
        }
    }

    private static boolean looksLikeHtml(byte[] head, int length) {
        if (head == null || length <= 0) {
            return false;
        }
        String text = new String(head, 0, Math.min(length, 256)).toLowerCase();
        return text.contains("<html") || text.contains("<!doctype") || text.contains("<script");
    }

    private static String buildFilePath(DownloadTask task) {
        String url = task.url == null ? "" : task.url.toLowerCase();
        String ext = ".mp4";
        if (url.contains(".m3u8")) {
            ext = ".ts";
        } else {
            String path = url.split("\\?")[0];
            int dot = path.lastIndexOf('.');
            if (dot > 0 && path.length() - dot <= 6) {
                String candidate = path.substring(dot);
                if (candidate.matches("\\.(mp4|mkv|flv|ts|avi|mov|wmv|m4v|webm)")) {
                    ext = candidate;
                }
            }
        }
        String name = sanitize(task.title + "_" + task.episode);
        if (TextUtils.isEmpty(name)) {
            name = "download_" + System.currentTimeMillis();
        }
        File baseDir = task.fallbackVodCache ? VodCacheManager.download2CacheDir() : DownloadStore.getDownloadDir();
        if (task.fallbackVodCache && !baseDir.exists()) {
            baseDir.mkdirs();
        }
        return new File(baseDir, name + ext).getAbsolutePath();
    }

    /**
     * 避免两个任务用同一个文件路径。
     *
     * <p>文件名是按"剧名_集名"拼的，同一部剧同一集换了线路就会算出同一个路径；
     * 后来的任务若沿用该路径，下载过程中的"续传/失败重来"会把已有文件删掉或覆盖，
     * 于是下载列表里原本显示"已完成"的那条会变成"文件不存在"。
     */
    private String avoidFilePathConflict(DownloadTask task, String path) {
        try {
            if (TextUtils.isEmpty(path)) return path;
            int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
            String dir = slash >= 0 ? path.substring(0, slash + 1) : "";
            String name = slash >= 0 ? path.substring(slash + 1) : path;
            int dot = name.lastIndexOf('.');
            String base = dot > 0 ? name.substring(0, dot) : name;
            String ext = dot > 0 ? name.substring(dot) : "";
            int index = 1;
            String candidate = path;
            while (isFilePathTaken(task, candidate)) {
                index++;
                candidate = dir + base + "(" + index + ")" + ext;
            }
            return candidate;
        } catch (Throwable th) {
            return path;
        }
    }

    /** 这个路径是否已经被别的任务占用、或已经存在同名文件 */
    private boolean isFilePathTaken(DownloadTask task, String path) {
        try {
            for (DownloadTask other : DownloadStore.get().getTasks()) {
                if (other == null || other == task) continue;
                if (path.equals(other.filePath)) return true;
            }
            return new File(path).exists();
        } catch (Throwable th) {
            return false;
        }
    }

    private static String sanitize(String name) {
        if (name == null) {
            return "";
        }
        return name.replaceAll("[\\\\/:*?\"<>|\\s]+", "_").trim();
    }

    /**
     * 提交一个分片下载任务(供并发预取)
     */
    private java.util.concurrent.Future<byte[]> submitSegment(ExecutorService pool, final DownloadTask task,
                                                              final String url) {
        return pool.submit(new java.util.concurrent.Callable<byte[]>() {
            @Override
            public byte[] call() {
                return fetchBytes(task, url);
            }
        });
    }

    private void fail(DownloadTask task, String message) {
        if (task != null && task.status != DownloadTask.STATUS_RUNNING) {
            //任务已被暂停/删除/重新开始(旧worker收尾)：不能再把状态改成失败
            return;
        }
        task.status = DownloadTask.STATUS_ERROR;
        task.message = TextUtils.isEmpty(message) ? "下载失败" : message;
        LOG.i(TAG + "-fail:" + task.getDisplayName() + " " + task.message);
        try {
            String url = task.url == null ? "" : task.url;
            if (url.length() > 150) {
                url = url.substring(0, 150) + "...";
            }
            com.github.tvbox.osc.util.ErrorLogger.record(com.github.tvbox.osc.util.ErrorLogger.TYPE_DOWNLOAD,
                    task.getDisplayName() + " | " + task.message + " | " + url);
        } catch (Throwable ignored) {
        }
        DownloadStore.get().update(task);
    }

    private static String readableError(Throwable th) {
        String message = th == null ? "" : th.getMessage();
        if (TextUtils.isEmpty(message)) {
            message = th == null ? "未知错误" : th.toString();
        }
        if (message.contains("ENOSPC")) {
            return "存储空间不足";
        }
        if (message.contains("timeout") || message.contains("Timeout")) {
            return "网络超时";
        }
        return message;
    }

    private static void closeQuietly(Object closeable) {
        try {
            if (closeable instanceof Response) {
                ((Response) closeable).close();
                return;
            }
            if (closeable instanceof java.io.Closeable) {
                ((java.io.Closeable) closeable).close();
            }
        } catch (Throwable ignored) {
        }
    }
}
