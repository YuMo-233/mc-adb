package com.yumo233.mcadb.client;

import com.yumo233.mcadb.core.FunctionRegistry;
import com.yumo233.mcadb.core.ScaffoldServer;
import net.minecraft.client.Minecraft;

import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 客户端线程跳板。
 * <p>
 * HTTP 线程永远不碰 {@code Minecraft} 单例和 OpenGL，一律通过这里跳线程。
 * <ul>
 *     <li>{@link #callOnClient(Callable)}：立即在客户端线程跑并等结果（下一 tick 执行）。</li>
 *     <li>{@link #waitTicks(int)}：从当前（非客户端）线程等 N 个 tick，**不阻塞渲染线程**，
 *     每个 tick 之间客户端线程是空闲的。</li>
 *     <li>{@link #callLong(Callable)}：在 daemon 流线程里跑长流程（进世界 / 创建世界），
 *     过程中需要碰客户端状态时自己用 {@link #callOnClient} 跳回去。</li>
 * </ul>
 * 客户端函数统一走 {@link #callLong}：这样 tap/swipe 之间的等待不会卡住渲染，
 * 进世界这种 120 秒的流程也不会把 HTTP 线程挂住。
 */
public final class ClientThread {

    /** 默认函数超时（秒），比服务端 30 秒略长。 */
    public static final int DEFAULT_TIMEOUT_SECONDS = 180;

    /** 单个 tick 的近似毫秒数。 */
    public static final long TICK_MILLIS = 50L;

    private static final ExecutorService FLOW = Executors.newFixedThreadPool(4, new ThreadFactory() {
        private final AtomicInteger counter = new AtomicInteger();

        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "mcadb-client-flow-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        }
    });

    private ClientThread() {
    }

    /**
     * 在客户端线程执行并等结果。若当前已在客户端线程则立即执行，否则排队到下一 tick。
     *
     * @return 任务返回值
     * @throws ScaffoldServer.ServerCallTimeoutException 客户端 tick 卡死超过超时
     */
    public static <T> T callOnClient(Callable<T> task) throws Exception {
        return callOnClient(task, 30, "waiting for client thread");
    }

    /** 同 {@link #callOnClient(Callable)}，可指定超时秒数。 */
    public static <T> T callOnClient(Callable<T> task, int timeoutSeconds, String what) throws Exception {
        Minecraft minecraft = Minecraft.getInstance();
        // 已经在客户端线程就直接跑，避免把 execute 的排队死等自己
        if (isClientThread()) {
            return task.call();
        }
        CompletableFuture<T> future = new CompletableFuture<>();
        minecraft.execute(() -> {
            try {
                future.complete(task.call());
            } catch (Throwable throwable) {
                future.completeExceptionally(throwable);
            }
        });
        return await(future, timeoutSeconds, what);
    }

    /** 在客户端线程执行，不等待结果（失败打日志）。 */
    public static void runOnClient(Runnable runnable) {
        if (isClientThread()) {
            runnable.run();
            return;
        }
        Minecraft.getInstance().execute(() -> {
            try {
                runnable.run();
            } catch (Throwable throwable) {
                com.yumo233.mcadb.core.ScaffoldServer.LOGGER.warn("mcadb 客户端回调执行失败", throwable);
            }
        });
    }

    /** 当前线程就是客户端（渲染）线程。 */
    public static boolean isClientThread() {
        return Minecraft.getInstance().isSameThread();
    }

    /**
     * 等 N 个 tick。必须在非客户端线程调用（否则阻塞渲染）。
     * 通过反复向客户端线程投递空任务来实现：投递成功即说明客户端线程跑过一轮。
     */
    public static void waitTicks(int ticks) throws InterruptedException {
        for (int index = 0; index < ticks; index++) {
            waitOneTick();
        }
    }

    /** 等 1 个 tick（约 50ms 上限）。 */
    public static void waitOneTick() throws InterruptedException {
        CompletableFuture<Void> marker = new CompletableFuture<>();
        Minecraft minecraft = Minecraft.getInstance();
        minecraft.execute(() -> marker.complete(null));
        try {
            marker.get(500, TimeUnit.MILLISECONDS);
        } catch (TimeoutException timeoutException) {
            throw new IllegalStateException("client tick did not run within 500ms", timeoutException);
        } catch (java.util.concurrent.ExecutionException executionException) {
            marker.complete(null);
        }
    }

    /** 等 N 毫秒，但期间每 10ms 让客户端线程跑一次任务（避免长时间卡住渲染）。 */
    public static void sleepPolling(long millis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < deadline) {
            waitOneTick();
        }
    }

    /**
     * 长流程：在 daemon 流线程里跑。超时抛 {@link ScaffoldServer.ServerCallTimeoutException}，
     * 让 HTTP 层统一返回 {@code {"ok":false,"error":"timeout"}}。
     */
    public static Object callLong(Callable<?> task, int timeoutSeconds) throws Exception {
        java.util.concurrent.Future<?> future = FLOW.submit(() -> {
            try {
                return task.call();
            } catch (Exception exception) {
                throw new IllegalStateException(FunctionRegistry.errorMessage(exception), exception);
            }
        });
        try {
            return future.get(timeoutSeconds, TimeUnit.SECONDS);
        } catch (TimeoutException timeoutException) {
            future.cancel(true);
            throw new ScaffoldServer.ServerCallTimeoutException("timeout after " + timeoutSeconds + "s in game flow");
        } catch (java.util.concurrent.ExecutionException executionException) {
            Throwable cause = executionException.getCause() == null ? executionException : executionException.getCause();
            if (cause instanceof Exception exception) {
                throw exception;
            }
            throw new IllegalStateException(FunctionRegistry.errorMessage(cause), cause);
        } catch (InterruptedException interruptedException) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            throw new IllegalStateException("interrupted", interruptedException);
        }
    }

    /** 同 {@link #callLong(Callable, int)}，默认超时。 */
    public static Object callLong(Callable<?> task) throws Exception {
        return callLong(task, DEFAULT_TIMEOUT_SECONDS);
    }

    private static <T> T await(CompletableFuture<T> future, int timeoutSeconds, String what) throws Exception {
        try {
            return future.get(timeoutSeconds, TimeUnit.SECONDS);
        } catch (TimeoutException timeoutException) {
            throw new ScaffoldServer.ServerCallTimeoutException("timeout after " + timeoutSeconds + "s " + what);
        } catch (java.util.concurrent.ExecutionException executionException) {
            Throwable cause = executionException.getCause() == null ? executionException : executionException.getCause();
            if (cause instanceof Exception exception) {
                throw exception;
            }
            throw new IllegalStateException(FunctionRegistry.errorMessage(cause), cause);
        } catch (InterruptedException interruptedException) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", interruptedException);
        }
    }
}
