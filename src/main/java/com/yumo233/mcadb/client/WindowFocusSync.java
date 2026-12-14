package com.yumo233.mcadb.client;

import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 窗口焦点 ↔ 光标模式的同步器（MO-FOCUS-1 / MO-FOCUS-2）。
 *
 * <p>vanilla 的焦点回调只把 {@code Minecraft.windowActive} 改成 false，既不释放
 * 已抓取的指针，也不切 cursor mode——后台窗口可以一直拿着
 * {@code GLFW_CURSOR_DISABLED}，把系统光标锁在游戏里；这就是「后台启动抢鼠标、
 * 只有前台→后台切一轮才解锁」的根因。
 *
 * <p>这里在焦点变化的入口主动补一刀：
 * <ul>
 *   <li>失焦：只要指针还处于抓取状态就立刻释放，再把 cursor mode 强制为
 *       {@code GLFW_CURSOR_NORMAL}。释放走 {@code MouseHandler.releaseMouse()}，
 *       它内部的 {@code InputConstants.grabOrReleaseMouse} 因「已失焦」被
 *       {@link com.yumo233.mcadb.mixin.InputConstantsMixin} 拦成
 *       「只切模式、不摆光标」，所以不会把系统光标拽回窗口中心；</li>
 *   <li>重新聚焦：按当前状态重新决定——只有「人类态 + 在世界里 + 没开界面」
 *       才通过 vanilla 的 {@code grabMouse()} 抓回（此时窗口已聚焦，vanilla 的
 *       中心摆位原样还原）；AI 态/界面打开中一律保持 NORMAL。</li>
 * </ul>
 *
 * <p>模式判定本体在 {@link MouseFocusRules#cursorModeForState}，本类只负责在
 * 焦点事件里执行，不在别处写第二份 if。
 */
public final class WindowFocusSync {

    private static final Logger LOGGER = LoggerFactory.getLogger("mc-adb");

    private WindowFocusSync() {
    }

    /** {@code Minecraft.setWindowActive} 的 TAIL 注入点调用这里。 */
    public static void onWindowFocusChanged(Minecraft mc, boolean focused) {
        if (mc == null || mc.mouseHandler == null) {
            // 窗口刚建好、mouseHandler 还没 new 出来（Minecraft 构造函数里）：
            // 此时没有任何抓取状态可同步，直接放行。
            return;
        }
        if (!mc.isSameThread()) {
            // 理论上 GLFW 焦点回调在客户端线程；万一不是，排回客户端线程再动状态。
            mc.execute(() -> onWindowFocusChanged(mc, focused));
            return;
        }
        if (!focused) {
            releaseOnFocusLost(mc);
            return;
        }
        regrabOnFocusGained(mc);
    }

    /** 失焦：立刻释放指针并把模式压回 NORMAL，系统光标归操作系统。 */
    private static void releaseOnFocusLost(Minecraft mc) {
        boolean ai = AiControl.isAi();
        if (mc.mouseHandler.isMouseGrabbed()) {
            LOGGER.info("窗口失焦：释放抓取的指针（ai={}）", ai);
            mc.mouseHandler.releaseMouse();
        }
        forceNormalCursorMode(mc);
    }

    /** 重新聚焦：按当前状态重新决定是否抓回；AI/界面中保持 NORMAL。 */
    private static void regrabOnFocusGained(Minecraft mc) {
        boolean ai = AiControl.isAi();
        boolean inWorld = mc.level != null;
        boolean noScreen = mc.screen == null && mc.getOverlay() == null;
        if (!MouseFocusRules.mayCaptureSystemCursor(ai, true, inWorld, noScreen)) {
            // AI 态、主菜单或开着界面：不允许捕获，模式必须仍是 NORMAL。
            forceNormalCursorMode(mc);
            return;
        }
        long handle = mc.getWindow() == null ? 0L : mc.getWindow().getWindow();
        int actualMode = handle == 0L
                ? MouseFocusRules.GLFW_CURSOR_NORMAL
                : GLFW.glfwGetInputMode(handle, GLFW.GLFW_CURSOR);
        boolean grabbed = mc.mouseHandler.isMouseGrabbed();
        if (!MouseFocusRules.shouldRegrabOnFocusGained(ai, inWorld, noScreen, grabbed, actualMode)) {
            return;
        }
        if (grabbed) {
            // 后台启动的陈旧字段：mouseGrabbed=true 但系统其实 NORMAL。
            // 先走 vanilla release 把字段复位，再抓回；此处窗口已聚焦，
            // HUMAN 世界无界面，release/grab 的中心摆位就是 vanilla 行为。
            mc.mouseHandler.releaseMouse();
        }
        LOGGER.info("窗口重新聚焦：HUMAN 世界内无界面，按 vanilla 抓回指针");
        mc.mouseHandler.grabMouse();
    }

    /**
     * 直接把 cursor mode 切成 NORMAL，不经过 {@code InputConstants.grabOrReleaseMouse}
     * （那条路会摆系统光标）。这是全仓第二处、也是最后一处光标模式写入点；
     * 除它之外只有 {@code InputConstantsMixin}。
     */
    private static void forceNormalCursorMode(Minecraft mc) {
        if (mc.getWindow() == null) {
            return;
        }
        long handle = mc.getWindow().getWindow();
        if (handle != 0L) {
            GLFW.glfwSetInputMode(handle, GLFW.GLFW_CURSOR, MouseFocusRules.GLFW_CURSOR_NORMAL);
        }
    }
}
