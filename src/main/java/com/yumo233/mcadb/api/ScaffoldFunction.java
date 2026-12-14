package com.yumo233.mcadb.api;

import java.util.Map;

/**
 * 一个可被 AI / HTTP / 指令调用的函数。
 *
 * <p>这是唯一的抽象方法，所以可以直接写 lambda：
 * <pre>{@code
 * ScaffoldApi.register("worldbox.spawnCitizen", "生成市民", List.of(...),
 *         args -> Map.of("ok", true));
 * }</pre>
 *
 * <p>约定：
 * <ul>
 *   <li>{@code args} 已经按 {@link Param} schema 做过类型转换，取值时可以直接强转；</li>
 *   <li>调用线程**一定是服务端线程**（HTTP 入口已经 {@code server.execute} 过），
 *       所以函数内部可以放心碰 {@code ServerLevel} / {@code Entity}；</li>
 *   <li>返回值只允许是 Map / List / Number / String / Boolean / null（或 {@link ScaffoldResult}）；</li>
 *   <li>抛异常会被捕获并转成 {@code {"ok":false,"error":"..."}}，不会把 HTTP 线程打挂。</li>
 * </ul>
 */
@FunctionalInterface
public interface ScaffoldFunction {

    /**
     * 执行函数。
     *
     * @param args 按 schema 转换后的参数，key 是参数名
     * @return Map / List / Number / String / Boolean / null，或 {@link ScaffoldResult}
     * @throws Exception 任何异常都会被调用方捕获并转成错误结果
     */
    Object call(Map<String, Object> args) throws Exception;

    /**
     * 这个函数在哪一侧执行。默认是 {@link Scope#SERVER}。
     *
     * <p>客户端专属函数（{@code client.screenshot} 等）要覆盖成 {@link Scope#CLIENT}；
     * 专用服务器上调用 CLIENT 作用域的函数会返回
     * {@code {"ok":false,"error":"..."}}，不会崩。
     */
    default Scope scope() {
        return Scope.SERVER;
    }
}
