package com.yumo233.mcadb;

import com.yumo233.mcadb.api.Param;
import com.yumo233.mcadb.api.ScaffoldApi;
import com.yumo233.mcadb.api.ScaffoldExpose;
import com.yumo233.mcadb.api.Scope;
import net.neoforged.fml.loading.FMLEnvironment;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code @ScaffoldExpose} 注解的自检样本（#50 的 G41 / G43 / G44 靠它验证）。
 *
 * <p>{@code ExposeScanner} 在 {@code FMLLoadCompleteEvent} 里扫描整个进程，
 * 这个类也在扫描范围内，所以它的方法会变成：
 *
 * <ul>
 *   <li>{@code mcadb.exposeProbe} —— 注解 + static，应该出现在 {@code /api/functions}
 *       且能通过 HTTP 调用；</li>
 *   <li>{@code mcadb.unannotatedProbe} —— 没有注解，<em>必须</em>不会出现（G43）；</li>
 *   <li>{@code mcadb.annotatedInstanceProbe} —— 有注解但不是 static，
 *       应该被拒绝并在日志里 WARN（G44）。</li>
 *   <li>{@code mcadb.overrideProbe} —— 注解先挂载，随后 {@link #registerManualOverrides()}
 *       用 {@link ScaffoldApi#register} 手动注册同名函数，验证「覆盖而不是报错」（G42）。</li>
 * </ul>
 */
public final class ScaffoldSelfTest {

    private ScaffoldSelfTest() {
    }

    /**
     * G41 主样本：注解 + static + 一个 String 参数。
     *
     * @param tag 随便传，会原样回显
     */
    @ScaffoldExpose(name = "exposeProbe", description = "注解自检探针：原样回传 tag 并返回 n=1")
    public static Map<String, Object> exposeProbe(String tag) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tag", tag);
        out.put("n", 1);
        return out;
    }

    /** G43：public static 但没有注解 —— 扫描器必须把它忽略掉。 */
    public static Map<String, Object> unannotatedProbe(String tag) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tag", tag);
        out.put("shouldNeverBeExposed", true);
        return out;
    }

    /** G42 的注解样本：先被扫描挂载，随后被 {@link #registerManualOverrides()} 覆盖。 */
    @ScaffoldExpose(name = "overrideProbe", description = "G42 样本：注解挂载，随后应被手动注册覆盖")
    public static Map<String, Object> overrideProbe(String tag) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", "annotation");
        out.put("tag", tag);
        return out;
    }

    /**
     * G42：注解挂载之后，用普通的 {@link ScaffoldApi#register} 注册同名函数。
     *
     * <p>必须在 {@code ExposeScanner.scan()} <b>之后</b>调用（{@code FMLLoadCompleteEvent} 里），
     * 否则扫描器会把手动注册的那条覆盖回去。
     *
     * <p>语义选择：覆盖（后注册者赢），不是跳过 —— 注解是「平台层」声明，
     * 显式 {@code register} 是「业务层」意图，业务层应该能盖掉平台层，
     * 而且要能改描述 / 参数 schema。
     */
    public static void registerManualOverrides() {
        // scope 要按当前侧给：lambda 默认的 scope 是 SERVER，客户端覆盖后
        // 会被 HTTP 当成服务端函数，没世界就报 no world loaded。
        Scope scope = FMLEnvironment.dist.isClient() ? Scope.CLIENT : Scope.SERVER;
        ScaffoldApi.register(
                "mcadb.overrideProbe",
                "G42 样本：手动注册覆盖注解挂载",
                List.of(Param.stringParam("tag")),
                args -> {
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("from", "manual");
                    out.put("tag", args.get("tag"));
                    return out;
                },
                scope);
    }

    /**
     * G44：有注解但不是 static —— 扫描器必须 WARN 并跳过（绝不替你构造实例）。
     *
     * <p>故意写成实例方法；如果哪天有人给它补了 {@code static}，
     * G44 的日志断言就会失效，注意别手滑。
     */
    @ScaffoldExpose(name = "annotatedInstanceProbe", description = "G44 样本：非静态，必须被拒绝")
    public Map<String, Object> annotatedInstanceProbe(String tag) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tag", tag);
        return out;
    }
}
