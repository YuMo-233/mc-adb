package com.yumo233.mcadb.core;

import com.yumo233.mcadb.api.Param;
import com.yumo233.mcadb.api.ScaffoldFunction;
import com.yumo233.mcadb.api.ScaffoldResult;
import com.yumo233.mcadb.api.Scope;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * 函数注册表：{@code name -> RegisteredFunction}。
 *
 * <p>全局唯一实例（{@link #instance()}），跟着 JVM 活，不跟着世界活 ——
 * 这样别的模组在 {@code FMLCommonSetupEvent} 里就能注册函数，
 * 客户端 {@code client.*} 函数也能在进世界之前就挂上去。
 *
 * <p>线程模型：注册表本身是 {@link ConcurrentHashMap}，任何线程都能 register / unregister / list；
 * {@link #invoke(String, Map)} 只负责「查表 + 校验 + 调函数」，
 * 它**不保证**在服务端线程执行 —— 调用方（HTTP / 调度器）负责把真正的调用丢到对应线程，
 * 见 {@link ScaffoldServer#invokeFunction(String, Map)}。
 *
 * <p>参数校验失败不抛异常，统一返回 {@code {"ok":false,"error":"..."}}。
 */
public final class FunctionRegistry {

    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("mc-adb");

    /** 函数名必须带命名空间：{@code modid.函数名}。 */
    private static final Pattern NAME_PATTERN = Pattern.compile("^[a-z0-9_]+\\.[a-zA-Z0-9_]+$");

    private static final FunctionRegistry INSTANCE = new FunctionRegistry();

    private final Map<String, RegisteredFunction> functions = new ConcurrentHashMap<>();

    private FunctionRegistry() {
    }

    /** 全局注册表。 */
    public static FunctionRegistry instance() {
        return INSTANCE;
    }

    /**
     * 一条已注册的函数记录。
     *
     * @param name        带命名空间的完整名字，例如 {@code mc.getBlock}
     * @param description 给 AI 看的一句话说明
     * @param params      参数 schema
     * @param function    真正要执行的代码
     * @param builtin     是否是本模组自带的内置函数（{@code mc.*} / {@code client.*}）
     * @param mod         注册者命名空间（内置函数是 {@code mcadb}）
     * @param scope       服务端作用域还是客户端作用域
     * @param exposed     是否由 {@code @ScaffoldExpose} 注解自动挂载。
     *                    这类条目可以被同名的手动 {@code register} 覆盖（G42），
     *                    普通条目重复注册仍然报错。
     */
    public record RegisteredFunction(
            String name,
            String description,
            List<Param> params,
            ScaffoldFunction function,
            boolean builtin,
            String mod,
            Scope scope,
            boolean exposed
    ) {
        public RegisteredFunction {
            params = params == null ? List.of() : List.copyOf(params);
            scope = scope == null ? Scope.SERVER : scope;
        }

        /** 给 {@code /api/functions} 用的序列化形态。 */
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("name", name);
            map.put("description", description == null ? "" : description);
            List<Map<String, Object>> paramList = new ArrayList<>(params.size());
            for (Param p : params) {
                paramList.add(p.toMap());
            }
            map.put("params", paramList);
            map.put("builtin", builtin);
            map.put("mod", mod);
            map.put("scope", scope == Scope.CLIENT ? "client" : "server");
            if (exposed) {
                // 只在为 true 时输出，保证内置 / 手动注册函数的 JSON 形态一个字节都不变（G40）
                map.put("exposed", true);
            }
            return map;
        }
    }

    // ------------------------------------------------------------------
    // 注册 / 查询
    // ------------------------------------------------------------------

    /**
     * 注册一个函数（完整版）。
     *
     * @throws IllegalArgumentException 名字不合规或重复注册
     */
    public void register(String name, String description, List<Param> params,
                         ScaffoldFunction function, boolean builtin, String mod, Scope scope) {
        Objects.requireNonNull(function, "function");
        if (name == null || !NAME_PATTERN.matcher(name).matches()) {
            throw new IllegalArgumentException(
                    "invalid function name: " + name + " (expected modid.functionName, e.g. worldbox.spawnCitizen)");
        }
        RegisteredFunction entry = new RegisteredFunction(name, description, params, function, builtin, mod, scope, false);
        RegisteredFunction previous = functions.putIfAbsent(name, entry);
        if (previous == null) {
            return;
        }
        if (!previous.exposed()) {
            // 保护：内置函数被注册两次之类的问题必须立刻炸出来（v1 真踩过）
            throw new IllegalArgumentException("function already registered: " + name);
        }
        // 注解挂上去的是「平台层」，手动 register 是「业务层」：业务层覆盖平台层，不报错（G42）
        functions.put(name, entry);
        LOGGER.debug("{} 已由 @ScaffoldExpose 挂载，被手动注册覆盖", name);
    }

    /**
     * 注册一个由 {@code @ScaffoldExpose} 注解自动挂载的函数。
     *
     * <p>与 {@link #register} 的唯一区别：同名条目<b>可以</b>被覆盖，
     * 且这条记录带 {@code exposed=true}（之后手动 {@code register} 同名函数会覆盖它而不报错）。
     */
    public void registerExposed(String name, String description, List<Param> params,
                                ScaffoldFunction function, String mod, Scope scope) {
        Objects.requireNonNull(function, "function");
        if (name == null || !NAME_PATTERN.matcher(name).matches()) {
            throw new IllegalArgumentException("invalid function name: " + name);
        }
        functions.put(name, new RegisteredFunction(name, description, params, function, false, mod, scope, true));
    }

    /**
     * 注册一个函数，scope 从函数对象自己身上读。
     */
    public void register(String name, String description, List<Param> params,
                         ScaffoldFunction function, boolean builtin, String mod) {
        register(name, description, params, function, builtin, mod, function == null ? Scope.SERVER : function.scope());
    }

    /**
     * 注销一个函数。
     *
     * @return 是否真的删掉了（不存在返回 false）
     */
    public boolean unregister(String name) {
        return name != null && functions.remove(name) != null;
    }

    /** 按名字查一个函数，不存在返回 null。 */
    public RegisteredFunction get(String name) {
        return name == null ? null : functions.get(name);
    }

    /** 所有已注册函数，按名字排序，方便人读也方便 AI 稳定解析。 */
    public List<RegisteredFunction> list() {
        List<RegisteredFunction> all = new ArrayList<>(functions.values());
        all.sort((a, b) -> a.name().compareTo(b.name()));
        return Collections.unmodifiableList(all);
    }

    public int size() {
        return functions.size();
    }

    /** 只读视图，给需要遍历的地方用。 */
    public Collection<RegisteredFunction> values() {
        return Collections.unmodifiableCollection(functions.values());
    }

    // ------------------------------------------------------------------
    // 校验 / 调用
    // ------------------------------------------------------------------

    /**
     * 把原始参数按 schema 校验并转换。
     *
     * @return {@link Coerced}；失败时 {@code error()} 非 null
     */
    public Coerced coerce(String name, Map<String, Object> rawArgs) {
        RegisteredFunction fn = functions.get(name);
        if (fn == null) {
            return Coerced.error("no such function: " + name);
        }
        Map<String, Object> input = rawArgs == null ? Map.of() : rawArgs;
        Map<String, Object> coerced = new LinkedHashMap<>();
        for (Param p : fn.params()) {
            Param.Result r = p.validate(input.get(p.name()));
            if (!r.isOk()) {
                return Coerced.error(r.error());
            }
            coerced.put(p.name(), r.value());
        }
        return Coerced.ok(coerced);
    }

    /**
     * 校验参数，只返回错误描述（用于定时任务入队前的预检）。
     *
     * @return 错误描述，或 null 表示通过
     */
    public String validate(String name, Map<String, Object> rawArgs) {
        Coerced c = coerce(name, rawArgs);
        return c.isOk() ? null : c.error();
    }

    /**
     * 查表 → 校验 → 调用 → 归一化结果。
     *
     * <p><b>本方法可能在任意线程被调用</b>，需要碰世界 / 客户端的函数必须先经
     * {@link ScaffoldServer#invokeFunction(String, Map)} 换线程。异常一律转成错误结果，从不抛出。
     *
     * @return 一定能直接 JSON 序列化的响应体，或 {@link ScaffoldResult.Binary}
     */
    public Object invoke(String name, Map<String, Object> rawArgs) {
        RegisteredFunction fn = functions.get(name);
        if (fn == null) {
            return error("no such function: " + name);
        }
        // 可选幂等键：同函数名 + 同键的第二次进程内调用直接返回上次结果，不重复执行。
        String idemKey = idempotencyKey(rawArgs);
        if (idemKey != null) {
            Object cached = CapabilityGateway.instance().cachedResult(name, idemKey);
            if (cached != null) {
                return markIdempotent(cached, "hit");
            }
            Object result = runFunction(name, fn, rawArgs);
            CapabilityGateway.instance().storeResult(name, idemKey, result);
            return markIdempotent(result, "miss");
        }
        return runFunction(name, fn, rawArgs);
    }

    /** 真正的执行：查表已在外层做完，这里负责校验参数 + 调用 + 归一化（不抛异常）。 */
    private Object runFunction(String name, RegisteredFunction fn, Map<String, Object> rawArgs) {
        Coerced coerced = coerce(name, rawArgs);
        if (!coerced.isOk()) {
            return error(coerced.error());
        }
        Object result;
        try {
            result = fn.function().call(coerced.args());
        } catch (Throwable t) {
            return error(errorMessage(t));
        }
        return normalize(result);
    }

    /** 从原始参数里取幂等键：非空字符串才生效，否则返回 null（零开销路径）。 */
    private static String idempotencyKey(Map<String, Object> rawArgs) {
        if (rawArgs == null) {
            return null;
        }
        Object v = rawArgs.get("idempotencyKey");
        if (v instanceof String s && !s.isBlank()) {
            return s;
        }
        return null;
    }

    /** 在结果包络里写一条 {@code data.idempotency = hit|miss}（不改原对象，浅拷贝顶层）。 */
    private static Object markIdempotent(Object envelope, String hit) {
        if (!(envelope instanceof Map<?, ?> map)) {
            return envelope;
        }
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : map.entrySet()) {
            copy.put(String.valueOf(e.getKey()), e.getValue());
        }
        Map<String, Object> data = new LinkedHashMap<>();
        Object existing = copy.get("data");
        if (existing instanceof Map<?, ?> dm) {
            for (Map.Entry<?, ?> e : dm.entrySet()) {
                data.put(String.valueOf(e.getKey()), e.getValue());
            }
        }
        data.put("idempotency", hit);
        copy.put("data", data);
        return copy;
    }

    // ------------------------------------------------------------------
    // 内部工具
    // ------------------------------------------------------------------

    /** 把函数返回值归一化成 {@code {"ok":...}} 响应体（二进制结果原样透传）。 */
    public static Object normalize(Object result) {
        if (result == null) {
            return Map.of("ok", true);
        }
        if (result instanceof ScaffoldResult sr) {
            return sr.isBinary() ? sr.binary() : sr.toMap();
        }
        if (result instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            if (map.containsKey("ok")) {
                // 函数自己给的 ok 就是最终语义，直接当响应体（顺手把 key 统一成 String）
                for (Map.Entry<?, ?> e : map.entrySet()) {
                    out.put(String.valueOf(e.getKey()), e.getValue());
                }
                return out;
            }
            out.put("ok", true);
            out.put("result", map);
            return out;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("result", result);
        return out;
    }

    /**
     * 统一的失败响应体（老入口，保留兼容）。失败信封改成
     * {@code {"ok":false,"error":{"code":...,"message":...,"hint":...}}}：code 由消息
     * 文本稳定推导出来，hint 给「下一步该跑什么」。
     */
    public static Map<String, Object> error(String message) {
        String text = message == null || message.isBlank() ? "unknown error" : message;
        String code = errorCode(text);
        return error(code, text, defaultHintFor(code));
    }

    /** 带稳定 code / message / hint 的失败信封。 */
    public static Map<String, Object> error(String code, String message, String hint) {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("code", code == null || code.isBlank() ? "INTERNAL_ERROR" : code);
        err.put("message", message == null || message.isBlank() ? "unknown error" : message);
        err.put("hint", hint == null || hint.isBlank() ? defaultHintFor(code) : hint);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", false);
        out.put("error", err);
        return out;
    }

    /** 带稳定 code，hint 走默认值。 */
    public static Map<String, Object> error(String code, String message) {
        return error(code, message, null);
    }

    /**
     * 把失败消息映射成稳定 code（同一类消息永远得到同一 code，方便 CLI 与测试认）。
     */
    public static String errorCode(String message) {
        String m = message == null ? "" : message.toLowerCase(java.util.Locale.ROOT);
        if (m.startsWith("no such function")) return "UNKNOWN_FUNCTION";
        if (m.startsWith("invalid function name")) return "INVALID_ARGS";
        if (m.startsWith("missing required param")) return "INVALID_ARGS";
        if (m.startsWith("param ")) return "INVALID_ARGS";
        if (m.startsWith("request body too large") || m.startsWith("file too large") || m.startsWith("too large")) {
            return "BUDGET_EXCEEDED";
        }
        if (m.startsWith("forbidden")) return "FORBIDDEN";
        if (m.startsWith("method not allowed")) return "METHOD_NOT_ALLOWED";
        if (m.startsWith("no such endpoint") || m.startsWith("no route") || m.startsWith("not found")) {
            return "NOT_FOUND";
        }
        if (m.startsWith("no such schedule")) return "NOT_FOUND";
        if (m.startsWith("no world loaded")) return "NOT_SUPPORTED";
        if (m.startsWith("client-scope")) return "NOT_SUPPORTED";
        if (m.startsWith("timeout") || m.contains("timed out")) return "TIMEOUT";
        if (m.startsWith("budget")) return "BUDGET_EXCEEDED";
        if (m.startsWith("no such registry")) return "INVALID_ARGS";
        if (m.startsWith("no such player") || m.startsWith("unknown entity")) return "INVALID_ARGS";
        if (m.startsWith("request body") || m.startsWith("bad request") || m.startsWith("body")) return "BAD_REQUEST";
        if (m.contains("must be") || m.contains("too large") || m.contains("invalid") || m.contains("is empty")) {
            return "INVALID_ARGS";
        }
        if (m.contains("not loaded") || m.contains("no world")) return "NOT_SUPPORTED";
        return "INTERNAL_ERROR";
    }

    /** 稳定 code 对应的默认 hint（下一步该跑什么）。 */
    public static String defaultHintFor(String code) {
        if (code == null) return "看 <project>/run/mcadb-launch.log 的服务端记录";
        switch (code) {
            case "UNKNOWN_FUNCTION": return "先跑 mcadb functions --json 看可用函数名";
            case "INVALID_ARGS": return "先跑 mcadb functions --json 看参数名与类型";
            case "BUDGET_EXCEEDED": return "把一次操作拆小，或分多次调用";
            case "NOT_SUPPORTED": return "先 mcadb launch 起一个客户端，再试（客户端能力专用）";
            case "TIMEOUT": return "调大超时或重试；一直超时就看 <project>/run/mcadb-launch.log";
            case "FORBIDDEN": return "检查 token：-t/--token 或 MCADB_TOKEN 要和 run/config/mcadb-common.toml 一致";
            case "METHOD_NOT_ALLOWED": return "换用文档里写的 HTTP 方法（GET/POST）";
            case "NOT_FOUND": return "检查请求路径拼写";
            default: return "看 <project>/run/mcadb-launch.log 的服务端记录";
        }
    }

    /** 从异常里抽出可读消息；空消息回落到类名。 */
    public static String errorMessage(Throwable t) {
        String msg = t.getMessage();
        if (msg == null || msg.isBlank()) {
            return t.getClass().getName();
        }
        return msg;
    }

    /** 校验结果：要么有 args，要么有 error。 */
    public static final class Coerced {
        private final Map<String, Object> args;
        private final String error;

        private Coerced(Map<String, Object> args, String error) {
            this.args = args;
            this.error = error;
        }

        static Coerced ok(Map<String, Object> args) {
            return new Coerced(args, null);
        }

        static Coerced error(String error) {
            return new Coerced(null, error);
        }

        public boolean isOk() {
            return error == null;
        }

        public Map<String, Object> args() {
            return args;
        }

        public String error() {
            return error;
        }
    }
}
