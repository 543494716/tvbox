package com.github.tvbox.osc.ui.dialog;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.dlna.CastDevice;
import com.github.tvbox.osc.dlna.DLNACastManager;
import com.github.tvbox.osc.ui.adapter.SelectDialogAdapter;
import com.github.tvbox.osc.util.FastClickCheckUtil;

import org.jetbrains.annotations.NotNull;

import java.util.Arrays;
import java.util.Locale;

/**
 * 投屏控制面板：暂停/继续、快进快退、音量调节、停止投屏。
 *
 * <p>投屏成功后画面在电视端，手机只当遥控器：指令通过 DLNA 的
 * AVTransport(播放控制) 与 RenderingControl(音量) 发给电视，
 * 并定时读取电视端的进度/状态/音量显示出来。
 */
public class CastControlDialog extends BaseDialog {

    /** 停止投屏后回调(调用方据此让手机端恢复播放) */
    public interface OnCastStoppedListener {
        void onCastStopped();
    }

    /** 电视端状态轮询间隔 */
    private static final long POLL_INTERVAL = 1500L;
    /** 每次调音量的步进 */
    private static final int VOLUME_STEP = 5;
    /** 音量未知时"音量+"的起点 */
    private static final int VOLUME_DEFAULT = 30;
    /** 倍速选项：显示文本 + 发给电视的 DLNA Speed 值(标准取值 1/2、1、2、4) */
    private static final String[] SPEED_LABELS = {"0.5x", "1.0x", "1.5x", "2.0x"};
    private static final String[] SPEED_VALUES = {"1/2", "1", "1.5", "2"};
    /** 默认倍速在 SPEED_LABELS 中的下标(1.0x) */
    private static final int SPEED_DEFAULT_INDEX = 1;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView tvStatus;
    private TextView tvVolume;
    private TextView btnPlayPause;
    private TextView btnSpeed;

    private boolean playing = true;
    private int volume = -1;
    private long positionMs = -1;
    private long durationMs = -1;
    private boolean polling;
    private int speedIndex = SPEED_DEFAULT_INDEX;
    private OnCastStoppedListener stopListener;

    public CastControlDialog(@NonNull @NotNull Context context) {
        super(context, R.style.CustomDialogStyleDim);
        setContentView(R.layout.dialog_cast_control);
        init();
    }

    public void setOnCastStoppedListener(OnCastStoppedListener listener) {
        this.stopListener = listener;
    }

