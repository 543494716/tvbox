package com.github.tvbox.osc.dlna;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.TextUtils;

import com.google.gson.Gson;
import com.github.tvbox.osc.util.LOG;

import org.fourthline.cling.android.AndroidUpnpService;
import org.fourthline.cling.controlpoint.ActionCallback;
import org.fourthline.cling.controlpoint.ControlPoint;
import org.fourthline.cling.model.action.ActionInvocation;
import org.fourthline.cling.model.message.UpnpResponse;
import org.fourthline.cling.model.message.header.STAllHeader;
import org.fourthline.cling.model.meta.RemoteDevice;
import org.fourthline.cling.model.meta.RemoteService;
import org.fourthline.cling.model.types.UDADeviceType;
import org.fourthline.cling.model.types.UDAServiceType;
import org.fourthline.cling.registry.DefaultRegistryListener;
import org.fourthline.cling.registry.Registry;
import org.fourthline.cling.support.avtransport.callback.GetPositionInfo;
import org.fourthline.cling.support.avtransport.callback.GetTransportInfo;
import org.fourthline.cling.support.avtransport.callback.Pause;
import org.fourthline.cling.support.avtransport.callback.Play;
import org.fourthline.cling.support.avtransport.callback.Seek;
import org.fourthline.cling.support.avtransport.callback.SetAVTransportURI;
import org.fourthline.cling.support.avtransport.callback.Stop;
import org.fourthline.cling.support.model.PositionInfo;
import org.fourthline.cling.support.model.SeekMode;
import org.fourthline.cling.support.model.TransportInfo;
import org.fourthline.cling.support.renderingcontrol.callback.GetVolume;
import org.fourthline.cling.support.renderingcontrol.callback.SetVolume;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class DLNACastManager extends DefaultRegistryListener implements ServiceConnection {
    private static final UDADeviceType RENDERER_TYPE = new UDADeviceType("MediaRenderer", 1);
    private static final UDAServiceType AVT_TYPE = new UDAServiceType("AVTransport", 1);
    /** 音量控制(RenderingControl)服务，投屏控制面板调音量用 */
    private static final UDAServiceType RCS_TYPE = new UDAServiceType("RenderingControl", 1);
    private static final DLNACastManager INSTANCE = new DLNACastManager();

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Map<String, CastDevice> devices = new LinkedHashMap<>();
    private AndroidUpnpService upnpService;
    private DeviceListener deviceListener;
    private WifiManager.MulticastLock multicastLock;
    private boolean binding;
    /** 正在投屏的设备(投屏控制面板要用它发暂停/快进/音量等指令) */
    private volatile CastDevice currentDevice;
    private volatile boolean casting;

    public static DLNACastManager get() {
        return INSTANCE;
    }

    public void init(Context context) {
        if (upnpService != null || binding) {
            search();
            return;
        }
        Context appContext = context.getApplicationContext();
        acquireMulticastLock(appContext);
        binding = appContext.bindService(new Intent(context, DLNACastService.class), this, Context.BIND_AUTO_CREATE);
        if (!binding) releaseMulticastLock();
    }

    public void release(Context context) {
        try {
            if (upnpService != null) upnpService.getRegistry().removeListener(this);
            context.getApplicationContext().unbindService(this);
        } catch (Exception ignored) {
        }
        upnpService = null;
        binding = false;
        devices.clear();
        //正在投屏时保留当前设备信息，控制面板收起/停止投屏时才清
        if (!casting) currentDevice = null;
        releaseMulticastLock();
    }

    /** 正在投屏的设备(没有则返回 null) */
    public CastDevice getCurrentDevice() {
        return currentDevice;
    }

    /** 是否正在投屏(可用于"点投屏按钮直接打开控制面板") */
    public boolean isCasting() {
        return casting && currentDevice != null;
    }

    private void acquireMulticastLock(Context context) {
        try {
            if (multicastLock != null && multicastLock.isHeld()) return;
            WifiManager wifiManager = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
            if (wifiManager == null) return;
            multicastLock = wifiManager.createMulticastLock("tvbox_dlna_cast");
            multicastLock.setReferenceCounted(false);
            multicastLock.acquire();
        } catch (Exception ignored) {
        }
    }

    private void releaseMulticastLock() {
        try {
            if (multicastLock != null && multicastLock.isHeld()) multicastLock.release();
        } catch (Exception ignored) {
        }
        multicastLock = null;
    }

    public void setDeviceListener(DeviceListener listener) {
        this.deviceListener = listener;
    }

    public void search() {
        if (upnpService != null) {
            upnpService.getControlPoint().search(new STAllHeader());
            loadRegisteredDevices();
        }
    }

    public List<CastDevice> getDevices() {
        return new ArrayList<>(devices.values());
    }

    @Override
    public void onServiceConnected(ComponentName name, IBinder service) {
        binding = false;
        upnpService = (AndroidUpnpService) service;
        upnpService.getRegistry().addListener(this);
        search();
    }

    @Override
    public void onServiceDisconnected(ComponentName name) {
        upnpService = null;
        binding = false;
    }

    @Override
    public void remoteDeviceAdded(Registry registry, RemoteDevice device) {
        if (device.getType().implementsVersion(RENDERER_TYPE)) addDevice(CastDevice.dlna(device));
    }

    @Override
    public void remoteDeviceRemoved(Registry registry, RemoteDevice device) {
        if (device.getType().implementsVersion(RENDERER_TYPE)) removeDevice(CastDevice.dlna(device));
    }

    private void loadRegisteredDevices() {
        if (upnpService == null) return;
        for (org.fourthline.cling.model.meta.Device device : upnpService.getRegistry().getDevices(RENDERER_TYPE)) {
            if (device instanceof RemoteDevice) addDevice(CastDevice.dlna((RemoteDevice) device));
        }
    }

    private void addDevice(final CastDevice device) {
        devices.put(device.getId(), device);
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (deviceListener != null) deviceListener.onDeviceChanged();
            }
        });
    }

    private void removeDevice(final CastDevice device) {
        devices.remove(device.getId());
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (deviceListener != null) deviceListener.onDeviceChanged();
            }
        });
    }

    public void cast(final CastDevice device, final CastVideo video, final CastCallback callback) {
        ControlPoint control = upnpService == null ? null : upnpService.getControlPoint();
        RemoteService service = findAVTransport(device);
        if (control == null || service == null) {
            postFail(callback, "设备离线");
            return;
        }
        LOG.i("dlna-cast start device=" + device.getName() + ", id=" + device.getId() + ", url=" + video.getUrl());
        control.execute(uriAction(control, device, service, video, callback));
    }

    private RemoteService findAVTransport(CastDevice device) {
        return serviceOf(device, AVT_TYPE);
    }

    /** 按 UDN 在注册表里找到该设备的某个服务(AVTransport / RenderingControl) */
    private RemoteService serviceOf(CastDevice device, UDAServiceType type) {
        if (upnpService == null || device == null || type == null) return null;
        for (org.fourthline.cling.model.meta.Device item : upnpService.getRegistry().getDevices(RENDERER_TYPE)) {
            if (!(item instanceof RemoteDevice)) continue;
            RemoteDevice remote = (RemoteDevice) item;
            if (remote.getIdentity().getUdn().getIdentifierString().equals(device.getId())) {
                return remote.findService(type);
            }
        }
        return null;
    }

    private ControlPoint controlPoint() {
        return upnpService == null ? null : upnpService.getControlPoint();
    }

    private SetAVTransportURI uriAction(final ControlPoint control, final CastDevice device, final RemoteService service, final CastVideo video, final CastCallback callback) {
        String metaData = buildMetaData(video);
        return new SetAVTransportURI(service, video.getUrl(), metaData) {
            @Override
            public void success(ActionInvocation invocation) {
                control.execute(playAction(control, device, service, video, callback));
            }

            @Override
            public void failure(ActionInvocation invocation, UpnpResponse operation, String defaultMsg) {
                LOG.e("dlna-cast SetAVTransportURI failure: " + formatResponse(operation, defaultMsg));
                postFail(callback, defaultMsg);
            }
        };
    }

    private Play playAction(final ControlPoint control, final CastDevice device, final RemoteService service, final CastVideo video, final CastCallback callback) {
        return new Play(service) {
            @Override
            public void success(ActionInvocation invocation) {
                //记下"正在投屏的设备"：后续控制面板的暂停/快进/音量都发给它
                currentDevice = device;
                casting = device != null;
                //投屏成功后保活：手机端退到后台时不能被系统冻结、WiFi 也不能休眠，
                //否则本机流服务(电视的取流来源)会断，投屏就停了
                if (casting) CastKeepAliveService.start(device.getName());
                if (video.getPosition() > 0) control.execute(seekAction(service, video.getPosition()));
                postSuccess(callback);
            }

            @Override
            public void failure(ActionInvocation invocation, UpnpResponse operation, String defaultMsg) {
                LOG.e("dlna-cast Play failure: " + formatResponse(operation, defaultMsg));
                postFail(callback, defaultMsg);
            }
        };
    }

    private Seek seekAction(RemoteService service, long position) {
        return new Seek(service, SeekMode.REL_TIME, formatMs(position)) {
            @Override
            public void success(ActionInvocation invocation) {
            }

            @Override
            public void failure(ActionInvocation invocation, UpnpResponse operation, String defaultMsg) {
                LOG.i("dlna-cast Seek ignored: " + formatResponse(operation, defaultMsg));
            }
        };
    }

    private String buildMetaData(CastVideo video) {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" ");
            sb.append("xmlns:dc=\"http://purl.org/dc/elements/1.1/\" ");
            sb.append("xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">");
            sb.append("<item id=\"0\" parentID=\"-1\" restricted=\"0\">");
            sb.append("<dc:title>").append(escapeXml(video.getName())).append("</dc:title>");
            sb.append("<dc:creator></dc:creator>");
            sb.append("<upnp:class>object.item.videoItem</upnp:class>");
            HashMap<String, String> headers = video.getHeaders();
            if (headers != null && !headers.isEmpty()) {
                sb.append("<dc:description>").append(escapeXml(new Gson().toJson(headers))).append("</dc:description>");
            }
            //按地址后缀给出 DLNA 的 MIME：电视多数按它挑播放器，给错会直接提示"资源格式不支持"；
            //再带上标准的 DLNA.ORG 参数(声明支持 Range/可拖动)
            String mime = dlnaMimeOf(video.getUrl());
            sb.append("<res protocolInfo=\"http-get:*:").append(mime)
                    .append(":DLNA.ORG_OP=01;DLNA.ORG_CI=0;")
                    .append("DLNA.ORG_FLAGS=01700000000000000000000000000000\">")
                    .append(escapeXml(video.getUrl())).append("</res>");
            sb.append("</item>");
            sb.append("</DIDL-Lite>");
            return sb.toString();
        } catch (Exception e) {
            LOG.e("dlna-cast metadata failure: " + e.getMessage());
            return "";
        }
    }

    /**
     * 投屏地址对应的 DLNA MIME 类型(按后缀判断，取不到就退回 video/*)
     */
    private String dlnaMimeOf(String url) {
        String value = url == null ? "" : url.toLowerCase(Locale.US);
        int query = value.indexOf('?');
        if (query >= 0) value = value.substring(0, query);
        if (value.endsWith(".m3u8") || value.endsWith(".m3u")) return "application/vnd.apple.mpegurl";
        if (value.endsWith(".ts")) return "video/mp2t";
        if (value.endsWith(".mp4") || value.endsWith(".m4v")) return "video/mp4";
        if (value.endsWith(".mkv")) return "video/x-matroska";
        if (value.endsWith(".flv")) return "video/x-flv";
        if (value.endsWith(".avi")) return "video/x-msvideo";
        if (value.endsWith(".mov")) return "video/quicktime";
        if (value.endsWith(".webm")) return "video/webm";
        return "video/*";
    }

    private String escapeXml(String value) {
        if (value == null) return "";
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("'", "&apos;")
                .replace("\"", "&quot;");
    }

    private String formatMs(long ms) {
        if (ms <= 0) return "00:00:00";
        long s = ms / 1000;
        return String.format(Locale.US, "%02d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60);
    }

    private String formatResponse(UpnpResponse operation, String defaultMsg) {
        if (operation == null) return defaultMsg == null ? "" : defaultMsg;
        return operation.getStatusCode() + " " + operation.getStatusMessage() + " " + (defaultMsg == null ? "" : defaultMsg);
    }

    private void postSuccess(final CastCallback callback) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (callback != null) callback.onResult(true, "");
            }
        });
    }

    private void postFail(final CastCallback callback, final String msg) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (callback != null) callback.onResult(false, msg == null ? "投屏失败" : msg);
            }
        });
    }

    // ------------------------------------------------------------------ 投屏遥控(控制面板用)

    private interface ActionFactory {
        ActionCallback create(RemoteService service);
    }

    /**
     * 给"当前正在投屏的设备"发一条指令
     *
     * @param type AVTransport(播放控制) 或 RenderingControl(音量)
     */
    private void runServiceAction(UDAServiceType type, ActionFactory factory, CastCallback callback) {
        ControlPoint control = controlPoint();
        RemoteService service = serviceOf(currentDevice, type);
        if (control == null || service == null) {
            postFail(callback, "投屏设备已断开");
            return;
        }
        try {
            control.execute(factory.create(service));
        } catch (Throwable th) {
            postFail(callback, th.getMessage() == null ? "指令发送失败" : th.getMessage());
        }
    }

    /** 暂停电视端播放 */
    public void pause(final CastCallback callback) {
        runServiceAction(AVT_TYPE, service -> new Pause(service) {
            @Override
            public void success(ActionInvocation invocation) {
                postSuccess(callback);
            }

            @Override
            public void failure(ActionInvocation invocation, UpnpResponse operation, String defaultMsg) {
                postFail(callback, formatResponse(operation, defaultMsg));
            }
        }, callback);
    }

    /** 继续播放 */
    public void resume(final CastCallback callback) {
        runServiceAction(AVT_TYPE, service -> new Play(service) {
            @Override
            public void success(ActionInvocation invocation) {
                postSuccess(callback);
            }

            @Override
            public void failure(ActionInvocation invocation, UpnpResponse operation, String defaultMsg) {
                postFail(callback, formatResponse(operation, defaultMsg));
            }
        }, callback);
    }

    /**
     * 设置电视端播放倍速。
     *
     * <p>DLNA 是用 AVTransport 的 {@code Play} 动作(可选参数 {@code Speed})表达倍速的，
     * 标准取值就 {@code 1/2}、{@code 1}、{@code 2}、{@code 4} 这几个。
     * <b>是否生效完全取决于电视</b>：不少电视会忽略这个参数、甚至返回错误，
     * 失败时这里会把电视返回的原因提示出来。
     */
    public void setPlaySpeed(final String speed, final CastCallback callback) {
        final String value = TextUtils.isEmpty(speed) ? "1" : speed;
        runServiceAction(AVT_TYPE, service -> {
            org.fourthline.cling.model.meta.Action playAction = service.getAction("Play");
            if (playAction == null) {
                throw new IllegalStateException("电视不支持倍速");
            }
            ActionInvocation invocation = new ActionInvocation(playAction);
            invocation.setInput("InstanceID", "0");
            invocation.setInput("Speed", value);
            return new ActionCallback(invocation) {
                @Override
                public void success(ActionInvocation inv) {
                    postSuccess(callback);
                }

                @Override
                public void failure(ActionInvocation inv, UpnpResponse operation, String defaultMsg) {
                    postFail(callback, formatResponse(operation, defaultMsg));
                }
            };
        }, callback);
    }

    /** 停止投屏(之后本机不再认为在投屏，手机端可以恢复播放) */
    public void stopCast(final CastCallback callback) {
        ControlPoint control = controlPoint();
        RemoteService service = serviceOf(currentDevice, AVT_TYPE);
        if (control == null || service == null) {
            clearCasting();
            postFail(callback, "投屏设备已断开");
            return;
        }
        control.execute(new Stop(service) {
            @Override
            public void success(ActionInvocation invocation) {
                clearCasting();
                postSuccess(callback);
            }

            @Override
            public void failure(ActionInvocation invocation, UpnpResponse operation, String defaultMsg) {
                //电视端没响应也要让本机退出投屏状态，避免手机端一直停着
                clearCasting();
                postFail(callback, formatResponse(operation, defaultMsg));
            }
        });
    }

    /**
     * 投屏指令发出后校验没过（电视没来取流）：退出投屏状态并停掉保活服务，
     * 避免"其实没投上、后台却一直挂着前台服务"。
     */
    public void cancelCasting() {
        clearCasting();
    }

    private void clearCasting() {
        casting = false;
        currentDevice = null;
        //退出投屏：释放保活前台服务(WiFi/CPU 锁与常驻通知)
        CastKeepAliveService.stop();
    }

    /** 跳到指定位置(毫秒) */
    public void seekTo(long positionMs, final CastCallback callback) {
        final String target = formatMs(Math.max(0, positionMs));
        runServiceAction(AVT_TYPE, service -> new Seek(service, SeekMode.REL_TIME, target) {
            @Override
            public void success(ActionInvocation invocation) {
                postSuccess(callback);
            }

            @Override
            public void failure(ActionInvocation invocation, UpnpResponse operation, String defaultMsg) {
                postFail(callback, formatResponse(operation, defaultMsg));
            }
        }, callback);
    }

    /**
     * 快进/快退：先取电视端当前位置再跳。
     * 多数电视不支持"相对跳转"，所以要自己算目标位置。
     */
    public void stepBy(final long deltaMs, final CastCallback callback) {
        getPosition(new PositionCallback() {
            @Override
            public void onPosition(long positionMs, long durationMs) {
                if (positionMs < 0) {
                    postFail(callback, "取不到电视端进度");
                    return;
                }
                long target = positionMs + deltaMs;
                if (target < 0) target = 0;
                if (durationMs > 0 && target > durationMs - 1000) target = Math.max(0, durationMs - 1000);
                seekTo(target, callback);
            }
        });
    }

    /** 调电视端音量(0~100) */
    public void setVolume(int percent, final CastCallback callback) {
        final long value = Math.max(0, Math.min(100, percent));
        runServiceAction(RCS_TYPE, service -> new SetVolume(service, value) {
            @Override
            public void success(ActionInvocation invocation) {
                postSuccess(callback);
            }

            @Override
            public void failure(ActionInvocation invocation, UpnpResponse operation, String defaultMsg) {
                postFail(callback, formatResponse(operation, defaultMsg));
            }
        }, callback);
    }

    /** 取电视端当前音量(取不到回调 -1) */
    public void getVolume(final ValueCallback callback) {
        ControlPoint control = controlPoint();
        RemoteService service = serviceOf(currentDevice, RCS_TYPE);
        if (control == null || service == null) {
            postValue(callback, -1);
            return;
        }
        control.execute(new GetVolume(service) {
            @Override
            public void received(ActionInvocation invocation, int volume) {
                postValue(callback, volume);
            }

            @Override
            public void failure(ActionInvocation invocation, UpnpResponse operation, String defaultMsg) {
                postValue(callback, -1);
            }
        });
    }

    /** 取电视端播放进度与总时长(取不到回调 -1) */
    public void getPosition(final PositionCallback callback) {
        ControlPoint control = controlPoint();
        RemoteService service = serviceOf(currentDevice, AVT_TYPE);
        if (control == null || service == null) {
            postPosition(callback, -1, -1);
            return;
        }
        control.execute(new GetPositionInfo(service) {
            @Override
            public void received(ActionInvocation invocation, PositionInfo info) {
                if (info == null) {
                    postPosition(callback, -1, -1);
                } else {
                    postPosition(callback, info.getTrackElapsedSeconds() * 1000L,
                            info.getTrackDurationSeconds() * 1000L);
                }
            }

            @Override
            public void failure(ActionInvocation invocation, UpnpResponse operation, String defaultMsg) {
                postPosition(callback, -1, -1);
            }
        });
    }

    /** 取电视端播放状态(PLAYING / PAUSED_PLAYBACK / STOPPED...；取不到回调空串) */
    public void getPlayState(final StateCallback callback) {
        ControlPoint control = controlPoint();
        RemoteService service = serviceOf(currentDevice, AVT_TYPE);
        if (control == null || service == null) {
            postState(callback, "");
            return;
        }
        control.execute(new GetTransportInfo(service) {
            @Override
            public void received(ActionInvocation invocation, TransportInfo info) {
                postState(callback, info == null || info.getCurrentTransportState() == null
                        ? "" : String.valueOf(info.getCurrentTransportState()));
            }

            @Override
            public void failure(ActionInvocation invocation, UpnpResponse operation, String defaultMsg) {
                postState(callback, "");
            }
        });
    }

    private void postValue(final ValueCallback callback, final int value) {
        if (callback == null) return;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                callback.onValue(value);
            }
        });
    }

    private void postPosition(final PositionCallback callback, final long positionMs, final long durationMs) {
        if (callback == null) return;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                callback.onPosition(positionMs, durationMs);
            }
        });
    }

    private void postState(final StateCallback callback, final String state) {
        if (callback == null) return;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                callback.onState(state);
            }
        });
    }

    public interface DeviceListener {
        void onDeviceChanged();
    }

    /** 音量等单值回调；-1 表示取不到 */
    public interface ValueCallback {
        void onValue(int value);
    }

    /** 播放进度回调；毫秒，-1 表示取不到 */
    public interface PositionCallback {
        void onPosition(long positionMs, long durationMs);
    }

    /** 播放状态回调；空串表示取不到 */
    public interface StateCallback {
        void onState(String state);
    }

    public interface CastCallback {
        void onResult(boolean success, String msg);
    }
}
