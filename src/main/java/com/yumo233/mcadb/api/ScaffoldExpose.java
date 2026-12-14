package com.yumo233.mcadb.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 把模组自己的方法一行注解暴露成脚手架函数（对齐 adb 的 {@code android:debuggable="true"}）。
 *
 * <h3>用法</h3>
 * <pre>{@code
 * public final class MyApi {
 *     @ScaffoldExpose(name = "spawnCitizen", description = "在指定位置生成一个市民")
 *     public static Map<String, Object> spawnCitizen(int x, int y, int z, String faction) { ... }
 * }
 * }</pre>
 * 之后 {@code /api/functions} 里就会出现 {@code mymod.spawnCitizen}，AI 自己就能发现并调用，
 * 不需要模组再写一段 {@code ScaffoldApi.register(...)} 样板代码。
 *
 * <h3>为什么注解要「按全限定名字符串比对」而不是 {@code Class.forName}</h3>
 * 别的模组可以只 {@code compileOnly} 依赖我们、甚至把这份注解源码复制进自己的 jar。
 * 只要全限定名还是 {@code com.yumo233.mcadb.api.ScaffoldExpose}，
 * 扫描就能认出它；反过来，我们扫描时也从不去加载那个注解类，
 * 不会因为对方没有这个类而 {@code NoClassDefFoundError}。
 *
 * <h3>硬性限制（不满足就跳过 + 打 WARN，绝不猜）</h3>
 * <ul>
 *   <li>方法必须是 {@code static} —— 我们不替模组构造实例、也不碰它的单例状态。</li>
 *   <li>参数类型只认 {@code int/long/double/float/boolean/String} 及包装类、
 *       {@code List}（收 JSON 数组）、{@code Map}（收 JSON 对象）；其它一律跳过。</li>
 *   <li>函数名必须过 {@code ^[a-z0-9_]+\.[a-zA-Z0-9_]+$}（{@code FunctionRegistry} 的正则）。
 *       方法名不合法时先转小写下划线再校验一次，还不过就跳过。</li>
 * </ul>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ScaffoldExpose {

    /** 函数名后缀，缺省用方法名。完整名字是 {@code <modid>.<name>}。 */
    String name() default "";

    /** 给 AI 看的一句话描述，缺省 {@code "exposed from <类>#<方法>"}。 */
    String description() default "";

    /**
     * 作用域：{@link Side#BOTH}（缺省，按当前物理侧注册）/ {@link Side#SERVER} /
     * {@link Side#CLIENT}。
     *
     * <p>{@code BOTH} 不等于「两边都能调」—— 注册表里只有 SERVER / CLIENT 两档，
     * 所以 {@code BOTH} 按当前侧决定：专用服务器注册成 SERVER，物理客户端注册成 CLIENT。
     */
    Side side() default Side.BOTH;

    enum Side {
        BOTH, SERVER, CLIENT
    }
}
