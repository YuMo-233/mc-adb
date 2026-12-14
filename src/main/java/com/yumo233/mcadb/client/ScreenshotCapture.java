package com.yumo233.mcadb.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.yumo233.mcadb.api.ScaffoldResult;
import com.yumo233.mcadb.core.ScaffoldServer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.neoforged.neoforge.client.event.RenderFrameEvent;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 截图（spec §5）。
 * <p>
 * 请求排队，在 {@link RenderFrameEvent.Post}（渲染线程，帧已画完）里用
 * {@link Screenshot#takeScreenshot} 读主渲染目标的颜色附件，转 PNG 后完成 future。
 * 永远不在非渲染线程调 GL。排队上限 {@value #MAX_PENDING}，超过直接 {@code busy}。
 */
public final class ScreenshotCapture {

    private static final int MAX_PENDING = 4;
    private static final Object LOCK = new Object();
    private static final Deque<CompletableFuture<byte[]>> PENDING = new ArrayDeque<>();

    private static volatile long lastCaptureMillis;

    private ScreenshotCapture() {
    }

    /** 请求一帧截图，阻塞等待 PNG 字节。 */
    public static byte[] capture(int timeoutSeconds) throws Exception {
        CompletableFuture<byte[]> future = new CompletableFuture<>();
        synchronized (LOCK) {
            if (PENDING.size() >= MAX_PENDING) {
                throw new IllegalStateException("busy");
            }
            PENDING.add(future);
        }
        try {
            return future.get(timeoutSeconds, TimeUnit.SECONDS);
        } catch (TimeoutException timeoutException) {
            synchronized (LOCK) {
                PENDING.remove(future);
            }
            throw new ScaffoldServer.ServerCallTimeoutException("timeout after " + timeoutSeconds + "s waiting for screenshot");
        } catch (InterruptedException interruptedException) {
            Thread.currentThread().interrupt();
            synchronized (LOCK) {
                PENDING.remove(future);
            }
            throw new IllegalStateException("interrupted", interruptedException);
        } catch (java.util.concurrent.ExecutionException executionException) {
            Throwable cause = executionException.getCause() == null ? executionException : executionException.getCause();
            if (cause instanceof Exception exception) {
                throw exception;
            }
            throw new IllegalStateException(cause.toString(), cause);
        }
    }

    /** 把截图包成二进制结果（HTTP 层直接写 image/png）。 */
    public static ScaffoldResult captureResult(int timeoutSeconds) throws Exception {
        return ScaffoldResult.binary("image/png", capture(timeoutSeconds));
    }

    /** 最近一次截图耗时（毫秒），-1 表示还没截过。 */
    public static long lastCaptureMillis() {
        return lastCaptureMillis;
    }

    /** 每帧末尾调用（渲染线程）。 */
    public static void onRenderFrame(RenderFrameEvent.Post event) {
        CompletableFuture<byte[]> future;
        synchronized (LOCK) {
            future = PENDING.poll();
        }
        if (future == null) {
            return;
        }
        long start = System.nanoTime();
        try {
            Minecraft minecraft = Minecraft.getInstance();
            NativeImage image = Screenshot.takeScreenshot(minecraft.getMainRenderTarget());
            byte[] bytes;
            try {
                bytes = image.asByteArray();
            } finally {
                image.close();
            }
            lastCaptureMillis = (System.nanoTime() - start) / 1_000_000L;
            future.complete(bytes);
        } catch (Throwable throwable) {
            lastCaptureMillis = (System.nanoTime() - start) / 1_000_000L;
            ScaffoldServer.LOGGER.warn("mcadb 截图失败", throwable);
            future.completeExceptionally(throwable instanceof IOException ? throwable : new IllegalStateException(throwable.toString(), throwable));
        }
    }

    /** 当前排队数（调试用）。 */
    public static int pendingCount() {
        synchronized (LOCK) {
            return PENDING.size();
        }
    }
}
