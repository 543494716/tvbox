package com.github.tvbox.osc.dlna;

import android.text.TextUtils;
import android.util.Base64;

import com.github.tvbox.osc.server.ControlManager;
import com.github.tvbox.osc.util.AutoCloseInputStream;
import com.github.tvbox.osc.util.ErrorLogger;
import com.github.tvbox.osc.util.LOG;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import fi.iki.elonen.NanoHTTPD;
import okhttp3.ConnectionPool;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 投屏专用的本机流服务（挂在应用自带的 HTTP 服务上，路由前缀 {@code /cast/}）。
 *
 * <p>电视端播放器有两个"手机有、它没有"的东西：手机上的 Referer/UA/Cookie 等请求头，
 * 以及手机本地文件路径。直接把这些地址丢给电视，电视就会报"投屏资源已失效"。
 * 所以投屏时统一改用本服务给出的地址：
 *
 * <ul>
 *     <li>{@code /cast/file?p=...}：把本地已下载文件做成支持 HTTP Range(206) 的流地址，
 *     电视才能正常起播和拖动进度；</li>
 *     <li>{@code /cast/stream?u=...&h=...}：由本机带上原请求头去取网络地址，
 *     并把 m3u8 播放列表里的分片/密钥地址一并改写成走本机，
 *     避免"播放列表能取到、分片 403"导致电视报错；</li>
 * </ul>
 *
 * <p>同时记录"是否有其它设备来取流"（{@link #lastFetchedTime()}），
 * 用来判断投屏到底是真成功还是只把指令发出去了。
 */
public class CastStreamServer {

    private static final String TAG = "echo-cast-stream";
    /** 本服务路由前缀 */
    public static final String PREFIX = "/cast/";
    /** 自测请求标识头：带它的请求是手机自己发的，不算"电视来取流" */
    private static final String PROBE_HEADER = "x-tvbox-cast-probe";
    /** 单次转发超过这个耗时就写进错误日志(电视端卡顿时可据此判断是源站慢还是网络问题) */
    private static final long SLOW_FORWARD_MS = 8000L;

    /** 拉流用的 HTTP 客户端：只管转发，不带任何应用自己的 cookie/拦截器 */
    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            //转发是"边下边转"：源站稍慢时，读超时太短会把连接掐断，电视端表现为卡顿/反复重连。
            //这里给足超时(只在长时间收不到任何数据时才断开)，让电视端尽量平稳播完。
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            //电视端会并发取多个分片，连接池留足(默认 5 个空闲连接，多 CDN 域名时不够)，
            //复用连接能省掉每个分片的 TCP/TLS 握手，明显降低起播与切片的等待
            .connectionPool(new ConnectionPool(8, 5, TimeUnit.MINUTES))
            .retryOnConnectionFailure(true)
            .build();

    /** 投屏请求头暂存：id -> 头信息(转发网络地址时用) */
    private static final Map<String, HashMap<String, String>> HEADERS =
            new LinkedHashMap<String, HashMap<String, String>>() {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, HashMap<String, String>> eldest) {
                    //只留最近若干次投屏的请求头，避免无限增长
                    return size() > 8;
                }
            };
    private static long headerSeed = 0;

    /** 最近一次"其它设备(电视)来取流"的时间与地址 */
    private static final AtomicLong LAST_FETCH_TIME = new AtomicLong(0);
    private static volatile String lastFetchPath = "";

    private static final Pattern URI_ATTR = Pattern.compile("URI=\"([^\"]+)\"");

    /** 电视是否已经来取过流(取最近一次记录的时间，0 表示没有) */
    public static long lastFetchedTime() {
        return LAST_FETCH_TIME.get();
    }

    public static String lastFetchedPath() {
        return lastFetchPath;
    }

    /** 开始一次新的投屏前调用：清掉上一次的取流记录 */
    public static void resetFetched() {
        LAST_FETCH_TIME.set(0);
        lastFetchPath = "";
    }

    /** 投屏地址是否指向本机流服务 */
    public static boolean isLocalCastUrl(String url) {
        return !TextUtils.isEmpty(url) && url.contains(PREFIX);
    }

    // ------------------------------------------------------------------ 地址构造

    /**
     * 本地文件/本地路径 → 电视能拉的 http 流地址(带真实后缀，便于电视识别格式)
     *
     * @return 空字符串表示无法投屏(文件不存在或取不到本机局域网地址)
     */
    public static String buildFileUrl(String path) {
        try {
            String p = path == null ? "" : path.trim();
            if (p.startsWith("file://")) p = p.substring("file://".length());
            if (TextUtils.isEmpty(p)) return "";
            File file = new File(p);
            if (!file.exists() || !file.isFile()) return "";
            String base = ControlManager.get().getAddress(false);
            if (TextUtils.isEmpty(base)) return "";
            return base + "cast/file" + extOf(p) + "?p=" + encode(p);
        } catch (Throwable th) {
            LOG.e(TAG + " buildFileUrl: " + th.getMessage());
            return "";
        }
    }

    /**
     * 需要请求头的网络地址 → 本机转发地址(带原地址的后缀)
     *
     * @param headers 取流时需要带上的请求头(可为空)
     */
    public static String buildStreamUrl(String url, Map<String, String> headers) {
        try {
            if (TextUtils.isEmpty(url) || !url.startsWith("http")) return "";
            String base = ControlManager.get().getAddress(false);
            if (TextUtils.isEmpty(base)) return "";
            String id = "";
            if (headers != null && !headers.isEmpty()) {
                HashMap<String, String> copy = new HashMap<>();
                for (Map.Entry<String, String> entry : headers.entrySet()) {
                    if (entry.getKey() == null || entry.getValue() == null) continue;
                    String key = entry.getKey().trim();
                    if (key.isEmpty()) continue;
                    //Range/Host/Length 由电视这边决定，不能写死
                    if ("range".equalsIgnoreCase(key) || "host".equalsIgnoreCase(key)
                            || "content-length".equalsIgnoreCase(key)) continue;
                    copy.put(key, entry.getValue());
                }
                if (!copy.isEmpty()) {
                    synchronized (HEADERS) {
                        id = String.valueOf(++headerSeed);
                        HEADERS.put(id, copy);
                    }
                }
            }
            String query = "u=" + encode(url) + (id.isEmpty() ? "" : ("&h=" + id));
            return base + "cast/stream" + extOf(url) + "?" + query;
        } catch (Throwable th) {
            LOG.e(TAG + " buildStreamUrl: " + th.getMessage());
            return "";
        }
    }

    /**
     * 投屏前自测：完全按电视的方式去取一次(不带任何手机上的请求头)，
     * 能取到才算地址有效，避免"提示投屏成功、电视却打不开"。
     *
     * @return null 表示自测通过；否则返回失败原因
     */
    public static String probe(String url) {
        if (TextUtils.isEmpty(url)) return "投屏地址为空";
        if (!url.startsWith("http")) {
            return "地址不是网络地址(电视无法访问手机本地路径)";
        }
        Response response = null;
        try {
            Request request = new Request.Builder()
                    .url(url)
                    .header("Range", "bytes=0-1023")
                    .header("User-Agent", "DLNA/1.0")
                    //标识"这是手机自测"，不要算成电视来取流
                    .header(PROBE_HEADER, "1")
                    .build();
            response = CLIENT.newBuilder()
                    .connectTimeout(5, TimeUnit.SECONDS)
                    .readTimeout(6, TimeUnit.SECONDS)
                    .build()
                    .newCall(request)
                    .execute();
            int code = response.code();
            if (code == 200 || code == 206) {
                LOG.i(TAG + "-probe-ok:" + code + " " + url);
                return null;
            }
            if (code == 403 || code == 401) {
                return "该地址需要鉴权(HTTP " + code + ")";
            }
            if (code == 404) {
                return "该地址不存在(HTTP 404)";
            }
            return "HTTP " + code;
        } catch (Throwable th) {
            String msg = th.getMessage() == null ? th.getClass().getSimpleName() : th.getMessage();
            LOG.e(TAG + "-probe-fail:" + msg);
            return msg;
        } finally {
            if (response != null) {
                try {
                    response.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    // ------------------------------------------------------------------ 请求处理

    /**
     * 处理 {@code /cast/...} 请求(由 RemoteServer 转发进来)
     */
    public static NanoHTTPD.Response handle(NanoHTTPD.IHTTPSession session, String uri) {
        String path = uri == null ? "" : uri;
        int queryIndex = path.indexOf('?');
        if (queryIndex >= 0) path = path.substring(0, queryIndex);
        try {
            Map<String, String> parms = session.getParms();
            if (path.startsWith("/cast/file")) {
                return serveFile(session, parms == null ? "" : decode(parms.get("p")));
            }
            if (path.startsWith("/cast/stream")) {
                return serveStream(session, parms == null ? "" : decode(parms.get("u")),
                        parms == null ? null : parms.get("h"));
            }
            return text(NanoHTTPD.Response.Status.NOT_FOUND, "unknown cast path");
        } catch (Throwable th) {
            LOG.e(TAG + "-handle-error:" + th.getMessage());
            return text(NanoHTTPD.Response.Status.INTERNAL_ERROR, "cast error");
        }
    }

    /** 本地文件：支持 Range(206)，电视才能起播/拖动 */
    private static NanoHTTPD.Response serveFile(NanoHTTPD.IHTTPSession session, String path) throws Exception {
        markFetched(session);
        if (TextUtils.isEmpty(path)) return text(NanoHTTPD.Response.Status.NOT_FOUND, "empty path");
        File file = new File(path);
        if (!file.exists() || !file.isFile()) {
            LOG.e(TAG + "-file-missing:" + path);
            return text(NanoHTTPD.Response.Status.NOT_FOUND, "file not found");
        }
        long total = file.length();
        String mime = mimeOf(path);
        long[] range = parseRange(header(session, "range"), total);
        if (range == null) {
            return buildResponse(NanoHTTPD.Response.Status.OK, mime,
                    new AutoCloseInputStream(new FileInputStream(file)), total, session, null);
        }
        long start = range[0];
        long end = range[1];
        long length = end - start + 1;
        FileInputStream input = new FileInputStream(file);
        long skipped = 0;
        while (skipped < start) {
            long step = input.skip(start - skipped);
            if (step <= 0) break;
            skipped += step;
        }
        return buildResponse(NanoHTTPD.Response.Status.PARTIAL_CONTENT, mime,
                new AutoCloseInputStream(input), length, session,
                "bytes " + start + "-" + end + "/" + total);
    }

    /** 网络地址：本机带请求头转发，m3u8 会改写分片/密钥地址一并走本机 */
    private static NanoHTTPD.Response serveStream(NanoHTTPD.IHTTPSession session, String url,
                                                  String headerId) throws Exception {
        markFetched(session);
        if (TextUtils.isEmpty(url) || !url.startsWith("http")) {
            return text(NanoHTTPD.Response.Status.NOT_FOUND, "bad url");
        }
        Request.Builder builder = new Request.Builder().url(url);
        HashMap<String, String> extra = null;
        if (!TextUtils.isEmpty(headerId)) {
            synchronized (HEADERS) {
                HashMap<String, String> cached = HEADERS.get(headerId);
                if (cached != null) extra = new HashMap<>(cached);
            }
        }
        if (extra != null) {
            for (Map.Entry<String, String> entry : extra.entrySet()) {
                builder.header(entry.getKey(), entry.getValue());
            }
        }
        //媒体流转发禁用压缩：OkHttp 会把 gzip 透明解压，导致 Content-Length/Content-Range
        //失效(退化成 chunked、也拿不到 206)，电视端的缓冲与拖动都会受影响
        builder.header("Accept-Encoding", "identity");
        String range = header(session, "range");
        if (!TextUtils.isEmpty(range)) {
            builder.header("Range", range);
        }
        Response response = CLIENT.newCall(builder.build()).execute();
        ResponseBody body = response.body();
        String contentType = response.header("Content-Type", "");
        if (body == null) {
            response.close();
            return text(NanoHTTPD.Response.Status.lookup(response.code()), "empty body");
        }
        if (isM3u8(url, contentType)) {
            String playlist = body.string();
            body.close();
            response.close();
            String rewritten = rewritePlaylist(playlist, url, headerId);
            byte[] bytes = rewritten.getBytes("UTF-8");
            return buildResponse(NanoHTTPD.Response.Status.OK, "application/vnd.apple.mpegurl",
                    new ByteArrayInputStream(bytes), bytes.length, session, null);
        }
        int code = response.code() == 206 ? 206 : 200;
        String mime = TextUtils.isEmpty(contentType) ? mimeOf(url) : contentType;
        long length = body.contentLength();
        //转发流包一层"读完自动关闭"：NanoHTTPD 不会关闭交给它的流，
        //不包的话每次取流都漏一个 OkHttp 连接，电视播久了连接越积越多就会卡
        InputStream stream = new ForwardStream(body.byteStream(), response, url);
        if (length < 0) {
            //长度未知(分块)：用 chunked 回给电视
            NanoHTTPD.Response chunked = NanoHTTPD.newChunkedResponse(
                    NanoHTTPD.Response.Status.lookup(code), mime, stream);
            chunked.addHeader("Accept-Ranges", "bytes");
            chunked.addHeader("Cache-Control", "no-cache");
            return chunked;
        }
        return buildResponse(NanoHTTPD.Response.Status.lookup(code), mime, stream, length, session,
                response.header("Content-Range"));
    }

    /**
     * 改写 m3u8：所有分片/密钥/初始化段地址都换成走本机，
     * 这样电视拿不到原请求头也能播(由本机去补请求头)。
     */
    private static String rewritePlaylist(String playlist, String playlistUrl, String headerId) {
        if (TextUtils.isEmpty(playlist)) return "";
        String base = baseOf(playlistUrl);
        //本机地址只取一次：getAddress 内部要走 WifiManager 的跨进程查询，
        //播放列表动辄上千行，逐行取一次会把改写拖慢几百毫秒甚至几秒
        String serverBase = ControlManager.get().getAddress(false);
        StringBuilder sb = new StringBuilder();
        String[] lines = playlist.split("\n");
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty()) {
                sb.append("\n");
                continue;
            }
            if (line.startsWith("#")) {
                sb.append(rewriteTag(raw, base, headerId, serverBase)).append("\n");
            } else {
                sb.append(castMediaUrl(resolve(base, line), headerId, serverBase)).append("\n");
            }
        }
        String result = sb.toString();
        LOG.i(TAG + "-m3u8-rewrite:" + playlistUrl);
        return result;
    }

    /** 把标签里的 URI="..." 改成走本机 */
    private static String rewriteTag(String raw, String base, String headerId, String serverBase) {
        try {
            Matcher matcher = URI_ATTR.matcher(raw);
            StringBuffer buffer = new StringBuffer();
            while (matcher.find()) {
                String target = resolve(base, matcher.group(1));
                String replacement = Matcher.quoteReplacement(
                        "URI=\"" + castMediaUrl(target, headerId, serverBase) + "\"");
                matcher.appendReplacement(buffer, replacement);
            }
            matcher.appendTail(buffer);
            return buffer.toString();
        } catch (Throwable th) {
            return raw;
        }
    }

    /** 分片/密钥地址 → 本机绝对地址(必须是绝对地址，否则电视会按自己的基准去拼) */
    private static String castMediaUrl(String url, String headerId, String serverBase) {
        if (TextUtils.isEmpty(url)) return url;
        if (isLocalCastUrl(url)) return url;
        if (TextUtils.isEmpty(serverBase)) return url;
        return serverBase + "cast/stream" + extOf(url) + "?u=" + encode(url)
                + (TextUtils.isEmpty(headerId) ? "" : ("&h=" + headerId));
    }

    /** 取播放列表所在目录，用于把相对路径补成绝对地址 */
    private static String baseOf(String url) {
        if (TextUtils.isEmpty(url)) return "";
        int query = url.indexOf('?');
        String clean = query >= 0 ? url.substring(0, query) : url;
        int slash = clean.lastIndexOf('/');
        return slash > "https://".length() ? clean.substring(0, slash + 1) : clean;
    }

    /** 相对地址 → 绝对地址 */
    private static String resolve(String base, String uri) {
        if (TextUtils.isEmpty(uri)) return uri;
        if (uri.startsWith("http://") || uri.startsWith("https://")) return uri;
        if (uri.startsWith("//")) return "http:" + uri;
        if (TextUtils.isEmpty(base)) return uri;
        if (uri.startsWith("/")) {
            //绝对路径：拼到 协议://主机 后面
            try {
                java.net.URL url = new java.net.URL(base);
                return url.getProtocol() + "://" + url.getAuthority() + uri;
            } catch (Throwable ignored) {
                return uri;
            }
        }
        return base + uri;
    }

    // ------------------------------------------------------------------ 工具

    /** 记录"有其它设备来取流"(手机自己探测的请求不算) */
    private static void markFetched(NanoHTTPD.IHTTPSession session) {
        try {
            //手机自测请求会带这个头，不算"电视来取流"
            if ("1".equals(header(session, PROBE_HEADER))) return;
            String remote = session.getRemoteIpAddress();
            if (TextUtils.isEmpty(remote) || "127.0.0.1".equals(remote) || "::1".equals(remote)) return;
            LAST_FETCH_TIME.set(System.currentTimeMillis());
            lastFetchPath = session.getUri();
            LOG.i(TAG + "-fetched-from:" + remote + " " + lastFetchPath);
        } catch (Throwable ignored) {
        }
    }

    private static String header(NanoHTTPD.IHTTPSession session, String name) {
        try {
            Map<String, String> headers = session.getHeaders();
            if (headers == null || TextUtils.isEmpty(name)) return "";
            String value = headers.get(name);
            if (value != null) return value;
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) {
                    return entry.getValue();
                }
            }
            return "";
        } catch (Throwable th) {
            return "";
        }
    }

    /**
     * 构造响应：HEAD 只回头部；其余按固定长度回，并带上 Accept-Ranges/Content-Range
     */
    private static NanoHTTPD.Response buildResponse(NanoHTTPD.Response.Status status, String mime,
                                                    InputStream stream, long length,
                                                    NanoHTTPD.IHTTPSession session,
                                                    String contentRange) {
        NanoHTTPD.Response response;
        if (session != null && session.getMethod() == NanoHTTPD.Method.HEAD) {
            //HEAD 只回头部：流不会被读，也就没机会自动关闭，这里直接收掉
            closeQuietly(stream);
            response = NanoHTTPD.newFixedLengthResponse(status, mime, "");
        } else {
            response = NanoHTTPD.newFixedLengthResponse(status, mime, stream, length);
        }
        response.addHeader("Accept-Ranges", "bytes");
        if (!TextUtils.isEmpty(contentRange)) {
            response.addHeader("Content-Range", contentRange);
        }
        response.addHeader("Cache-Control", "no-cache");
        return response;
    }

    /** 关闭流(不抛异常) */
    private static void closeQuietly(InputStream stream) {
        if (stream == null) return;
        try {
            stream.close();
        } catch (Throwable ignored) {
        }
    }

    /**
     * 解析 Range 头：支持 {@code bytes=start-end}、{@code bytes=start-}、{@code bytes=-suffix}
     *
     * @return {start, end}；解析不出或不可满足时返回 null(按整文件下发)
     */
    private static long[] parseRange(String header, long total) {
        try {
            if (TextUtils.isEmpty(header) || total <= 0) return null;
            String value = header.trim().toLowerCase(Locale.US);
            if (!value.startsWith("bytes=")) return null;
            value = value.substring("bytes=".length()).trim();
            int comma = value.indexOf(',');
            if (comma >= 0) value = value.substring(0, comma).trim();
            int dash = value.indexOf('-');
            if (dash < 0) return null;
            String startText = value.substring(0, dash).trim();
            String endText = value.substring(dash + 1).trim();
            long start;
            long end;
            if (startText.isEmpty()) {
                long suffix = Long.parseLong(endText);
                if (suffix <= 0) return null;
                start = Math.max(0, total - suffix);
                end = total - 1;
            } else {
                start = Long.parseLong(startText);
                end = endText.isEmpty() ? total - 1 : Math.min(Long.parseLong(endText), total - 1);
            }
            if (start < 0 || start >= total || end < start) return null;
            return new long[]{start, end};
        } catch (Throwable th) {
            return null;
        }
    }

    /** 按后缀给 Content-Type：电视多数按 MIME/后缀选播放器 */
    private static String mimeOf(String name) {
        String value = name == null ? "" : name.toLowerCase(Locale.US);
        int query = value.indexOf('?');
        if (query >= 0) value = value.substring(0, query);
        if (value.endsWith(".m3u8")) return "application/vnd.apple.mpegurl";
        if (value.endsWith(".ts")) return "video/mp2t";
        if (value.endsWith(".mp4") || value.endsWith(".m4v")) return "video/mp4";
        if (value.endsWith(".mkv")) return "video/x-matroska";
        if (value.endsWith(".flv")) return "video/x-flv";
        if (value.endsWith(".avi")) return "video/x-msvideo";
        if (value.endsWith(".mov")) return "video/quicktime";
        if (value.endsWith(".webm")) return "video/webm";
        if (value.endsWith(".mp3")) return "audio/mpeg";
        if (value.endsWith(".m4a") || value.endsWith(".aac")) return "audio/mp4";
        return "application/octet-stream";
    }

    private static boolean isM3u8(String url, String contentType) {
        String type = contentType == null ? "" : contentType.toLowerCase(Locale.US);
        if (type.contains("mpegurl") || type.contains("m3u")) return true;
        String value = url == null ? "" : url.toLowerCase(Locale.US);
        int query = value.indexOf('?');
        if (query >= 0) value = value.substring(0, query);
        return value.endsWith(".m3u8") || value.endsWith(".m3u");
    }

    /** 取地址后缀(用于投屏 URL 上带一个电视看得懂的文件名) */
    private static String extOf(String url) {
        try {
            String value = url == null ? "" : url.toLowerCase(Locale.US);
            int query = value.indexOf('?');
            if (query >= 0) value = value.substring(0, query);
            int dot = value.lastIndexOf('.');
            int slash = value.lastIndexOf('/');
            if (dot > slash && dot >= 0) {
                String ext = value.substring(dot);
                if (ext.length() <= 6 && ext.matches("\\.[a-z0-9]+")) return ext;
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static String encode(String value) {
        try {
            String base64 = Base64.encodeToString(value.getBytes("UTF-8"),
                    Base64.DEFAULT | Base64.URL_SAFE | Base64.NO_WRAP);
            return URLEncoder.encode(base64, "UTF-8");
        } catch (Throwable th) {
            return "";
        }
    }

    private static String decode(String value) {
        try {
            if (TextUtils.isEmpty(value)) return "";
            String base64 = URLDecoder.decode(value, "UTF-8");
            return new String(Base64.decode(base64, Base64.DEFAULT | Base64.URL_SAFE | Base64.NO_WRAP),
                    "UTF-8");
        } catch (Throwable th) {
            return "";
        }
    }

    private static NanoHTTPD.Response text(NanoHTTPD.Response.Status status, String message) {
        return NanoHTTPD.newFixedLengthResponse(status, NanoHTTPD.MIME_PLAINTEXT, message);
    }

    /** 清理不再需要的请求头暂存(只保留最近一次投屏的，避免长期占用内存) */
    public static void clearHeaders() {
        synchronized (HEADERS) {
            while (HEADERS.size() > 1) {
                Iterator<String> iterator = HEADERS.keySet().iterator();
                if (!iterator.hasNext()) break;
                iterator.next();
                iterator.remove();
            }
        }
    }

    /**
     * 转发流：顺带记录这次转发花了多久。
     *
     * <p>电视端"卡"到底是源站慢、还是手机这一侧的问题，光看现象分不出来；
     * 明显偏慢的转发会写进 设置-错误日志，方便对上号。
     */
    private static final class ForwardStream extends AutoCloseInputStream {
        private final String url;
        private final long startTime = System.currentTimeMillis();

        ForwardStream(InputStream in, Response response, String url) {
            super(in, response);
            this.url = url;
        }

        @Override
        public void closeQuietly() {
            boolean alreadyClosed = isClosed();
            super.closeQuietly();
            if (alreadyClosed) return;
            long cost = System.currentTimeMillis() - startTime;
            if (cost >= SLOW_FORWARD_MS) {
                LOG.e(TAG + "-forward-slow:" + cost + "ms " + url);
                ErrorLogger.record(ErrorLogger.TYPE_PLAY, "投屏转发较慢 " + cost + "ms " + url);
            } else {
                LOG.i(TAG + "-forward-done:" + cost + "ms " + url);
            }
        }
    }
}
