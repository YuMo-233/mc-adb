package com.yumo233.mcadb.client;

/**
 * {@code MouseHandler} 上由 {@code MouseHandlerMixin} 补出来的两条坐标通路。
 *
 * <p>接口放在 {@code client} 包里，普通客户端代码只依赖接口，不直接依赖运行时
 * 才合并进 vanilla 的 mixin 类。
 *
 * <ul>
 *   <li>逻辑通路：只写 {@code MouseHandler.xpos/ypos}，供 AI 使用；</li>
 *   <li>人类通路：写字段并移动系统光标，仅供 HUMAN 态调试接口使用；</li>
 *   <li>旁路：记录 GLFW 回调里的人类真鼠标位置，断流后仍可供接管按钮 hitTest。</li>
 * </ul>
 */
public interface MouseCursorTarget {

    /** 只写游戏内坐标字段，绝不调用 {@code GLFW.glfwSetCursorPos}。 */
    void mcadb$setLogicalCursorPosition(double x, double y);

    /** HUMAN 态调试移动：同时写字段和系统光标；AI 态调用会被 mixin 拒绝系统写入。 */
    void mcadb$setHumanCursorPosition(double x, double y);

    /** 是否至少收到过一次真实 GLFW 鼠标回调。 */
    boolean mcadb$hasNativePosition();

    /** 旁路记录的人类真鼠标 X（窗口屏幕像素）。 */
    double mcadb$nativeX();

    /** 旁路记录的人类真鼠标 Y（窗口屏幕像素）。 */
    double mcadb$nativeY();
}
