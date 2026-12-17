package com.github.tvbox.osc.util;

import static android.content.Context.UI_MODE_SERVICE;

import android.app.Activity;
import android.app.UiModeManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.telephony.TelephonyManager;
import android.util.DisplayMetrics;
import android.view.WindowManager;

public class ScreenUtils {

    /** TV 判定结果缓存(设备类型在运行期间不会变化) */
    private static Boolean sCachedTv;

    public static double getSqrt(Activity activity) {
        WindowManager wm = activity.getWindowManager();
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getMetrics(dm);
        double x = Math.pow(dm.widthPixels / dm.xdpi, 2);
        double y = Math.pow(dm.heightPixels / dm.ydpi, 2);
        double screenInches = Math.sqrt(x + y);// 屏幕尺寸
        return screenInches;
    }

    private static boolean checkScreenLayoutIsTv(Context context) {
        return (context.getResources().getConfiguration().screenLayout & Configuration.SCREENLAYOUT_SIZE_MASK) > Configuration.SCREENLAYOUT_SIZE_LARGE;
    }

    private static boolean checkIsPhone(Context context) {
        try {
            TelephonyManager telephonyManager = (TelephonyManager) context.getSystemService(Context.TELEPHONY_SERVICE);
            return telephonyManager != null && telephonyManager.getPhoneType() != TelephonyManager.PHONE_TYPE_NONE;
        } catch (Throwable th) {
            return false;
        }
    }

    /**
     * 是否是 TV/盒子设备。
     *
     * <p>依次综合判断：UiModeManager 电视模式、系统特性(FEATURE_TELEVISION /
     * hardware.type.television / leanback 且无触摸屏)、以及"超大屏幕且没有电话功能"的兼容兜底，
     * 避免部分 Android 电视盒子把 UiMode 上报成普通模式时被误判为手机。
     */
    public static boolean isTv(Context context) {
        if (context == null) {
            return false;
        }
        synchronized (ScreenUtils.class) {
            if (sCachedTv != null) {
                return sCachedTv;
            }
            Context appContext = context.getApplicationContext();
            if (appContext == null) {
                appContext = context;
            }
            sCachedTv = detectTv(appContext);
            return sCachedTv;
        }
    }

    private static boolean detectTv(Context context) {
        try {
            UiModeManager uiModeManager = (UiModeManager) context.getSystemService(UI_MODE_SERVICE);
            if (uiModeManager != null && uiModeManager.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        try {
            PackageManager pm = context.getPackageManager();
            if (pm != null) {
                if (pm.hasSystemFeature(PackageManager.FEATURE_TELEVISION)
                        || pm.hasSystemFeature("android.hardware.type.television")) {
                    return true;
                }
                if (pm.hasSystemFeature("android.software.leanback")
                        && !pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            return checkScreenLayoutIsTv(context) && !checkIsPhone(context);
        } catch (Throwable ignored) {
            return false;
        }
    }

}
