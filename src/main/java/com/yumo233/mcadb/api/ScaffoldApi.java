package com.yumo233.mcadb.api;

import com.yumo233.mcadb.core.FunctionRegistry;

import java.util.List;
import java.util.Map;

/**
 * mc-adb 的公开入口，别的模组就调这个类。
 *
 * <p>典型用法（在自己的 {@code FMLCommonSetupEvent} 或 {@code ServerStartingEvent} 里）：
 * <pre>{@code
 * ScaffoldApi.register(
 *     "worldbox.spawnCitizen",                  // 必须带命名空间
 *     "在指定位置生成一个市民",                   // 给 AI 看的一句话说明
 *     List.of(
 *         Param.intParam("x"),
 *         Param.intParam("y"),
 *         Param.intParam("z"),
 *         Param.stringParam("faction", "neutral")
 *     ),
 *     args -> {
 *         int x = ((Number) args.get("x")).intValue();
 *         int y = ((Number) args.get("y")).intValue();
 *         int z = ((Number) args.get("z")).intValue();
 *         String faction = (String) args.get("faction");
 *         // 这里已经在服务端线程了，可以直接碰世界
 *         return Map.of("ok", true, "entityId", 123);
 *     }
 * );
 * }</pre>
 *
 * <p>注册之后这个函数立刻能被 HTTP（{@code POST /api/call}）、{@code /scaffold call}
 * 和调度器（{@code POST /api/schedule}）看到 —— 它<em>不</em>需要等某个世界加载。
 */
public final class ScaffoldApi {

    private ScaffoldApi() {
    }

    /** 全局唯一的注册表（JVM 级别，跟世界无关）。 */
    public static FunctionRegistry registry() {
        return FunctionRegistry.instance();
    }

    // ------------------------------------------------------------------
    // 注册
    // ------------------------------------------------------------------

    /**
     * 注册一个函数。
     *
     * @param name        形如 {@code modid.functionName}，必须匹配 {@code ^[a-z0-9_]+\.[a-zA-Z0-9_]+$}
     * @param description 给 AI 看的一句话说明，建议写清「干什么」和「要注意什么」
     * @param params      参数 schema，顺序随意，调用方按名字传
     * @param function    执行体；在服务端线程被调用
     * @throws IllegalArgumentException 名字不合规 / 重复注册 / 参数或函数为 null
     */
    public static void register(String name, String description, List<Param> params,
                                ScaffoldFunction function) {
        registry().register(name, description, params, function, false, namespaceOf(name), function == null ? Scope.SERVER : function.scope());
    }

    /**
     * 注册一个作用域不是默认值的函数。客户端专属函数传 {@link Scope#CLIENT}。
     */
    public static void register(String name, String description, List<Param> params,
                                ScaffoldFunction function, Scope scope) {
        registry().register(name, description, params, function, false, namespaceOf(name), scope);
    }

    /**
     * 注册一个不带参数的函数。
     */
    public static void register(String name, String description, ScaffoldFunction function) {
        register(name, description, List.of(), function);
    }

    /**
     * 注册一个内置函数（{@code mc.*} / {@code client.*} 前缀）。标记 {@code builtin=true}，
     * 这样 {@code /api/functions} 和 {@code /scaffold list} 里能一眼区分出哪些是自带的。
     */
    public static void registerBuiltin(String name, String description, List<Param> params,
                                       ScaffoldFunction function) {
        registerBuiltin(name, description, params, function, function == null ? Scope.SERVER : function.scope());
    }

    /**
     * 注册一个内置函数，并显式指定作用域。
     */
    public static void registerBuiltin(String name, String description, List<Param> params,
                                       ScaffoldFunction function, Scope scope) {
        registry().register(name, description, params, function, true, "mcadb", scope);
    }

    /**
     * 注销一个函数。
     *
     * @return 是否真的删掉了
     */
    public static boolean unregister(String name) {
        return registry().unregister(name);
    }

    // ------------------------------------------------------------------
    // 查询 / 调用
    // ------------------------------------------------------------------

    /** 按名字查一个已注册函数，不存在返回 null。 */
    public static FunctionRegistry.RegisteredFunction get(String name) {
        return registry().get(name);
    }

    /** 所有已注册函数，按名字排序。 */
    public static List<FunctionRegistry.RegisteredFunction> list() {
        return registry().list();
    }

    /** 已注册函数数量。 */
    public static int size() {
        return registry().size();
    }

    /**
     * 校验并调用一个函数（<b>当前线程</b>，不做任何线程跳转）。
     *
     * <p>绝大多数调用方应该用 {@code ScaffoldServer.callFunctionOnServerThread}，
     * 只有确定自己已经在服务端线程时才直接调这个。
     *
     * @return 一定能直接 JSON 序列化的响应体
     */
    public static Object invoke(String name, Map<String, Object> args) {
        return registry().invoke(name, args);
    }

    /**
     * 只校验参数，不执行。
     *
     * @return 错误描述，或 null 表示通过
     */
    public static String validate(String name, Map<String, Object> args) {
        return registry().validate(name, args);
    }

    /** 函数名前缀（{@code .} 前面的部分）。 */
    static String namespaceOf(String name) {
        int dot = name.indexOf('.');
        return dot < 0 ? "unknown" : name.substring(0, dot);
    }
}
