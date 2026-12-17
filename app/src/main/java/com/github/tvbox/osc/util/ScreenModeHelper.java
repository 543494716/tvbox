package com.github.tvbox.osc.util;

import android.content.Context;
import android.content.pm.ActivityInfo;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;

import com.github.tvbox.osc.base.App;
import com.orhanobut.hawk.Hawk;

/**
 * 屏幕方向与系统栏(状态栏/导航栏)的统一处理。
 *
 * 横屏(TV/盒子)保持原有沉浸式全屏；竖屏(手机)则显示系统栏并让内容自动避让，
 * 避免顶部的时间/电量与底部的导航三键遮挡界面。
 */
public class ScreenModeHelper {

    /** 播放页内临时屏向覆盖值(0 表示未覆盖) */
    private static int sPlayerOrientationOverride = 0;

    private ScreenModeHelper() {
    }

    public static void setPlayerOrientationOverride(int orientation) {
        sPlayerOrientationOverride = orientation;
    }

    public static void clearPlayerOrientationOverride() {
        sPlayerOrientationOverride = 0;
    }

    /** 当前的播放页临时屏向覆盖值(0 表示未覆盖) */
    public static int getPlayerOrientationOverride() {
        return sPlayerOrientationOverride;
    }

    /**
     * 当前是否竖屏：优先取播放页临时覆盖，其次取设置项 HawkConfig.SCREEN_ORIENTATION
     * (设置项为"自动"时：手机竖屏、TV/盒子横屏)。
     */
    public static boolean isPortrait() {
        try {
            if (sPlayerOrientationOverride != 0) {
                return sPlayerOrientationOverride == ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT;
            }
            return resolvePortrait(Hawk.get(HawkConfig.SCREEN_ORIENTATION, HawkConfig.SCREEN_ORIENTATION_DEFAULT));
        } catch (Throwable th) {
            // Hawk 未初始化等异常场景,回退到横屏(原有行为)
            return false;
        }
    }

    /**
     * 把屏幕方向设置值换算成当前是否为竖屏。
     * 自动模式按设备类型判断：手机/平板 → 竖屏，TV/盒子 → 横屏。
     */
    private static boolean resolvePortrait(int mode) {
        if (mode == HawkConfig.SCREEN_ORIENTATION_PORTRAIT) {
            return true;
        }
        if (mode == HawkConfig.SCREEN_ORIENTATION_LANDSCAPE) {
            return false;
        }
        try {
            Context context = App.getInstance();
            return context != null && !ScreenUtils.isTv(context);
        } catch (Throwable th) {
            return false;
        }
    }

    /**
     * 是否需要保留系统栏。竖屏保留，横屏沿用沉浸式全屏。
     */
    public static boolean keepSystemBars() {
        return isPortrait();
    }

    /** 播放页(预览/全屏)临时强制隐藏系统栏 */
    private static boolean sForceHideSystemBars = false;

    /**
     * 强制隐藏系统栏(进入视频全屏时调用)。
     *
     * <p>竖屏下默认是"显示系统栏并让内容避让"的，但进入视频全屏时状态栏会留在最上面
     * (看起来就是"上面还有一条"、没有真正全屏)，所以要临时强制沉浸式。
     */
    public static void setForceHideSystemBars(boolean force) {
        sForceHideSystemBars = force;
    }

    public static void clearForceHideSystemBars() {
        sForceHideSystemBars = false;
    }

    public static boolean isForceHideSystemBars() {
        return sForceHideSystemBars;
    }

    /**
     * 设置项对应的屏幕方向值(无视播放页临时覆盖)，播放页"全屏/横竖屏"按钮与返回键以它为基准。
     */
    public static int getSettingOrientation() {
        return isSettingPortrait()
                ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;
    }

    /**
     * 设置项是否为竖屏
     */
    public static boolean isSettingPortrait() {
        try {
            return resolvePortrait(Hawk.get(HawkConfig.SCREEN_ORIENTATION, HawkConfig.SCREEN_ORIENTATION_DEFAULT));
        } catch (Throwable th) {
            return false;
        }
    }

    /**
     * 按当前屏幕模式应用系统栏状态：
     * 竖屏 -> 清除 FLAG_FULLSCREEN 与全部沉浸式 flag，由系统为内容预留状态栏/导航栏区域；
     * 横屏 -> 保持原有沉浸式全屏。
     */
    public static void applySystemUi(Window window) {
        if (window == null) {
            return;
        }
        try {
            View decorView = window.getDecorView();
            int uiOptions = decorView.getSystemUiVisibility();
            if (keepSystemBars() && !sForceHideSystemBars) {
                //主题里声明了 windowFullscreen,需要一并清除该 window flag 才能重新显示状态栏
                window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
                uiOptions &= ~View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
                uiOptions &= ~View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
                uiOptions &= ~View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN;
                uiOptions &= ~View.SYSTEM_UI_FLAG_HIDE_NAVIGATION;
                uiOptions &= ~View.SYSTEM_UI_FLAG_FULLSCREEN;
                uiOptions &= ~View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
            } else {
                uiOptions |= View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
                uiOptions |= View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
                uiOptions |= View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN;
                uiOptions |= View.SYSTEM_UI_FLAG_HIDE_NAVIGATION;
                uiOptions |= View.SYSTEM_UI_FLAG_FULLSCREEN;
                uiOptions |= View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
            }
            decorView.setSystemUiVisibility(uiOptions);
        } catch (Throwable th) {
            th.printStackTrace();
        }
    }
}
