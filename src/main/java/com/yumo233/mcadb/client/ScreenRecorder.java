package com.yumo233.mcadb.client;

import com.yumo233.mcadb.core.FileTransfer;
import com.yumo233.mcadb.core.FunctionRegistry;
import com.yumo233.mcadb.core.ScreenRecordSpec;
import com.yumo233.mcadb.http.JsonUtil;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import net.neoforged.fml.loading.FMLPaths;

/**
 * 屏幕录像（{@code client.screenRecord}）：按 fps 采样截图，PNG 帧落盘到实例
 * run/mcadb-frames-&lt;timestamp&gt;/，并写 manifest.json
 * {fps,requestedSeconds,frames,durationMs,width,height}。
 *
 * <p>帧文件落在 run/ 下，已被 .gitignore 忽略，不会进 git。
 */
public final class ScreenRecorder {

    private static final int FRAME_TIMEOUT_SECONDS = 10;

    private ScreenRecorder() {
    }

    /** 实例 run/ 目录根。 */
    public static Path runRoot() {
        return FMLPaths.GAMEDIR.get().toAbsolutePath().normalize();
    }

    /**
     * 录一段：采样 {@code fps} 帧/秒、持续 {@code seconds} 秒，落盘并返回目录与帧数。
     * 默认 5fps / 10s，fps 上限 10、时长上限 30 秒。
     */
    public static Map<String, Object> record(int fps, int seconds, String outputDir) {
        int safeFps = ScreenRecordSpec.clampFps(fps);
        int safeSeconds = ScreenRecordSpec.clampSeconds(seconds);
        int frames = ScreenRecordSpec.framesFor(safeFps, safeSeconds);
        Path root = runRoot();
        Path dir;
        try {
            String name = (outputDir == null || outputDir.isBlank())
                    ? ScreenRecordSpec.frameDirName(System.currentTimeMillis())
                    : outputDir;
            dir = FileTransfer.resolve(root, name);
        } catch (FileTransfer.Rejected rejected) {
            return FunctionRegistry.error(rejected.code(), rejected.getMessage(), rejected.hint());
        }
        try {
            Files.createDirectories(dir);
            int width = 0;
            int height = 0;
            long intervalMs = Math.max(1L, 1000L / safeFps);
            long started = System.currentTimeMillis();
            for (int i = 1; i <= frames; i++) {
                byte[] png = ScreenshotCapture.capture(FRAME_TIMEOUT_SECONDS);
                if (png != null && png.length > 0) {
                    Files.write(dir.resolve(ScreenRecordSpec.frameFileName(i)), png);
                    if (width == 0) {
                        int[] size = ScreenRecordSpec.pngSize(png);
                        if (size != null) {
                            width = size[0];
                            height = size[1];
                        }
                    }
                }
                long target = started + (long) i * intervalMs;
                long now = System.currentTimeMillis();
                if (target > now) {
                    Thread.sleep(target - now);
                }
            }
            long durationMs = System.currentTimeMillis() - started;
            Map<String, Object> manifest = ScreenRecordSpec.manifest(
                    safeFps, safeSeconds, frames, durationMs, width, height);
            Files.write(dir.resolve("manifest.json"),
                    JsonUtil.toJson(manifest).getBytes(StandardCharsets.UTF_8));
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("dir", dir.toString());
            out.put("relative", root.relativize(dir).toString().replace('\\', '/'));
            out.put("frames", frames);
            out.put("fps", safeFps);
            out.put("seconds", safeSeconds);
            out.put("durationMs", durationMs);
            out.put("manifest", manifest);
            return out;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return FunctionRegistry.error("INTERRUPTED", "screen record interrupted",
                    "重试；一直被打断就换更短的 --seconds");
        } catch (Exception e) {
            return FunctionRegistry.error("SCREENSHOT_FAILED",
                    "screen record failed: " + FunctionRegistry.errorMessage(e),
                    "确认客户端在跑且在世界里（mcadb devices / mcadb status）");
        }
    }
}