    private void init() {
        CastDevice device = DLNACastManager.get().getCurrentDevice();
        TextView title = findViewById(R.id.tvCastControlTitle);
        title.setText(device == null ? "投屏控制" : "投屏控制 · " + device.getName());
        tvStatus = findViewById(R.id.tvCastControlStatus);
        tvVolume = findViewById(R.id.tvCastVolume);
        btnPlayPause = findViewById(R.id.btnCastPlayPause);

        findViewById(R.id.btnCastBack15).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                DLNACastManager.get().stepBy(-15000L, actionCallback("快退"));
            }
        });
        findViewById(R.id.btnCastForward15).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                DLNACastManager.get().stepBy(15000L, actionCallback("快进"));
            }
        });
        btnPlayPause.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                if (playing) {
                    DLNACastManager.get().pause(actionCallback("暂停"));
                } else {
                    DLNACastManager.get().resume(actionCallback("继续播放"));
                }
                //先乐观更新界面，下一次轮询会用电视端的真实状态纠正
                playing = !playing;
                updateUi();
            }
        });
        findViewById(R.id.btnCastVolumeDown).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                changeVolume(-VOLUME_STEP);
            }
        });
        findViewById(R.id.btnCastVolumeUp).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                changeVolume(VOLUME_STEP);
            }
        });
        btnSpeed = findViewById(R.id.btnCastSpeed);
        btnSpeed.setText("倍速 " + SPEED_LABELS[speedIndex]);
        btnSpeed.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                chooseSpeed();
            }
        });
        findViewById(R.id.btnCastSeek).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                showSeekDialog();
            }
        });
        findViewById(R.id.btnCastStop).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                DLNACastManager.get().stopCast(new DLNACastManager.CastCallback() {
                    @Override
                    public void onResult(boolean success, String msg) {
                        Toast.makeText(getContext(), "已停止投屏", Toast.LENGTH_SHORT).show();
                        if (stopListener != null) stopListener.onCastStopped();
                        dismiss();
                    }
                });
            }
        });
        findViewById(R.id.btnCastClose).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                dismiss();
            }
        });

        updateUi();
        startPolling();
    }

    /** 遥控指令的通用结果提示：失败时说清是什么操作失败 */
    private DLNACastManager.CastCallback actionCallback(final String action) {
        return new DLNACastManager.CastCallback() {
            @Override
            public void onResult(boolean success, String msg) {
                if (!success) {
                    Toast.makeText(getContext(),
                            action + "失败：" + (TextUtils.isEmpty(msg) ? "电视端未响应" : msg),
                            Toast.LENGTH_SHORT).show();
                }
            }
        };
    }

    /** 调音量：不知道当前音量时以默认值为起点 */
    private void changeVolume(int delta) {
        int current = volume < 0 ? VOLUME_DEFAULT : volume;
        int target = Math.max(0, Math.min(100, current + delta));
        volume = target;
        updateUi();
        DLNACastManager.get().setVolume(target, actionCallback("调节音量"));
    }

    /** 手动输入时间跳转：电视端按绝对位置 Seek */
    private void showSeekDialog() {
        CastSeekDialog dialog = new CastSeekDialog(getContext());
        dialog.setOnSeekListener(new CastSeekDialog.OnSeekListener() {
            @Override
            public void onSeek(long position) {
                //先乐观更新界面，下一次轮询会用电视端的真实进度纠正
                positionMs = position;
                updateUi();
                DLNACastManager.get().seekTo(position, actionCallback("跳转"));
            }
        });
        dialog.show();
    }

    /** 选电视端播放倍速(是否生效取决于电视是否支持) */
    private void chooseSpeed() {
        final SelectDialog<String> dialog = new SelectDialog<>(getContext());
        dialog.setTip("电视播放倍速");
        dialog.setAdapter(new SelectDialogAdapter.SelectDialogInterface<String>() {
            @Override
            public void click(String value, int pos) {
                dialog.dismiss();
                applySpeed(pos);
            }

            @Override
            public String getDisplay(String val) {
                return val;
            }
        }, SelectDialogAdapter.stringDiff, Arrays.asList(SPEED_LABELS), speedIndex);
        dialog.show();
    }

    private void applySpeed(final int index) {
        speedIndex = index;
        if (btnSpeed != null) btnSpeed.setText("倍速 " + SPEED_LABELS[index]);
        DLNACastManager.get().setPlaySpeed(SPEED_VALUES[index], new DLNACastManager.CastCallback() {
            @Override
            public void onResult(boolean success, String msg) {
                if (success) {
                    Toast.makeText(getContext(), "已请求电视切到 " + SPEED_LABELS[index], Toast.LENGTH_SHORT).show();
                    return;
                }
                //多数电视不支持倍速：退回 1.0x 并把电视的原因说清楚
                speedIndex = SPEED_DEFAULT_INDEX;
                if (btnSpeed != null) btnSpeed.setText("倍速 " + SPEED_LABELS[SPEED_DEFAULT_INDEX]);
                Toast.makeText(getContext(),
                        "电视不支持该倍速" + (TextUtils.isEmpty(msg) ? "" : "：" + msg),
                        Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void startPolling() {
        polling = true;
        handler.postDelayed(pollRunnable, 300L);
    }

    private final Runnable pollRunnable = new Runnable() {
        @Override
        public void run() {
            if (!polling) return;
            DLNACastManager.get().getPlayState(new DLNACastManager.StateCallback() {
                @Override
                public void onState(String state) {
                    if (!polling) return;
                    if (!TextUtils.isEmpty(state)) {
                        String value = state.toUpperCase(Locale.US);
                        playing = !value.contains("PAUSE") && !value.contains("STOP");
                    }
                    updateUi();
                }
            });
            DLNACastManager.get().getPosition(new DLNACastManager.PositionCallback() {
                @Override
                public void onPosition(long position, long duration) {
                    if (!polling) return;
                    positionMs = position;
                    durationMs = duration;
                    updateUi();
                }
            });
            if (volume < 0) {
                DLNACastManager.get().getVolume(new DLNACastManager.ValueCallback() {
                    @Override
                    public void onValue(int value) {
                        if (!polling) return;
                        volume = value;
                        updateUi();
                    }
                });
            }
            handler.postDelayed(this, POLL_INTERVAL);
        }
    };

    private void updateUi() {
        if (tvStatus != null) {
            tvStatus.setText((playing ? "播放中" : "已暂停")
                    + " · " + formatTime(positionMs) + " / " + formatTime(durationMs));
        }
        if (btnPlayPause != null) {
            btnPlayPause.setText(playing ? "暂停" : "继续");
        }
        if (tvVolume != null) {
            tvVolume.setText(volume < 0 ? "音量 --" : "音量 " + volume);
        }
    }

    private static String formatTime(long ms) {
        if (ms < 0) return "--:--:--";
        long total = ms / 1000;
        return String.format(Locale.US, "%02d:%02d:%02d", total / 3600, (total % 3600) / 60, total % 60);
    }

    @Override
    public void dismiss() {
        polling = false;
        handler.removeCallbacksAndMessages(null);
        //只是关掉面板(还在投屏)就保留 UPnP 连接，方便再次打开面板；
        //已经停止投屏则顺手断开，省电
        if (!DLNACastManager.get().isCasting()) {
            DLNACastManager.get().release(getContext());
        }
        super.dismiss();
    }
}
