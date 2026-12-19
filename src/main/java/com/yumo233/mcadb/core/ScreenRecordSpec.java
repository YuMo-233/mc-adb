package com.yumo233.mcadb.core;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 屏幕录像（{@code client.screenRecord}）的纯参数与产物描述：帧率 / 时长上下限、帧数、
 * manifest、PNG 尺寸解析。这里不碰 Minecraft，测试能直接跑。
 */
public final class ScreenRecordSpec {

    public static final int MAX_FPS = 10;
    public static final int MAX_SECONDS = 30;
    public static final int DEFAULT_FPS = 5;
    public static final int DEFAULT_SECONDS = 10;

    private static final DateTimeFormatter FRAME_DIR_TIME =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");

    private ScreenRecordSpec() {
    }

    public static int clampFps(int fps) {
        return Math.max(1, Math.min(MAX_FPS, fps));
    }

    public static int clampSeconds(int seconds) {
        return Math.max(1, Math.min(MAX_SECONDS, seconds));
    }

    public static int framesFor(int fps, int seconds) {
        return clampFps(fps) * clampSeconds(seconds);
    }

    /** 帧目录名，形如 {@code mcadb-frames-20260101-000000-000}。 */
    public static String frameDirName(long epochMillis) {
        return "mcadb-frames-" + Instant.ofEpochMilli(epochMillis)
                .atZone(ZoneId.systemDefault()).format(FRAME_DIR_TIME);
    }

    /** 帧文件名，形如 {@code frame-00001.png}。 */
    public static String frameFileName(int index) {
        return String.format("frame-%05d.png", index);
    }

    /** manifest.json 的内容。 */
    public static Map<String, Object> manifest(int fps, int requestedSeconds, int frames,
                                               long durationMs, int width, int height) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("fps", fps);
        out.put("requestedSeconds", requestedSeconds);
        out.put("frames", frames);
        out.put("durationMs", durationMs);
        out.put("width", width);
        out.put("height", height);
        return out;
    }

    /**
     * 从 PNG 字节里读宽高（IHDR，签名 8 字节 + 长度 4 + 类型 4，宽高各 4 字节）。
     * 不是合法 PNG 时返回 {@code null}。
     */
    public static int[] pngSize(byte[] png) {
        if (png == null || png.length < 24) {
            return null;
        }
        int width = readInt(png, 16);
        int height = readInt(png, 20);
        if (width <= 0 || height <= 0) {
            return null;
        }
        return new int[]{width, height};
    }

    private static int readInt(byte[] data, int offset) {
        return ((data[offset] & 0xFF) << 24) | ((data[offset + 1] & 0xFF) << 16)
                | ((data[offset + 2] & 0xFF) << 8) | (data[offset + 3] & 0xFF);
    }
}
