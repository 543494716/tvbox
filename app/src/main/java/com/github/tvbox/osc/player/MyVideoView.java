package com.github.tvbox.osc.player;

import android.content.Context;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.Gravity;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.github.tvbox.osc.player.render.SurfaceRenderViewFactory;
import com.github.tvbox.osc.util.HdrHelper;
import com.github.tvbox.osc.util.ImgUtil;
import com.github.tvbox.osc.util.LOG;

import master.flame.danmaku.controller.DrawHandler;
import master.flame.danmaku.danmaku.model.BaseDanmaku;
import master.flame.danmaku.danmaku.model.DanmakuTimer;
import master.flame.danmaku.ui.widget.DanmakuView;
import xyz.doikki.videoplayer.player.AbstractPlayer;
import xyz.doikki.videoplayer.player.VideoView;
import xyz.doikki.videoplayer.render.TextureRenderView;

public class MyVideoView extends VideoView implements DrawHandler.Callback {
    public interface DanmuSeekListener {
        void onDanmuSeek(long position);
    }

    /** HDR 探测的重试上限与间隔(视频格式信息可能晚于 onPrepared 就绪) */
    private static final int HDR_RENDER_CHECK_MAX = 4;
    private static final long HDR_RENDER_CHECK_DELAY = 900L;

    private DanmakuView danmuView;
    private ImageView artworkView;
    private DanmuSeekListener danmuSeekListener;

    private int hdrRenderCheckCount;
    private boolean hdrRenderChecked;
    private boolean hdrRenderSwitched;

    private final Runnable hdrRenderCheckRun = new Runnable() {
        @Override
        public void run() {
            if (checkHdrRender()) {
                return;
            }
            if (hdrRenderCheckCount++ < HDR_RENDER_CHECK_MAX) {
                postDelayed(this, HDR_RENDER_CHECK_DELAY);
            }
        }
    };


    public MyVideoView(@NonNull Context context) {
        super(context, null);
    }

