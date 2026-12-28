package com.github.tvbox.osc.util;

import android.content.Context;
import android.os.Build;
import android.text.TextUtils;
import android.view.Display;
import android.view.WindowManager;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.Format;
import com.google.android.exoplayer2.util.MimeTypes;
import com.google.android.exoplayer2.video.ColorInfo;

/**
 * HDR 画质识别与设备能力检测。
 *
 * <p>能力说明：
 * <ul>
 *     <li>EXO：可以从 {@link Format#colorInfo} 精确读到 color transfer / primaries，
 *     从而识别 HDR10(PQ/ST2084)、HLG 与 Dolby Vision，用于角标显示；</li>
 *     <li>IJK：native 层不输出色彩元数据(ffmpeg media meta 里没有 color_transfer)，
 *     只能按 codec 名称 + 档次做保守推断(10bit / DV)，因此角标语义为"疑似"；</li>
 *     <li>显示端能力：{@link Display#getHdrCapabilities()}(API 24+) 判断屏幕/电视是否支持 HDR，
 *     不支持时由 {@link #displaySupportsHdr(Context)} 返回 false，播放器据此把 HDR 转成 SDR。</li>
 * </ul>
 */
public class HdrHelper {

    /** 当前播放内容识别出的 HDR 描述，空串表示非 HDR 或未识别 */
    private static volatile String sCurrentHdr = "";

    private HdrHelper() {
    }

    /**
     * 记录当前播放内容的 HDR 描述(由播放器内核在拿到视频格式后调用)
     */
    public static void setCurrentHdr(String hdr) {
        sCurrentHdr = hdr == null ? "" : hdr.trim();
    }

    public static String getCurrentHdr() {
        return sCurrentHdr;
    }

    public static boolean hasHdr() {
        return !TextUtils.isEmpty(sCurrentHdr);
    }

    /**
     * 画质角标后缀，如 " · HDR10"；非 HDR 时返回空串
     */
    public static String getBadgeSuffix() {
        String hdr = sCurrentHdr;
        return TextUtils.isEmpty(hdr) ? "" : " · " + hdr;
    }

    /**
     * 判断 EXO 的 Format 是否 HDR(含 Dolby Vision)
     */
    public static boolean isHdrFormat(Format format) {
        return !TextUtils.isEmpty(describeExo(format));
    }

    /**
     * 解析 EXO 视频格式的 HDR 信息，返回 "HDR10" / "HDR10+" / "HLG" / "DV" 或组合(如 "DV+HDR10")，
     * 非 HDR 返回空串。
     */
    public static String describeExo(Format format) {
        if (format == null) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        String codecs = format.codecs == null ? "" : format.codecs.toLowerCase();
        // Dolby Vision：mime 为 video/dolby-vision 或 codec 串以 dvhe/dvh1/dav1/dvav 开头
        boolean dolbyVision = MimeTypes.VIDEO_DOLBY_VISION.equals(format.sampleMimeType)
                || codecs.startsWith("dvhe") || codecs.startsWith("dvh1")
                || codecs.startsWith("dav1") || codecs.startsWith("dvav");
        if (dolbyVision) {
            append(builder, "DV");
        }
        ColorInfo colorInfo = format.colorInfo;
        if (colorInfo != null && ColorInfo.isTransferHdr(colorInfo)) {
            if (colorInfo.colorTransfer == C.COLOR_TRANSFER_HLG) {
                append(builder, "HLG");
            } else {
                append(builder, isHdr10Plus(format) ? "HDR10+" : "HDR10");
            }
        }
        return builder.toString();
    }

    /**
     * IJK 无法拿到色彩元数据，只能按 codec 名称/档次保守推断。
     * 返回 "DV" 或 "10bit"，无法判断时返回空串。
     */
    public static String describeIjk(String codecName, String codecProfile, String codecLongName, String pixelFormat) {
        String codec = codecName == null ? "" : codecName.toLowerCase().trim();
        String profile = codecProfile == null ? "" : codecProfile.toLowerCase().trim();
        String longName = codecLongName == null ? "" : codecLongName.toLowerCase().trim();
        String pixel = pixelFormat == null ? "" : pixelFormat.toLowerCase().trim();

        if (codec.startsWith("dvh") || codec.startsWith("dav1")
                || longName.contains("dolby vision") || longName.contains("dovi")) {
            return "DV";
        }
        // 10bit 推断：像素格式带 10(如 yuv420p10le / p010)或 HEVC Main10 档次
        boolean tenBitPixel = pixel.contains("10le") || pixel.contains("10be")
                || pixel.contains("p010") || pixel.contains("10bit");
        boolean main10Profile = profile.contains("main 10") || profile.contains("main10")
                || profile.equals("2") || profile.contains("profile 2");
        if (tenBitPixel || main10Profile) {
            return "10bit";
        }
        return "";
    }

    /**
     * 显示端(电视/盒子面板)是否支持 HDR。API 24 以下一律按不支持处理。
     */
    public static boolean displaySupportsHdr(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N || context == null) {
            return false;
        }
        try {
            WindowManager windowManager = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
            if (windowManager == null) {
                return false;
            }
            Display display = windowManager.getDefaultDisplay();
            if (display == null) {
                return false;
            }
            int[] hdrTypes = display.getHdrCapabilities().getSupportedHdrTypes();
            return hdrTypes != null && hdrTypes.length > 0;
        } catch (Throwable th) {
            th.printStackTrace();
            return false;
        }
    }

    /**
     * 是否请求解码器直接把 HDR 转成 SDR(tone mapping)。
     * 仅在显示端不支持 HDR 时启用，避免 HDR 片源在 SDR 屏上发灰、过曝。
     */
    public static boolean shouldToneMapToSdr(Context context) {
        try {
            return !displaySupportsHdr(context);
        } catch (Throwable th) {
            return false;
        }
    }

    /**
     * HDR10+ 的判定只能靠 codec 串/标签中的显式标记(动态元数据在轨道信息里不可见)
     */
    private static boolean isHdr10Plus(Format format) {
        return containsIgnoreCase(format.codecs, "hdr10+") || containsIgnoreCase(format.label, "hdr10+");
    }

    private static boolean containsIgnoreCase(String source, String target) {
        return source != null && source.toLowerCase().contains(target);
    }

    private static void append(StringBuilder builder, String value) {
        if (builder.length() > 0) {
            builder.append("+");
        }
        builder.append(value);
    }
}
