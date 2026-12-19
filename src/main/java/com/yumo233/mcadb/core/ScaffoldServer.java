package com.yumo233.mcadb.core;

import com.google.gson.JsonObject;
import com.yumo233.mcadb.api.ScaffoldApi;
import com.yumo233.mcadb.api.Scope;
import com.yumo233.mcadb.builtin.DiscoveryFunctions;
import com.yumo233.mcadb.builtin.FileTransferFunctions;
import com.yumo233.mcadb.builtin.ServerFunctions;
import com.yumo233.mcadb.builtin.WorldFunctions;
import com.yumo233.mcadb.config.ScaffoldConfig;
import com.yumo233.mcadb.http.HttpApiServer;
import com.yumo233.mcadb.instance.InstanceRegistry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 模组的服务端生命周期入口：挂上 tick、开 HTTP、注册内置函数、关 HTTP。
 *
 * <p>由 {@code ServerStartingEvent} / {@code ServerStoppingEvent} / {@code GameShuttingDownEvent}
 * 驱动。注册表（{@link ScaffoldApi}）是 JVM 级别的静态单例，别的模组在
 * {@code FMLCommonSetupEvent} 阶段就能注册函数，不需要等世界加载。
 *
 * <p><b>HTTP 的启停是幂等的</b>：{@link #startHttpIfNeeded()} 可以被
 * {@code FMLClientSetupEvent}（纯客户端也能起，这样调试别人服务器的同时也能截图/UI dump）
 * 和 {@code ServerStartingEvent} 各调一次，只生效一次。
 */
public final class ScaffoldServer {

    public static final Logger LOGGER = LoggerFactory.getLogger("mc-adb");

    /** 单次调用服务端线程的超时（工单要求 30 秒）。 */
    public static final int DEFAULT_TIMEOUT_SECONDS = 30;

    /**
     * 客户端作用域函数的超时。进/建/退世界是分钟级的长流程，比服务端 30 秒放宽到 180 秒，
     * 其余客户端函数（截图/输入/UI dump）本身都在几秒内完成。
     */
    public static final int CLIENT_TIMEOUT_SECONDS = 180;

    private static final ScaffoldServer INSTANCE = new ScaffoldServer();

    private MinecraftServer server;
    private ScaffoldScheduler scheduler;
    private HttpApiServer httpServer;
    private boolean builtinsRegistered;

    /** 客户端注入桥：只有物理客户端会设置，专用服务器上保持 null。 */
    private volatile ClientBridge clientBridge;

    /** 客户端状态提供者：只有物理客户端会设置，供 {@code /api/state} 用。 */
    private volatile ClientStateProvider clientStateProvider;

    /** 实例注册表用的身份字段（§12）。 */
    private volatile String instanceSide = "unknown";
    private volatile String instanceWorld = null;
    private volatile String instancePlayer = null;
    private final AtomicBoolean shutdownHookInstalled = new AtomicBoolean(false);

    private ScaffoldServer() {
    }

    // ------------------------------------------------------------------
    // 生命周期
    // ------------------------------------------------------------------

    /**
     * 服务端启动时调用：挂上 tick 回调、登记调度器，然后幂等地拉起 HTTP。
     *
     * @return 实际生效的端口；HTTP 没起来时返回 -1
     */
    public static int start(MinecraftServer server) {
        ScaffoldServer self = INSTANCE;
        self.server = server;

        self.scheduler = new ScaffoldScheduler();
        self.scheduler.maxTasks(ScaffoldConfig.snapshot().schedulerMaxTasks());
        NeoForge.EVENT_BUS.register(self.scheduler);

        self.registerBuiltins();
        self.instanceSide = isDedicatedServer() ? "dedicated" : "integrated";
        self.instanceWorld = server.getWorldData().getLevelName();
        self.instancePlayer = null;
        self.refreshInstance();

        return self.startHttpIfNeeded();
    }

    /**
     * 幂等地启动本地 HTTP 服务。可以在任意一侧、任意时刻反复调用。
     *
     * <p>调过第一次之后，纯客户端（连别人服务器时）也能用
     * {@code /api/screen/*}、{@code /api/input/*}、{@code /api/game/*}。
     *
     * @return 实际生效的端口，没起来时返回 -1
     */
    public static synchronized int startHttpIfNeeded() {
        ScaffoldServer self = INSTANCE;
        if (self.httpServer != null && self.httpServer.isRunning()) {
            return self.httpServer.port();
        }
        ScaffoldConfig.Snapshot cfg = ScaffoldConfig.snapshot();
        if (!cfg.httpEnabled()) {
            LOGGER.info("[mc-adb] 本地 HTTP 服务已在配置里关闭（http.enabled=false），"
                    + " /scaffold http 指令仍会显示这个状态。");
            return -1;
        }
        self.registerBuiltins();
        // @ScaffoldExpose 扫描是幂等的：这里兜一次，保证函数表在 HTTP 起来之前就是完整的
        ExposeScanner.scan();
        HttpApiServer http = new HttpApiServer(resolvePort(cfg.httpPort()), cfg.httpToken());
        if (!http.start()) {
            // 端口被占 / 网络栈报错：只打一条警告，游戏照常跑
            self.httpServer = null;
            return -1;
        }
        self.httpServer = http;
        self.installShutdownHook();
        self.refreshInstance();
        LOGGER.info("[mc-adb] 本地 HTTP 服务已启动：http://127.0.0.1:{} （只绑 127.0.0.1）", http.port());
        return http.port();
    }

    /** 兼容旧写法：等同于 {@link #startHttpIfNeeded()}。 */
    public static int ensureStarted() {
        return startHttpIfNeeded();
    }

    /**
     * 服务端停止时调用。集成服务器（客户端里的单人世界）会保留 HTTP 给玩家继续调试；
     * 专用服务器则连 HTTP 一起关掉。
     */
    public static void onServerStopping() {
        ScaffoldServer self = INSTANCE;
        if (self.scheduler != null) {
            NeoForge.EVENT_BUS.unregister(self.scheduler);
            self.scheduler.clear();
            self.scheduler = null;
        }
        self.server = null;
        if (isDedicatedServer()) {
            stopAll();
        } else {
            self.instanceWorld = null;
            self.refreshInstance();
            LOGGER.info("[mc-adb] 集成服务器已停止，本地 HTTP 服务继续为玩家保留（端口 "
                    + self.httpPort() + "）。");
        }
    }

    /**
     * 进程退出时调用（客户端 {@code GameShuttingDownEvent} / 专用服务器停止后）。
     * 关掉 HTTP 并从实例注册表里摘掉自己。
     */
    public static void stopAll() {
        ScaffoldServer self = INSTANCE;
        if (self.scheduler != null) {
            NeoForge.EVENT_BUS.unregister(self.scheduler);
            self.scheduler.clear();
            self.scheduler = null;
        }
        if (self.httpServer != null) {
            self.httpServer.stop();
            self.httpServer = null;
        }
        InstanceRegistry.unregister();
        self.server = null;
        LOGGER.info("[mc-adb] 已完全停止。");
    }

    // ------------------------------------------------------------------
    // 客户端桥接（Dist 隔离：common 代码只认接口，不碰 net.minecraft.client.*）
    // ------------------------------------------------------------------

    /** 在客户端线程上执行一段代码并等待结果。 */
    @FunctionalInterface
    public interface ClientBridge {
        Object call(Callable<?> task, int timeoutSeconds) throws Exception;
    }

    /** 提供客户端侧的 {@code /api/state} 附加字段。 */
    @FunctionalInterface
    public interface ClientStateProvider {
        Map<String, Object> build();
    }

    public static void setClientBridge(ClientBridge bridge) {
        INSTANCE.clientBridge = bridge;
    }

    public static void setClientStateProvider(ClientStateProvider provider) {
        INSTANCE.clientStateProvider = provider;
    }

    /** 当前有没有可用的客户端实现。 */
    public static boolean isClientAvailable() {
        return INSTANCE.clientBridge != null;
    }

    /**
     * 在客户端线程上执行代码。没有客户端实现时抛 {@link IllegalStateException}。
     *
     * @throws ServerCallTimeoutException 超过 {@code timeoutSeconds}
     */
    public static Object callOnClientThread(Callable<?> task, int timeoutSeconds) {
        ClientBridge bridge = INSTANCE.clientBridge;
        if (bridge == null) {
            throw new IllegalStateException("client-scope function is unavailable on this side");
        }
        try {
            return bridge.call(task, timeoutSeconds);
        } catch (ServerCallTimeoutException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(FunctionRegistry.errorMessage(e), e);
        }
    }

    // ------------------------------------------------------------------
    // 访问器
    // ------------------------------------------------------------------

    public static ScaffoldServer get() {
        return INSTANCE;
    }

    public static MinecraftServer server() {
        return INSTANCE.server;
    }

    public static ScaffoldScheduler scheduler() {
        return INSTANCE.scheduler;
    }

    public static HttpApiServer httpServer() {
        return INSTANCE.httpServer;
    }

    public static boolean isRunning() {
        return INSTANCE.httpServer != null && INSTANCE.httpServer.isRunning();
    }

    /** 世界是否已加载（专用服务器 / 集成服务器）。注解函数碰世界时要用。 */
    public static boolean hasWorld() {
        return INSTANCE.server != null;
    }

    /** 当前线程是不是服务端线程。注解函数用来决定要不要再包一层 {@link #callOnServerThread}。 */
    public static boolean isServerThread() {
        MinecraftServer srv = INSTANCE.server;
        return srv != null && srv.getRunningThread() == Thread.currentThread();
    }

    /** 当前实际监听的端口，没起来返回 -1。 */
    public static int httpPort() {
        HttpApiServer http = INSTANCE.httpServer;
        return http == null ? -1 : http.port();
    }

    // ------------------------------------------------------------------
    // 内置函数
    // ------------------------------------------------------------------

    private void registerBuiltins() {
        if (builtinsRegistered) {
            return;
        }
        builtinsRegistered = true;
        // 模组构造器里已经注册过一遍（客户端进世界前也要看到完整函数表），
        // 这里只补注册还缺的部分，不重复注册。
        if (ScaffoldApi.get("mc.getBlock") != null) {
            return;
        }
        WorldFunctions.registerAll(ScaffoldApi.registry());
        ServerFunctions.registerAll(ScaffoldApi.registry());
        DiscoveryFunctions.registerAll(ScaffoldApi.registry());
        FileTransferFunctions.registerAll(ScaffoldApi.registry());
        LOGGER.info("[mc-adb] 已注册 {} 个内置函数（mc.* 前缀）。", ScaffoldApi.registry().size());
    }

    // ------------------------------------------------------------------
    // 调用
    // ------------------------------------------------------------------

    /** 在服务端线程上执行一段代码，并等待结果。HTTP 线程 / 指令线程统一走这里。 */
    public static <T> T callOnServerThread(java.util.concurrent.Callable<T> callable) {
        return callOnServerThread(callable, DEFAULT_TIMEOUT_SECONDS);
    }

    /**
     * 同上，但自己指定超时。
     *
     * @throws ServerCallTimeoutException 超过 {@code timeoutSeconds}
     * @throws IllegalStateException       没有服务端、被中断、或 callable 自己抛了异常
     */
    public static <T> T callOnServerThread(java.util.concurrent.Callable<T> callable, int timeoutSeconds) {
        MinecraftServer srv = INSTANCE.server;
        if (srv == null) {
            throw new IllegalStateException("no world loaded");
        }
        if (srv.getRunningThread() == Thread.currentThread()) {
            // 已经在服务端线程里了（调度器 tick / 指令执行），直接跑，别自己等自己
            try {
                return callable.call();
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException("call failed: " + e.getMessage(), e);
            }
        }
        CompletableFuture<T> future = new CompletableFuture<>();
        srv.execute(() -> {
            try {
                future.complete(callable.call());
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        });
        try {
            return future.get(timeoutSeconds, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            throw new ServerCallTimeoutException("timeout after " + timeoutSeconds + "s waiting for server thread");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for server thread", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            if (cause instanceof Error err) {
                throw err;
            }
            throw new IllegalStateException("call failed: " + (cause == null ? e.getMessage() : cause.getMessage()), cause);
        }
    }

    /** 服务端线程调用超时。HTTP 层把它翻成 {@code {"ok":false,"error":"timeout"}}。 */
    public static final class ServerCallTimeoutException extends RuntimeException {
        public ServerCallTimeoutException(String message) {
            super(message);
        }
    }

    /**
     * <b>HTTP 层统一入口</b>：按函数声明的 scope 决定在哪一侧执行，并把异常翻成
     * {@code {"ok":false,"error":"..."}}（30 秒超时翻成 {@code "timeout"}），
     * 因此本方法永远不抛异常。
     *
     * @return 可直接 JSON 序列化的响应体，或 {@link com.yumo233.mcadb.api.ScaffoldResult.Binary}
     */
    public static Object invokeFunction(String name, Map<String, Object> args) {
        FunctionRegistry.RegisteredFunction fn = ScaffoldApi.get(name);
        if (fn == null) {
            return FunctionRegistry.error("no such function: " + name);
        }
        if (fn.scope() == Scope.CLIENT) {
            ClientBridge bridge = INSTANCE.clientBridge;
            if (bridge == null) {
                return FunctionRegistry.error("client-scope function is unavailable on this side: " + name);
            }
            try {
                return bridge.call(() -> ScaffoldApi.invoke(name, args), CLIENT_TIMEOUT_SECONDS);
            } catch (ServerCallTimeoutException e) {
                return FunctionRegistry.error("timeout");
            } catch (Throwable t) {
                return FunctionRegistry.error(FunctionRegistry.errorMessage(t));
            }
        }
        try {
            return callOnServerThread(() -> ScaffoldApi.invoke(name, args), DEFAULT_TIMEOUT_SECONDS);
        } catch (ServerCallTimeoutException e) {
            return FunctionRegistry.error("timeout");
        } catch (Throwable t) {
            return FunctionRegistry.error(FunctionRegistry.errorMessage(t));
        }
    }

    /**
     * 构建 {@code /api/state}：有客户端实现就用客户端那份（§6），没有就用服务端那份。
     * 结果永远是一个可以直接 JSON 化的 Map。
     */
    public static Object buildState() {
        ClientStateProvider provider = INSTANCE.clientStateProvider;
        if (provider != null) {
            try {
                Object result = callOnClientThread(provider::build, 10);
                if (result instanceof Map<?, ?> map) {
                    return map;
                }
                return FunctionRegistry.error("client state provider returned " + result);
            } catch (Throwable t) {
                return FunctionRegistry.error(FunctionRegistry.errorMessage(t));
            }
        }
        return worldSummary();
    }

    // ------------------------------------------------------------------
    // 世界辅助
    // ------------------------------------------------------------------

    /**
     * 取主世界（{@code minecraft:overworld}）。
     * 内置函数统一用它 —— v1 不带 dimension 参数，够用。
     *
     * @return 没有世界时返回 null
     */
    public static ServerLevel requireLevel() {
        MinecraftServer srv = INSTANCE.server;
        return srv == null ? null : srv.overworld();
    }

    /** 当前世界的主维度 key，没有世界时返回 null。 */
    public static ResourceKey<net.minecraft.world.level.Level> dimension() {
        ServerLevel level = requireLevel();
        return level == null ? null : level.dimension();
    }

    /** HTTP 端口：-D 参数 &gt; 配置文件 &gt; 默认 25599。 */
    static int resolvePort(int configPort) {
        String sys = System.getProperty("mcadb.port");
        if (sys == null || sys.isBlank()) {
            return configPort;
        }
        try {
            int port = Integer.parseInt(sys.trim());
            if (port < 1 || port > 65535) {
                LOGGER.warn("[mc-adb] -Dmcadb.port={} 越界（1-65535），改用配置文件里的 {}。", port, configPort);
                return configPort;
            }
            LOGGER.info("[mc-adb] HTTP 端口由 -Dmcadb.port 覆盖为 {}。", port);
            return port;
        } catch (NumberFormatException e) {
            LOGGER.warn("[mc-adb] -Dmcadb.port={} 不是数字，改用配置文件里的 {}。", sys.trim(), configPort);
            return configPort;
        }
    }

    /**
     * 世界摘要，{@code /api/state} 和 {@code mc.getWorldInfo} 共用。
     * 没有世界时返回 {@code {"ok":false,"error":"no world loaded"}}。
     */
    public static Object worldSummary() {
        ServerLevel level = requireLevel();
        if (level == null) {
            return Map.of("ok", false, "error", "no world loaded");
        }
        MinecraftServer server = level.getServer();
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("ok", true);
        map.put("dimension", level.dimension().location().toString());
        map.put("dayTime", level.getDayTime());
        map.put("gameTime", level.getGameTime());
        map.put("weather", weatherName(level));
        map.put("difficulty", level.getDifficulty().getKey());
        List<Map<String, Object>> players = new ArrayList<>();
        for (net.minecraft.server.level.ServerPlayer player : server.getPlayerList().getPlayers()) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("name", player.getGameProfile().getName());
            p.put("uuid", player.getUUID().toString());
            p.put("x", player.getX());
            p.put("y", player.getY());
            p.put("z", player.getZ());
            players.add(p);
        }
        map.put("players", players);
        map.put("entityCount", countEntities(level));
        map.put("loadedChunkCount", level.getChunkSource().getLoadedChunksCount());
        return map;
    }

    public static String weatherName(ServerLevel level) {
        if (level.isThundering()) {
            return "thunder";
        }
        return level.isRaining() ? "rain" : "clear";
    }

    public static int countEntities(ServerLevel level) {
        int count = 0;
        for (@SuppressWarnings("unused") net.minecraft.world.entity.Entity ignored : level.getAllEntities()) {
            count++;
        }
        return count;
    }

    /** 给 HTTP 层构造 JSON 用的小工具。 */
    static JsonObject jsonObject(Map<String, Object> map) {
        JsonObject object = new JsonObject();
        for (Map.Entry<String, Object> e : map.entrySet()) {
            object.addProperty(e.getKey(), String.valueOf(e.getValue()));
        }
        return object;
    }

    // ------------------------------------------------------------------
    // 实例注册表（§12）
    // ------------------------------------------------------------------

    public static void setInstanceSide(String side) {
        INSTANCE.instanceSide = side == null || side.isBlank() ? "unknown" : side;
        INSTANCE.refreshInstance();
    }

    public static void setInstanceWorld(String world) {
        INSTANCE.instanceWorld = world;
        INSTANCE.refreshInstance();
    }

    public static void setInstancePlayer(String player) {
        INSTANCE.instancePlayer = player;
        INSTANCE.refreshInstance();
    }

    public static String instanceId() {
        return InstanceRegistry.idFor(INSTANCE.instancePlayer, INSTANCE.instanceWorld);
    }

    /**
     * 把当前身份写进实例注册表（幂等）。端口没起来时什么都不做。
     */
    private synchronized void refreshInstance() {
        int port = httpPort();
        if (port <= 0) {
            return;
        }
        try {
            InstanceRegistry.upsert(instanceId(), port, instanceSide, instanceWorld, instancePlayer);
        } catch (RuntimeException e) {
            LOGGER.warn("[mc-adb] 实例注册表写入失败：{}", e.getMessage());
        }
    }

    /**
     * 兜底：进程被强杀（Alt+F4 / kill）时保证 HTTP 端口释放、注册表条目摘掉。
     */
    private void installShutdownHook() {
        if (!shutdownHookInstalled.compareAndSet(false, true)) {
            return;
        }
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                if (httpServer != null) {
                    httpServer.stop();
                }
                InstanceRegistry.unregister();
            } catch (RuntimeException ignored) {
                // 关服路径上的任何异常都不该让 JVM 卡死
            }
        }, "mcadb-shutdown"));
    }

    private static boolean isDedicatedServer() {
        try {
            return FMLEnvironment.dist == Dist.DEDICATED_SERVER;
        } catch (Throwable t) {
            return false;
        }
    }
}