    public MyVideoView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs, 0);
    }

    public MyVideoView(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    public AbstractPlayer getMediaPlayer() {
        return mMediaPlayer;
    }

    public void setArtwork(String url) {
        if (TextUtils.isEmpty(url)) {
            clearArtwork();
            return;
        }
        if (artworkView == null) {
            artworkView = new ImageView(getContext());
            artworkView.setBackgroundColor(android.graphics.Color.BLACK);
            artworkView.setScaleType(ImageView.ScaleType.FIT_CENTER);
            artworkView.setClickable(false);
            artworkView.setFocusable(false);
            int index = mRenderView == null ? 0 : Math.min(1, mPlayerContainer.getChildCount());
            mPlayerContainer.addView(artworkView, index, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER));
        }
        artworkView.setVisibility(VISIBLE);
        ImgUtil.load(url, artworkView, 0, 0, 0, "", ImageView.ScaleType.FIT_CENTER);
    }

    public void clearArtwork() {
        if (artworkView != null) {
            artworkView.setVisibility(GONE);
            artworkView.setImageDrawable(null);
        }
    }

    @Override
    public void onPrepared() {
        super.onPrepared();
        startHdrRenderCheck();
    }

    @Override
    public void onVideoSizeChanged(int videoWidth, int videoHeight) {
        super.onVideoSizeChanged(videoWidth, videoHeight);
        checkHdrRender();
    }

    /**
     * 每次开始播放时重置 HDR 状态，并安排一次延迟探测
     */
    private void startHdrRenderCheck() {
        hdrRenderCheckCount = 0;
        hdrRenderChecked = false;
        hdrRenderSwitched = false;
        removeCallbacks(hdrRenderCheckRun);
        postDelayed(hdrRenderCheckRun, HDR_RENDER_CHECK_DELAY);
    }

    /**
     * 探测当前视频是否 HDR：是则写入 {@link HdrHelper}(供画质角标显示)，
     * 并在使用 TextureView 渲染时自动切换为 SurfaceView
     * —— TextureView 走 GPU 合成，HDR 元数据无法送达显示端，会导致画面发灰。
     *
     * @return true 表示已得到判定结果(无论是否 HDR)
     */
    private boolean checkHdrRender() {
        if (hdrRenderChecked) {
            return true;
        }
        String hdrInfo = queryPlayerHdrInfo();
        if (TextUtils.isEmpty(hdrInfo)) {
            return false;
        }
        hdrRenderChecked = true;
        HdrHelper.setCurrentHdr(hdrInfo);
        LOG.i("echo-hdr-detected:" + hdrInfo);
        if (hdrRenderSwitched || mMediaPlayer == null) {
            return true;
        }
        hdrRenderSwitched = true;
        if (!(mRenderView instanceof TextureRenderView)) {
            return true;
        }
        switchToSurfaceRender();
        return true;
    }

    /**
     * 播放中把 TextureView 渲染切换为 SurfaceView。
     *
     * <p>dkplayer 的渲染视图只在 startPlay() 里通过 addDisplay() 重建，这里直接重建渲染视图，
     * 新的 surface 会由渲染视图自身交回正在播放的播放器，不重启播放、也不修改用户的渲染方式设置。
     */
    private void switchToSurfaceRender() {
        try {
            mRenderViewFactory = SurfaceRenderViewFactory.create();
            addDisplay();
            if (mRenderView != null) {
                mRenderView.setScaleType(mCurrentScreenScaleType);
                mRenderView.setVideoSize(mVideoSize[0], mVideoSize[1]);
            }
            LOG.i("echo-hdr-auto-switch-surface-view");
        } catch (Throwable th) {
            th.printStackTrace();
        }
    }

    /**
     * 从当前播放内核读取 HDR 信息(EXO 精确识别，IJK 按 codec 保守推断)
     */
    private String queryPlayerHdrInfo() {
        try {
            AbstractPlayer player = mMediaPlayer;
            if (player instanceof ExoPlayer) {
                return ((ExoPlayer) player).getHdrInfo();
            }
            if (player instanceof IjkMediaPlayer) {
                return ((IjkMediaPlayer) player).getHdrInfo();
            }
        } catch (Throwable th) {
            th.printStackTrace();
        }
        return "";
    }

    public int[] getVideoSize() {
        return mVideoSize;
    }

    public long getPlaybackPosition() {
        return mCurrentPosition;
    }

    @Override
    public void seekTo(long pos) {
        super.seekTo(pos);
        if (danmuSeekListener != null) {
            danmuSeekListener.onDanmuSeek(pos);
        } else if (haveDanmu()) {
            danmuView.seekTo(pos);
        }
    }

    @Override
    public void resume() {
        super.resume();
        if (haveDanmu()) danmuView.resume();
    }

    @Override
    public void start() {
        super.start();
        if (haveDanmu()) danmuView.resume();
    }

    @Override
    public void pause() {
        super.pause();
        if (haveDanmu()) danmuView.pause();
    }

    @Override
    public void release() {
        super.release();
        if (haveDanmu()) danmuView.release();
    }

    private boolean haveDanmu() {
        return danmuView != null && danmuView.isPrepared();
    }

    public void setDanmuView(DanmakuView view) {
        danmuView = view;
        if (danmuView != null) danmuView.setCallback(this);
    }

    public DanmakuView getDanmuView() {
        return danmuView;
    }

    public void setDanmuSeekListener(DanmuSeekListener listener) {
        danmuSeekListener = listener;
    }

    @Override
    public void prepared() {
        post(() -> {
            if (danmuView == null) return;
            if (isPlaying() && danmuView.isPrepared()) {
                danmuView.start(getCurrentPosition());
            }
        });
    }

    @Override
    public void updateTimer(DanmakuTimer timer) {
    }

    @Override
    public void danmakuShown(BaseDanmaku danmaku) {
    }

    @Override
    public void drawingFinished() {
    }
}
