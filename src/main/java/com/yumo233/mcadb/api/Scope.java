package com.yumo233.mcadb.api;

/**
 * 函数的作用域（哪一侧能调用它）。
 *
 * <ul>
 *   <li>{@link #SERVER} —— 服务端作用域，默认。专用服务器和集成服务器都能跑，
 *       可以碰世界 / 实体 / 玩家；HTTP 线程调用时会自动 {@code server.execute} 到服务端线程。</li>
 *   <li>{@link #CLIENT} —— 客户端作用域。只有物理客户端有实现（截图、UI dump、键鼠注入、
 *       进出游戏世界），专用服务器上调用会返回错误而不是崩。</li>
 * </ul>
 *
 * <p>为什么要区分：NeoForge 的 jar 是 universal 的，专用服务器 classpath 上根本没有
 * {@code net.minecraft.client.*} 类。所以客户端代码全部隔离在 {@code .client} 包里，
 * 只用接口和字符串名字引用，避免 {@code NoClassDefFoundError}。
 */
public enum Scope {

    /** 服务端作用域（默认），可以碰世界。 */
    SERVER,

    /** 客户端作用域，只有物理客户端有实现。 */
    CLIENT
}
