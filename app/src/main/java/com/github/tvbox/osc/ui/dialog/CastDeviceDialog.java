package com.github.tvbox.osc.ui.dialog;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.dlna.CastDevice;
import com.github.tvbox.osc.dlna.CastStreamServer;
import com.github.tvbox.osc.dlna.CastVideo;
import com.github.tvbox.osc.dlna.DLNACastManager;
import com.github.tvbox.osc.player.thirdparty.RemoteTVBox;
import com.owen.tvrecyclerview.widget.TvRecyclerView;

import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.io.IOException;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import okhttp3.Call;
import okhttp3.Response;

public class CastDeviceDialog extends BaseDialog {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<String, CastDevice> devices = new LinkedHashMap<>();
    private final CastVideo video;
    private final DeviceAdapter adapter = new DeviceAdapter();
    private OnCastListener onCastListener;
    private TextView title;
    private ProgressBar progressBar;
    private TextView tvScanning;
    private TextView tvEmpty;
    private boolean searchFinished;
    /** 本次投屏是否已把指令发出去过(SOAP 成功)：决定校验失败时要不要停掉保活服务 */
    private boolean castCommandSent;

    public CastDeviceDialog(@NonNull @NotNull Context context, CastVideo video) {
        super(context);
        this.video = video;
        setContentView(R.layout.dialog_cast);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        title = findViewById(R.id.title);
        progressBar = findViewById(R.id.progressBar);
        tvScanning = findViewById(R.id.tvScanning);
        tvEmpty = findViewById(R.id.tvEmpty);
        TextView btnRefresh = findViewById(R.id.btnRefresh);
        TextView btnCancel = findViewById(R.id.btnCancel);
        TvRecyclerView list = findViewById(R.id.list);
        list.setAdapter(adapter);
        title.setText("投屏到设备");
        btnRefresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refreshDevices();
            }
        });
        btnCancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismiss();
            }
        });
        searchDevices();
    }

    @Override
    public void dismiss() {
        DLNACastManager.get().setDeviceListener(null);
        //正在投屏时不要断开 UPnP 服务：投屏控制面板(暂停/快进/音量)还要用它
        if (!DLNACastManager.get().isCasting()) {
            DLNACastManager.get().release(getContext());
        }
        super.dismiss();
    }

    public void setOnCastListener(OnCastListener listener) {
        this.onCastListener = listener;
    }

    private void searchDevices() {
        searchFinished = false;
        updateState();
        searchTvBoxDevices();
        searchDlnaDevices();
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                searchFinished = true;
                updateState();
            }
        }, 15000);
    }

    private void refreshDevices() {
        handler.removeCallbacksAndMessages(null);
        DLNACastManager.get().setDeviceListener(null);
        DLNACastManager.get().release(getContext());
        devices.clear();
        adapter.setData(new ArrayList<CastDevice>());
        searchDevices();
    }

    private void searchTvBoxDevices() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                RemoteTVBox tv = new RemoteTVBox();
                RemoteTVBox.searchAvalible(tv.new Callback() {
                    @Override
                    public void found(final String viewHost, boolean end) {
                        handler.post(new Runnable() {
                            @Override
                            public void run() {
                                addDevice(CastDevice.tvbox(viewHost));
                            }
                        });
                    }

                    @Override
                    public void fail(boolean all, boolean end) {
                        if (end) {
                            handler.post(new Runnable() {
                                @Override
                                public void run() {
                                    updateTitle();
                                }
                            });
                        }
                    }
                });
            }
        }).start();
    }

    private void searchDlnaDevices() {
        DLNACastManager.get().setDeviceListener(new DLNACastManager.DeviceListener() {
            @Override
            public void onDeviceChanged() {
                for (CastDevice device : DLNACastManager.get().getDevices()) {
                    addDevice(device);
                }
            }
        });
        DLNACastManager.get().init(getContext());
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                DLNACastManager.get().search();
            }
        }, 1000);
    }

    private void addDevice(CastDevice device) {
        devices.put(device.getType() + ":" + device.getId(), device);
        adapter.setData(new ArrayList<>(devices.values()));
        updateState();
    }

    private void updateTitle() {
        updateState();
    }

    private void updateState() {
        if (title == null) return;
        title.setText("投屏到设备");
        boolean hasDevice = !devices.isEmpty();
        if (progressBar != null) progressBar.setVisibility(!hasDevice && !searchFinished ? View.VISIBLE : View.GONE);
        if (tvScanning != null) tvScanning.setVisibility(!hasDevice && !searchFinished ? View.VISIBLE : View.GONE);
        if (tvEmpty != null) tvEmpty.setVisibility(!hasDevice && searchFinished ? View.VISIBLE : View.GONE);
    }

    private void castToDevice(final CastDevice device) {
        if (device.getType() == CastDevice.TYPE_TVBOX) {
            castToTvBox(device);
            return;
        }
        //投屏前先按"电视的取流方式"(不带手机上的请求头)在本机自测一遍地址：
        //自测不通过就直接告诉用户原因，而不是发完指令就提示"投屏成功"
        Toast.makeText(getContext(), "正在校验投屏地址…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String error = CastStreamServer.probe(video.getUrl());
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (error != null) {
                            recordCastError("投屏地址自测失败：" + error + " | url=" + video.getUrl());
                            handleCastResult(false, "投屏地址电视拉不到：" + error + "，已取消投屏");
                            return;
                        }
                        CastStreamServer.resetFetched();
                        DLNACastManager.get().cast(device, video, new DLNACastManager.CastCallback() {
                            @Override
                            public void onResult(boolean success, String msg) {
                                handleCastResult(success, msg);
                            }
                        });
                    }
                });
            }
        }).start();
    }

    private void castToTvBox(CastDevice device) {
        try {
            String url = buildTvBoxUrl(video.getUrl(), video.getHeaders());
            Map<String, String> params = new HashMap<>();
            params.put("do", "push");
            params.put("url", url);
            RemoteTVBox.post("http://" + device.getId() + "/action", params, new okhttp3.Callback() {
                @Override
                public void onFailure(Call call, IOException e) {
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            handleCastResult(false, "TVBox投屏失败");
                        }
                    });
                }

                @Override
                public void onResponse(Call call, Response response) throws IOException {
                    final boolean ok;
                    try {
                        ok = response.body() != null && "ok".equals(response.body().string());
                    } finally {
                        response.close();
                    }
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            handleCastResult(ok, ok ? "" : "TVBox投屏失败");
                        }
                    });
                }
            });
        } catch (Exception e) {
            handleCastResult(false, "TVBox投屏失败");
        }
    }

    private String buildTvBoxUrl(String url, HashMap<String, String> headers) throws Exception {
        if (headers == null || headers.isEmpty()) return url;
        String json = new org.json.JSONObject(headers).toString();
        return url + "@Headers=" + URLEncoder.encode(json, "UTF-8") + "@";
    }

    private void handleCastResult(boolean success, String msg) {
        if (!success) {
            //指令已经发出去过(SOAP 成功)才说明保活服务被启动过：校验没过就把它停掉，
            //避免"其实没投上、后台还一直挂着前台服务"
            if (castCommandSent) {
                castCommandSent = false;
                DLNACastManager.get().cancelCasting();
            }
            recordCastError("投屏失败：" + msg + " | url=" + video.getUrl());
            Toast.makeText(getContext(), msg == null || msg.length() == 0 ? "投屏失败" : msg, Toast.LENGTH_SHORT).show();
            if (onCastListener != null) onCastListener.onCastFailed();
            return;
        }
        castCommandSent = true;
        //指令已经成功发出：先让手机端立刻暂停，不用等下面的校验(否则电视和手机会同时出声)
        if (onCastListener != null) onCastListener.onCastStarted();
        final String url = video.getUrl();
        //不是本机流服务地址(直连源地址)：只能按"源地址自测通过"来报结果
        if (!CastStreamServer.isLocalCastUrl(url)) {
            Toast.makeText(getContext(), "投屏指令已发送(源地址自测通过)", Toast.LENGTH_SHORT).show();
            if (onCastListener != null) onCastListener.onCastSuccess();
            dismiss();
            return;
        }
        //本机流服务地址：SOAP 成功只代表"指令发出去了"，还要等电视真的来取流才算成功
        Toast.makeText(getContext(), "投屏指令已发送，正在等电视取流…", Toast.LENGTH_SHORT).show();
        final long requestTime = System.currentTimeMillis();
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (CastStreamServer.lastFetchedTime() >= requestTime - 1500) {
                    Toast.makeText(getContext(), "投屏成功，电视已开始播放", Toast.LENGTH_SHORT).show();
                    if (onCastListener != null) onCastListener.onCastSuccess();
                    dismiss();
                    return;
                }
                recordCastError("电视未取流(可能不支持该格式，或与手机不在同一网络) | url=" + url);
                Toast.makeText(getContext(),
                        "电视没有来取流：可能不支持该格式，或与手机不在同一网络。已记入 设置-错误日志",
                        Toast.LENGTH_LONG).show();
                if (onCastListener != null) onCastListener.onCastFailed();
            }
        }, 6000);
    }

    /** 投屏异常写进错误日志(设置-错误日志可查)，便于区分"指令失败"还是"电视拉不到流" */
    private void recordCastError(String detail) {
        try {
            com.github.tvbox.osc.util.ErrorLogger.record(
                    com.github.tvbox.osc.util.ErrorLogger.TYPE_PLAY, "DLNA投屏 " + detail);
        } catch (Throwable ignored) {
        }
    }

    public interface OnCastListener {
        /** 投屏指令已成功发出(手机端可以立刻暂停了) */
        void onCastStarted();

        void onCastSuccess();

        void onCastFailed();
    }

    private class DeviceAdapter extends RecyclerView.Adapter<DeviceAdapter.DeviceHolder> {
        private final List<CastDevice> data = new ArrayList<>();

        void setData(List<CastDevice> devices) {
            data.clear();
            data.addAll(devices);
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public DeviceHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new DeviceHolder(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_cast_device, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull DeviceHolder holder, final int position) {
            final CastDevice device = data.get(position);
            TextView name = holder.itemView.findViewById(R.id.tvDeviceName);
            TextView ip = holder.itemView.findViewById(R.id.tvDeviceIp);
            name.setText(device.getName());
            ip.setText((device.getType() == CastDevice.TYPE_DLNA ? "DLNA  " : "TVBox  ") + device.getId());
            holder.itemView.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    castToDevice(device);
                }
            });
        }

        @Override
        public int getItemCount() {
            return data.size();
        }

        class DeviceHolder extends RecyclerView.ViewHolder {
            DeviceHolder(@NonNull View itemView) {
                super(itemView);
            }
        }
    }
}
