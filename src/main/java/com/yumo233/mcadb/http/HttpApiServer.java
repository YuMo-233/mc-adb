package com.yumo233.mcadb.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import com.yumo233.mcadb.AiScaffoldMod;
import com.yumo233.mcadb.api.ScaffoldApi;
import com.yumo233.mcadb.api.ScaffoldResult;
import com.yumo233.mcadb.builtin.FileTransferFunctions;
import com.yumo233.mcadb.core.FileTransfer;
import com.yumo233.mcadb.core.FunctionRegistry;
import com.yumo233.mcadb.core.ScaffoldScheduler;
import com.yumo233.mcadb.core.ScaffoldServer;
import com.yumo233.mcadb.instance.InstanceRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 本地 HTTP 调试服务（{@code http://127.0.0.1:<port>}）。
 *
 * <p>用 JDK 自带的 {@link HttpServer}（{@code jdk.httpserver} 模块，零第三方依赖 —— G5 要求），
 * 只绑回环地址，外部网络访问不到。
 *
 * <p>所有响应都是 {@code Content-Type: application/json}，出错也是 HTTP 200 +
 * {@code {"ok":false,"error":"..."}}，方便 AI 用一个解析器处理全部情况。
 * 唯一例外是 {@code /api/screen/shot}，直接回 {@code image/png} 二进制。
 *
 * <p>所有 {@code client.*} 端点都是同名函数的薄壳 —— HTTP 只负责把 path / query / body
 * 拼成参数，真正的实现在客户端层。
 */
public final class HttpApiServer implements HttpHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger("mc-adb");

    /** 请求体上限，防止有人往这里灌 4GB。 */
    private static final int MAX_BODY_BYTES = 1 << 20;

    private static final String TOKEN_HEADER = "X-Scaffold-Token";

    private final int requestedPort;
    private final String token;

    private HttpServer server;
    private ExecutorService executor;
    private volatile int boundPort = -1;

    public HttpApiServer(int port, String token) {
        this.requestedPort = port;
        this.token = token == null ? "" : token.trim();
    }

    // ------------------------------------------------------------------
    // 生命周期
    // ------------------------------------------------------------------

    /**
     * 启动监听。端口被占用时不抛异常，只打警告并返回 false —— 游戏必须继续跑。
     */
    public boolean start() {
        try {
            // 只绑 IPv4 回环地址 127.0.0.1：本机工具，绝不能暴露到外网。
            // 注意：Windows 上 InetAddress.getLoopbackAddress() 可能返回 ::1，
            // 那样 curl http://127.0.0.1:xxxx 会连不上，所以这里写死字面量。
            InetSocketAddress address = new InetSocketAddress(InetAddress.getByName("127.0.0.1"), requestedPort);
            HttpServer created = HttpServer.create(address, 0);
            created.createContext("/", this);
            executor = Executors.newFixedThreadPool(4, daemonThreads());
            created.setExecutor(executor);
            created.start();
            this.server = created;
            this.boundPort = created.getAddress().getPort();
            return true;
        } catch (BindException e) {
            LOGGER.warn("[mc-adb] 端口 {} 已被占用，本地 HTTP 服务没有启动。"
                    + "游戏照常运行；换端口可以用 -Dmcadb.port=xxxx 或改 config/mcadb-common.toml。", requestedPort);
            cleanup();
            return false;
        } catch (IOException e) {
            LOGGER.warn("[mc-adb] 本地 HTTP 服务启动失败（端口 {}）：{}。游戏照常运行。",
                    requestedPort, e.getMessage());
            cleanup();
            return false;
        }
    }

    /** 关闭监听。可以重复调用。 */
    public void stop() {
        HttpServer current = this.server;
        if (current != null) {
            try {
                // 1 秒宽限，让正在写的响应收尾
                current.stop(1);
            } catch (RuntimeException e) {
                LOGGER.debug("[mc-adb] 停止 HTTP 服务时出异常（忽略）：{}", e.getMessage());
            }
        }
        cleanup();
    }

    private void cleanup() {
        this.server = null;
        this.boundPort = -1;
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    public boolean isRunning() {
        return server != null;
    }

    /** 实际监听的端口；没启动返回 -1。 */
    public int port() {
        return boundPort;
    }

    public String token() {
        return token;
    }

    private static ThreadFactory daemonThreads() {
        AtomicInteger counter = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, "mcadb-http-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    // ------------------------------------------------------------------
    // 分发
    // ------------------------------------------------------------------

    @Override
    public void handle(HttpExchange exchange) {
        try {
            dispatch(exchange);
        } catch (AbortedRequest ignored) {
            // 已经在 dispatch 里写完响应了（405 之类），什么都不用做
        } catch (Throwable t) {
            // 任何意外都不能把 HTTP 线程打挂，也不能让游戏看到 500 堆栈
            LOGGER.warn("[mc-adb] 处理 {} 时出错：{}", safePath(exchange), t.toString());
            try {
                sendJson(exchange, 200, FunctionRegistry.error(FunctionRegistry.errorMessage(t)));
            } catch (IOException ignored) {
                // 客户端可能已经断开
            }
        } finally {
            exchange.close();
        }
    }

    private void dispatch(HttpExchange exchange) throws IOException {
        String rawPath = exchange.getRequestURI().getPath();
        String path = normalizePath(rawPath);
        String method = exchange.getRequestMethod() == null
                ? "GET"
                : exchange.getRequestMethod().toUpperCase(Locale.ROOT);

        if (!authorized(exchange)) {
            sendJson(exchange, 403, FunctionRegistry.error(
                    "forbidden: missing or invalid " + TOKEN_HEADER));
            return;
        }

        // ---------- 元信息 ----------
        if (path.equals("/api/health")) {
            requireMethod(exchange, method, "GET");
            sendJson(exchange, 200, health());
            return;
        }
        if (path.equals("/api/functions")) {
            requireMethod(exchange, method, "GET");
            sendJson(exchange, 200, functions());
            return;
        }
        if (path.equals("/api/instances")) {
            requireMethod(exchange, method, "GET");
            sendJson(exchange, 200, instances());
            return;
        }

        // ---------- 核心 ----------
        if (path.equals("/api/call")) {
            requireMethod(exchange, method, "POST");
            handleCall(exchange);
            return;
        }
        if (path.equals("/api/state")) {
            requireMethod(exchange, method, "GET");
            sendJson(exchange, 200, ScaffoldServer.buildState());
            return;
        }

        // ---------- 调度 ----------
        if (path.equals("/api/schedules")) {
            requireMethod(exchange, method, "GET");
            sendJson(exchange, 200, schedules());
            return;
        }
        if (path.equals("/api/schedule")) {
            requireMethod(exchange, method, "POST");
            handleSchedule(exchange);
            return;
        }
        if (path.startsWith("/api/schedule/")) {
            requireMethod(exchange, method, "DELETE");
            String id = path.substring("/api/schedule/".length());
            sendJson(exchange, 200, cancelSchedule(id));
            return;
        }

        if (path.equals("/api/control")) {
            handleControlRoute(exchange, method);
            return;
        }

        // ---------- 客户端控制层：全部是 client.* 函数的薄壳 ----------
        if (path.equals("/api/fs/push")) {
            requireMethod(exchange, method, "POST");
            handleFilePush(exchange);
            return;
        }
        if (path.equals("/api/fs/pull")) {
            requireMethod(exchange, method, "GET");
            handleFilePull(exchange);
            return;
        }
        if (path.equals("/api/logcat")) {
            requireMethod(exchange, method, "GET");
            handleLogcat(exchange);
            return;
        }
        ClientRoute route = clientRoutes().get(path);
        if (route != null) {
            requireMethod(exchange, method, route.method());
            handleClientRoute(exchange, path, route);
            return;
        }

        sendJson(exchange, 404, FunctionRegistry.error("not found: " + rawPath));
    }

    private static String normalizePath(String rawPath) {
        if (rawPath == null || rawPath.isEmpty()) {
            return "/";
        }
        String path = rawPath;
        while (path.length() > 1 && path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        return path;
    }

    private void requireMethod(HttpExchange exchange, String actual, String expected) throws IOException {
        if (!expected.equalsIgnoreCase(actual)) {
            exchange.getResponseHeaders().set("Allow", expected);
            sendJson(exchange, 405, FunctionRegistry.error(
                    "method not allowed: " + actual + " (expected " + expected + ")"));
            throw new AbortedRequest();
        }
    }

    /** 用来从 {@code requireMethod} 里跳出 dispatch 的小信号（不写响应体，因为已经写了）。 */
    private static final class AbortedRequest extends RuntimeException {
        AbortedRequest() {
            super(null, null, false, false);
        }
    }

    // ------------------------------------------------------------------
    // 各端点
    // ------------------------------------------------------------------

    private Map<String, Object> health() {
        ScaffoldConfigView cfg = ScaffoldConfigView.current();
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("ok", true);
        map.put("mod", AiScaffoldMod.MODID);
        map.put("version", "1.0.0");
        map.put("port", ScaffoldServer.httpPort());
        map.put("side", cfg.side());
        map.put("world", ScaffoldServer.server() != null);
        map.put("client", ScaffoldServer.isClientAvailable());
        map.put("instance", ScaffoldServer.instanceId());
        map.put("functions", ScaffoldApi.size());
        return map;
    }

    private Map<String, Object> functions() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (FunctionRegistry.RegisteredFunction fn : ScaffoldApi.list()) {
            list.add(fn.toMap());
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("ok", true);
        map.put("count", list.size());
        map.put("functions", list);
        return map;
    }

    private Map<String, Object> instances() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (InstanceRegistry.Entry e : InstanceRegistry.readAll()) {
            list.add(e.toMap());
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("ok", true);
        map.put("registry", InstanceRegistry.registryFile().toString());
        map.put("count", list.size());
        map.put("instances", list);
        return map;
    }

    private void handleCall(HttpExchange exchange) throws IOException {
        String body = readBody(exchange);
        JsonUtil.CallRequest request;
        try {
            request = JsonUtil.readCallRequest(body);
        } catch (RuntimeException e) {
            sendJson(exchange, 200, FunctionRegistry.error("bad request: " + FunctionRegistry.errorMessage(e)));
            return;
        }
        if (request.name() == null || request.name().isBlank()) {
            sendJson(exchange, 200, FunctionRegistry.error("missing field: name"));
            return;
        }
        Map<String, Object> args = new LinkedHashMap<>(request.args() == null ? Map.of() : request.args());
        // 允许把参数直接写在 query string 上：/api/call?name=mc.getBlock&x=0&y=64&z=0
        // query 里的 name/function/fn/args 属于「调用语法」，合并时就地丢弃；
        // body 里显式 args 子对象中的同名键（比如 client.createWorld 的 name）必须保留。
        queryParams(exchange.getRequestURI()).forEach((key, value) -> {
            if (!JsonUtil.isCallSyntaxKey(key)) {
                args.put(key, value);
            }
        });
        Object result = ScaffoldServer.invokeFunction(request.name(), args);
        sendResult(exchange, result);
    }

    private void handleSchedule(HttpExchange exchange) throws IOException {
        ScaffoldScheduler scheduler = ScaffoldServer.scheduler();
        if (scheduler == null) {
            sendJson(exchange, 200, FunctionRegistry.error("no world loaded"));
            return;
        }
        Map<String, Object> body;
        try {
            body = JsonUtil.readObject(readBody(exchange));
        } catch (RuntimeException e) {
            sendJson(exchange, 200, FunctionRegistry.error("bad request: " + FunctionRegistry.errorMessage(e)));
            return;
        }
        String name = asString(body.get("name"));
        if (name == null) {
            name = asString(body.get("function"));
        }
        if (name == null) {
            sendJson(exchange, 200, FunctionRegistry.error("missing field: name"));
            return;
        }
        Object rawArgs = body.get("args");
        Map<String, Object> args = new LinkedHashMap<>();
        if (rawArgs instanceof Map<?, ?> m) {
            m.forEach((k, v) -> args.put(String.valueOf(k), v));
        } else {
            // 参数平铺在顶层
            body.forEach((k, v) -> {
                if (!k.equals("name") && !k.equals("function") && !k.equals("args")
                        && !k.equals("delayTicks") && !k.equals("intervalTicks")) {
                    args.put(k, v);
                }
            });
        }
        int delayTicks = asInt(body.get("delayTicks"), 0);
        int intervalTicks = asInt(body.get("intervalTicks"), 0);
        ScaffoldScheduler.ScheduleResult result = scheduler.schedule(name, args, delayTicks, intervalTicks);
        if (result.ok()) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("id", result.id());
            out.put("intervalTicks", intervalTicks);
            sendJson(exchange, 200, out);
        } else {
            sendJson(exchange, 200, FunctionRegistry.error(result.error()));
        }
    }

    private Object schedules() {
        ScaffoldScheduler scheduler = ScaffoldServer.scheduler();
        if (scheduler == null) {
            return FunctionRegistry.error("no world loaded");
        }
        List<Map<String, Object>> list = new ArrayList<>();
        for (ScaffoldScheduler.TaskInfo task : scheduler.list()) {
            list.add(task.toMap());
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("ok", true);
        map.put("count", list.size());
        map.put("schedules", list);
        return map;
    }

    private Object cancelSchedule(String id) {
        ScaffoldScheduler scheduler = ScaffoldServer.scheduler();
        if (scheduler == null) {
            return FunctionRegistry.error("no world loaded");
        }
        if (id == null || id.isBlank()) {
            return FunctionRegistry.error("missing schedule id");
        }
        if (scheduler.cancel(id)) {
            return Map.of("ok", true);
        }
        return FunctionRegistry.error("no such schedule: " + id);
    }

    // ------------------------------------------------------------------
    // 客户端端点表（路径 → client.* 函数）
    // ------------------------------------------------------------------

    /** 一条客户端端点：HTTP 方法 + 对应的函数名 + 是否直接回二进制。 */
    public record ClientRoute(String function, String method, boolean binary) {
    }

    private static Map<String, ClientRoute> CLIENT_ROUTES;

    private static synchronized Map<String, ClientRoute> clientRoutes() {
        if (CLIENT_ROUTES == null) {
            Map<String, ClientRoute> routes = new LinkedHashMap<>();
            routes.put("/api/screen/shot", new ClientRoute("client.screenshot", "GET", true));
            routes.put("/api/screen/ui", new ClientRoute("client.ui", "GET", false));
            routes.put("/api/screen/state", new ClientRoute("client.screenState", "GET", false));
            routes.put("/api/input/tap", new ClientRoute("client.tap", "POST", false));
            routes.put("/api/input/swipe", new ClientRoute("client.swipe", "POST", false));
            routes.put("/api/input/key", new ClientRoute("client.key", "POST", false));
            routes.put("/api/input/text", new ClientRoute("client.text", "POST", false));
            // 光标：读坐标 / 摆位置。不做 AI 态闸门——HUMAN 态也要能用（悬停对照）
            routes.put("/api/input/cursor", new ClientRoute("client.cursor", "GET", false));
            routes.put("/api/input/move", new ClientRoute("client.move", "POST", false));
            routes.put("/api/game/enter", new ClientRoute("client.enterWorld", "POST", false));
            routes.put("/api/game/create", new ClientRoute("client.createWorld", "POST", false));
            routes.put("/api/game/leave", new ClientRoute("client.leaveWorld", "POST", false));
            routes.put("/api/clientcommand", new ClientRoute("client.command", "POST", false));
            routes.put("/api/screen/record", new ClientRoute("client.screenRecord", "POST", false));
            CLIENT_ROUTES = Map.copyOf(routes);
        }
        return CLIENT_ROUTES;
    }

    private void handleClientRoute(HttpExchange exchange, String path, ClientRoute route) throws IOException {
        if (!ScaffoldServer.isClientAvailable()) {
            sendJson(exchange, 200, FunctionRegistry.error(
                    "client-scope endpoint is unavailable on this side: " + path
                            + " (this is a dedicated server)"));
            return;
        }
        Map<String, Object> args = new LinkedHashMap<>();
        // GET 端点：全部参数从 query string 来
        args.putAll(queryParams(exchange.getRequestURI()));
        if (!"GET".equals(route.method())) {
            String body = readBody(exchange);
            if (!body.isBlank()) {
                try {
                    Object parsed = JsonUtil.readValue(body);
                    if (parsed instanceof Map<?, ?> m) {
                        m.forEach((k, v) -> args.put(String.valueOf(k), v));
                    }
                } catch (RuntimeException e) {
                    sendJson(exchange, 200, FunctionRegistry.error("bad request: " + FunctionRegistry.errorMessage(e)));
                    return;
                }
            }
        }
        Object result = ScaffoldServer.invokeFunction(route.function(), args);
        sendResult(exchange, result);
    }

    /**
     * {@code GET/POST /api/control}：读写 AI 接管状态。
     * GET 只读当前状态；POST {@code {"state":"human"}} 交回人类，
     * {@code {"state":"ai"}} 让 AI 重新接管（省略 state 表示只读）。
     */
    private void handleControlRoute(HttpExchange exchange, String method) throws IOException {
        if (!ScaffoldServer.isClientAvailable()) {
            sendJson(exchange, 200, FunctionRegistry.error(
                    "client-scope endpoint is unavailable on this side: /api/control "
                            + "(this is a dedicated server)"));
            return;
        }
        Map<String, Object> args = new LinkedHashMap<>();
        args.putAll(queryParams(exchange.getRequestURI()));
        if (!"GET".equalsIgnoreCase(method)) {
            if (!"POST".equalsIgnoreCase(method)) {
                exchange.getResponseHeaders().set("Allow", "GET, POST");
                sendJson(exchange, 405, FunctionRegistry.error("method not allowed: " + method));
                return;
            }
            String body = readBody(exchange);
            if (!body.isBlank()) {
                try {
                    Object parsed = JsonUtil.readValue(body);
                    if (parsed instanceof Map<?, ?> m) {
                        m.forEach((key, value) -> args.put(String.valueOf(key), value));
                    } else {
                        sendJson(exchange, 200, FunctionRegistry.error("request body must be a JSON object"));
                        return;
                    }
                } catch (RuntimeException exception) {
                    sendJson(exchange, 200, FunctionRegistry.error("bad request: " + FunctionRegistry.errorMessage(exception)));
                    return;
                }
            }
        }
        Object result = ScaffoldServer.invokeFunction("client.control", args);
        sendResult(exchange, result);
    }

    // ------------------------------------------------------------------
    // 读写
    // ------------------------------------------------------------------

    /** POST /api/fs/push?path=...：原始 body 直接写进 run/ 下的相对路径。 */
    private void handleFilePush(HttpExchange exchange) throws IOException {
        Object raw = queryParams(exchange.getRequestURI()).get("path");
        String rel = raw == null ? null : String.valueOf(raw);
        if (rel == null || rel.isBlank()) {
            sendJson(exchange, 200, FunctionRegistry.error("INVALID_ARGS", "missing field: path",
                    "先跑 mcadb help --json 看 push 的参数"));
            return;
        }
        byte[] bytes;
        try {
            bytes = readRawBody(exchange, (int) FileTransfer.MAX_FILE_BYTES);
        } catch (IllegalArgumentException tooLarge) {
            sendJson(exchange, 200, FunctionRegistry.error(tooLarge.getMessage()));
            return;
        }
        sendJson(exchange, 200, FileTransfer.push(FileTransferFunctions.runRoot(), rel, bytes));
    }

    /** GET /api/fs/pull?path=...：把 run/ 下的文件按原始字节回传。 */
    private void handleFilePull(HttpExchange exchange) throws IOException {
        Object raw = queryParams(exchange.getRequestURI()).get("path");
        String rel = raw == null ? null : String.valueOf(raw);
        if (rel == null || rel.isBlank()) {
            sendJson(exchange, 200, FunctionRegistry.error("INVALID_ARGS", "missing field: path",
                    "先跑 mcadb help --json 看 pull 的参数"));
            return;
        }
        Object result = FileTransfer.pull(FileTransferFunctions.runRoot(), rel);
        if (result instanceof ScaffoldResult.Binary binary) {
            sendBytes(exchange, 200, binary.mime(), binary.data());
            return;
        }
        sendJson(exchange, 200, result);
    }

    /** GET /api/logcat?lines=...：读取 run/logs/latest.log 的末尾 N 行。 */
    private void handleLogcat(HttpExchange exchange) throws IOException {
        Object raw = queryParams(exchange.getRequestURI()).get("lines");
        int lines = 200;
        if (raw != null && !String.valueOf(raw).isBlank()) {
            try {
                lines = Integer.parseInt(String.valueOf(raw).trim());
            } catch (NumberFormatException bad) {
                sendJson(exchange, 200, FunctionRegistry.error("INVALID_ARGS",
                        "lines must be an integer, got " + raw, "先跑 mcadb help --json 看 logcat 的参数"));
                return;
            }
        }
        sendJson(exchange, 200, FileTransfer.logcat(FileTransferFunctions.runRoot(), lines));
    }

    /** 读原始请求体（文件上传用），超过 maxBytes 抛 IllegalArgumentException。 */
    private static byte[] readRawBody(HttpExchange exchange, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        try (InputStream in = exchange.getRequestBody()) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                if (out.size() + read > maxBytes) {
                    throw new IllegalArgumentException(
                            "file too large: over " + maxBytes + " bytes (single-file limit)");
                }
                out.write(buffer, 0, read);
            }
        }
        return out.toByteArray();
    }

    private static String readBody(HttpExchange exchange) throws IOException {
        long declared = -1;
        String header = exchange.getRequestHeaders().getFirst("Content-Length");
        if (header != null) {
            try {
                declared = Long.parseLong(header.trim());
            } catch (NumberFormatException ignored) {
                declared = -1;
            }
        }
        if (declared > MAX_BODY_BYTES) {
            throw new IllegalArgumentException("request body too large: " + declared + " bytes (max " + MAX_BODY_BYTES + ")");
        }
        return JsonUtil.readBody(exchange.getRequestBody());
    }

    /**
     * 写响应：二进制结果直接回原始字节，其余一律 JSON。
     */
    private void sendResult(HttpExchange exchange, Object result) throws IOException {
        if (result instanceof ScaffoldResult.Binary binary) {
            sendBytes(exchange, 200, binary.mime(), binary.data());
            return;
        }
        sendJson(exchange, 200, result);
    }

    private void sendJson(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] payload = JsonUtil.toJson(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, payload.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(payload);
        }
    }

    private void sendBytes(HttpExchange exchange, int status, String mime, byte[] payload) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", mime);
        exchange.getResponseHeaders().set("Content-Length", String.valueOf(payload.length));
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, payload.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(payload);
        }
    }

    private boolean authorized(HttpExchange exchange) {
        if (token.isEmpty()) {
            return true;
        }
        String provided = exchange.getRequestHeaders().getFirst(TOKEN_HEADER);
        if (provided == null) {
            // 也接受 ?token=xxx，方便浏览器 / 简单 curl
            Object fromQuery = queryParams(exchange.getRequestURI()).get("token");
            provided = fromQuery == null ? null : String.valueOf(fromQuery);
        }
        return token.equals(provided);
    }

    /** 把 query string 解析成 Map（值全是 String，交给 Param 去 coerce）。 */
    public static Map<String, Object> queryParams(URI uri) {
        Map<String, Object> params = new LinkedHashMap<>();
        String query = uri == null ? null : uri.getRawQuery();
        if (query == null || query.isEmpty()) {
            return params;
        }
        for (String pair : query.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String key = eq < 0 ? pair : pair.substring(0, eq);
            String value = eq < 0 ? "" : pair.substring(eq + 1);
            params.put(decode(key), decode(value));
        }
        return params;
    }

    private static String decode(String text) {
        try {
            return java.net.URLDecoder.decode(text, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return text;
        }
    }

    private static String asString(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static int asInt(Object value, int fallback) {
        if (value instanceof Number n) {
            return n.intValue();
        }
        if (value instanceof String s) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static String safePath(HttpExchange exchange) {
        try {
            return exchange.getRequestURI().getPath();
        } catch (RuntimeException e) {
            return "?";
        }
    }

    /**
     * 小工具：拿当前侧别，避免每个端点都重复判断 Dist。
     */
    private record ScaffoldConfigView(String side) {
        static ScaffoldConfigView current() {
            String side;
            try {
                side = net.neoforged.fml.loading.FMLEnvironment.dist == net.neoforged.api.distmarker.Dist.DEDICATED_SERVER
                        ? "server"
                        : "client";
            } catch (Throwable t) {
                side = "unknown";
            }
            return new ScaffoldConfigView(side);
        }
    }
}
