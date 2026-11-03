package com.github.tvbox.osc.util;

import android.util.TypedValue;
import android.widget.TextView;

/**
 * 修正"列表项文字突然变大/变小"的问题。
 *
 * <p>本工程的字号是 mm 尺寸(@dimen/ts_xx)，而 mm 是在 <b>inflate/测量时</b>按当时的"密度"换算成 px 的。
 * 本工程的密度由 AndroidAutoSize 按"当前界面的设计基准"动态算出：
 * 竖屏 720、横屏 1280(见 BaseActivity.getSizeInDp())；
 * 而密度是写在<b>全应用共享</b>的 Resources/DisplayMetrics 上的，
 * 播放页、主页、设置页等互相调用 getResources() 时会来回改写它。
 *
 * <p>于是：恰好在"密度被别人改错"的那一瞬间 inflate(或首次绑定)的那个 item，
 * 就会用错误的密度算出字号 → 表现为某个线路/集数的文字突然变大或变小
 * (同一行其它 item 因为早已 inflate 完成，仍然保持原来的 px 字号)。
 *
 * <p>这里在每次绑定时做两件事：
 * 1) 先通过该 View 的 Context(即当前页面)取一次资源 —— 走 BaseActivity.getResources()，
 * 会按本页面的设计基准把密度校正回来；
 * 2) 用刚取到的资源算出 px 并显式设置字号，保证同一行/同一页的字号一致且符合本页设计。
 */
public class TextSizeHelper {

    /** 上一次算出的字号(px)，仅用于打印"字号突变"日志，便于定位 */
    private static volatile float lastPx = -1f;

    public static void apply(TextView textView, int dimenRes) {
        if (textView == null) {
            return;
        }
        try {
            //先触发本页面的 AutoSize 密度校正，再按校正后的资源换算字号
            float size = textView.getContext().getResources().getDimension(dimenRes);
            textView.setTextSize(TypedValue.COMPLEX_UNIT_PX, size);
            if (lastPx > 0 && Math.abs(size - lastPx) > 1f) {
                LOG.i("echo-font-mismatch: " + lastPx + " -> " + size
                        + " (dimen=" + dimenRes + ", density="
                        + textView.getResources().getDisplayMetrics().density + ")");
            }
            lastPx = size;
        } catch (Throwable ignored) {
        }
    }
}
