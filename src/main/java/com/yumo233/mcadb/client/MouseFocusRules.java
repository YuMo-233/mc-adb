package com.yumo233.mcadb.client;

/**
 * 鼠标所有权的纯逻辑判定。
 *
 * <p>这个类是「AI 态 / HUMAN 态谁拥有哪条鼠标通路」的唯一决策点：mixin 与客户端
 * 代码只负责执行，不在这里再散落第二份 if。所有方法都不 import {@code net.minecraft}，
 * 可以在纯 JVM 单测里跑（MO3）。
 *
 * <p>所有权模型：
 * <ul>
 *   <li>AI 态：游戏内坐标只由 {@link LogicalCursor} 写入；系统光标零触碰；
 *       非注入期人类真鼠标在 GLFW 回调入口整体断流；</li>
 *   <li>HUMAN 态：原版行为全部还原。</li>
 * </ul>
 */
public final class MouseFocusRules {

    /**
     * {@code GLFW_CURSOR_NORMAL}（0x34001）：系统光标自由移动，不捕获、不隐藏。
     *
     * <p>这里不 import LWJGL，纯逻辑单测才能在没有 GLFW 的 JVM 里锁住这个值。
     * {@code GLFW_CURSOR_DISABLED}（0x34003）虽然叫“禁用”，实际会隐藏并捕获
     * 系统光标，AI 态任何情况下都不能落到那一档。
     */
    public static final int GLFW_CURSOR_NORMAL = 0x34001;

    /**
     * {@code GLFW_CURSOR_DISABLED}（0x34003）：vanilla 世界内抓鼠标用的值。
     * 这个模式会隐藏并捕获系统光标，只在「窗口已聚焦 + 人类态 + 在世界里 +
     * 没开界面」这一种组合下允许下发。
     */
    public static final int GLFW_CURSOR_DISABLED = 0x34003;

    private MouseFocusRules() {
    }

    /**
     * AI 态请求切换 cursor mode 时，实际应该下发的模式。
     *
     * <p>vanilla 在世界内用 {@code GLFW_CURSOR_DISABLED} 抓鼠标；即使不调
     * {@code glfwSetCursorPos}，这个模式本身也会把系统光标捕获进窗口。AI 态
     * 要的是“真鼠标自由、游戏内坐标只走逻辑光标”，所以无论 vanilla 请求
     * NORMAL 还是 DISABLED，一律压成 NORMAL。HUMAN 态原样透传。
     */
    public static int cursorModeForAi(boolean ai, int requestedMode) {
        return ai ? GLFW_CURSOR_NORMAL : requestedMode;
    }

    /**
     * 当前组合是否允许把系统光标捕获进游戏窗口。
     *
     * <p>唯一放行条件：窗口已聚焦 + 人类态 + 在世界里 + 没开任何 Screen。
     * 后台启动、最小化、AI 态、界面打开中，任何一种不满足都不许捕获。
     */
    public static boolean mayCaptureSystemCursor(boolean ai, boolean focused,
                                                 boolean inWorld, boolean noScreen) {
        return !ai && focused && inWorld && noScreen;
    }

    /**
     * 决定这次 {@code grabOrReleaseMouse} 应该下发的 cursor mode。
     *
     * <p>只有 {@link #mayCaptureSystemCursor} 为 true 的组合原样透传 vanilla 的
     * 请求（世界内就是 DISABLED）；其余一律 NORMAL——这是光标模式判据的
     * 单点，焦点变化和 grab/release 两条路都必须走这里。
     */
    public static int cursorModeForState(boolean ai, boolean focused,
                                         boolean inWorld, boolean noScreen,
                                         int requestedMode) {
        if (mayCaptureSystemCursor(ai, focused, inWorld, noScreen)) {
            return requestedMode;
        }
        return GLFW_CURSOR_NORMAL;
    }

    /**
     * 窗口重新获得焦点时是否要立刻抓回指针。
     *
     * <p>只有人类态 + 在世界里 + 没开界面才抓（vanilla 的正常游戏体验）；
     * AI 态永远不抓（系统光标归人类），开着界面也不抓。
     *
     * <p>{@code mouseGrabbed} 与 {@code actualMode} 一起看，是为了兜住后台启动的
     * 陈旧状态：vanilla 的 {@code MouseHandler.grabMouse()} 先把 mouseGrabbed 写成
     * true 再调 grabOrReleaseMouse，而后台那次 DISABLED 已被闸门拦成 NORMAL；
     * 等用户第一次点回窗口时，字段说「抓着」、系统其实没抓，必须重新走一遍抓回。
     */
    public static boolean shouldRegrabOnFocusGained(boolean ai, boolean inWorld, boolean noScreen,
                                                    boolean mouseGrabbed, int actualMode) {
        return !ai && inWorld && noScreen && (!mouseGrabbed || actualMode != GLFW_CURSOR_DISABLED);
    }

    /**
     * 人类真鼠标是否在 {@code MouseHandler.onMove/onPress/onScroll} 入口整体断流。
     *
     * <p>AI 且非注入期才断；AI 自己的注入输入不能被自己吞掉，HUMAN 态完全放行。
     */
    public static boolean shouldCutHumanMouse(boolean ai, boolean injecting) {
        return ai && !injecting;
    }

    /** AI 态下每 tick 把逻辑光标强制同步进 {@code MouseHandler.xpos/ypos}。 */
    public static boolean shouldSyncLogicalCursor(boolean ai) {
        return ai;
    }

    /**
     * AI 态下是否跳过系统光标位置写入（{@code GLFW.glfwSetCursorPos}）。
     *
     * <p>AI 且最小化/后台/注入/非注入一律 true：任何路径都不许把真鼠标拽来拽去。
     * cursor mode 另行由 {@link #cursorModeForAi(boolean, int)} 强制为不捕获的
     * {@code GLFW_CURSOR_NORMAL}，不能沿用 vanilla 世界内的 DISABLED。
     */
    public static boolean shouldBlockSystemCursorMove(boolean ai) {
        return ai;
    }

    /**
     * AI 态悬停渲染兜底：非注入期不画人类的悬停反馈（tooltip/高亮）。
     * 与断流是两道闸：断流管事件，这条管已经留在界面状态里的悬停。
     */
    public static boolean shouldHideHover(boolean ai, boolean injecting) {
        return ai && !injecting;
    }

    /**
     * 每 tick 同步后 {@code MouseHandler.xpos/ypos} 应该是什么。
     *
     * <p>AI 态取逻辑光标（无效值退回当前值，不凭空造一个正中）；HUMAN 态逻辑光标
     * 失效，永远返回游戏当前值，一切照旧。坐标夹进窗口，避免把字段写出屏幕。
     *
     * @return {@code [x, y]}
     */
    public static double[] syncedPosition(boolean ai, boolean hasLogical,
                                          double logicalX, double logicalY,
                                          double currentX, double currentY,
                                          int windowWidth, int windowHeight) {
        if (!ai || !hasLogical || !isFinite(logicalX) || !isFinite(logicalY)) {
            return new double[]{currentX, currentY};
        }
        return new double[]{
                clampToWindow(logicalX, windowWidth),
                clampToWindow(logicalY, windowHeight),
        };
    }

    /**
     * GLFW 回调旁路坐标（窗口屏幕像素）换算成 GUI 坐标。
     *
     * <p>断流后 {@code MouseHandler.xpos/ypos} 不再跟随人类真鼠标，接管按钮的
     * hitTest 只能用这条旁路。窗口尺寸未知时原样返回，不放大成天文数字。
     *
     * @return {@code [guiX, guiY]}
     */
    public static double[] nativeToGui(double nativeX, double nativeY,
                                       int windowWidth, int windowHeight,
                                       int guiWidth, int guiHeight) {
        if (windowWidth <= 0 || windowHeight <= 0 || guiWidth <= 0 || guiHeight <= 0) {
            return new double[]{nativeX, nativeY};
        }
        return new double[]{
                nativeX * guiWidth / windowWidth,
                nativeY * guiHeight / windowHeight,
        };
    }

    /** GUI 坐标是否落在接管按钮上（与 {@link TakeoverOverlay} 的绘制矩形一致）。 */
    public static boolean isInsideTakeoverButton(double guiX, double guiY, double guiWidth) {
        double left = (guiWidth - TakeoverOverlay.WIDTH) / 2.0;
        double right = left + TakeoverOverlay.WIDTH;
        double top = TakeoverOverlay.TOP_MARGIN;
        double bottom = top + TakeoverOverlay.HEIGHT;
        return guiX >= left && guiX <= right && guiY >= top && guiY <= bottom;
    }

    /** 旁路坐标一步到位：换算 GUI 坐标并判定接管按钮。 */
    public static boolean takeoverHitTest(double nativeX, double nativeY,
                                          int windowWidth, int windowHeight,
                                          int guiWidth, int guiHeight) {
        double[] gui = nativeToGui(nativeX, nativeY, windowWidth, windowHeight, guiWidth, guiHeight);
        return isInsideTakeoverButton(gui[0], gui[1], guiWidth);
    }

    /** 既有 API（{@code /api/input/move}）的整数坐标夹取：右下角是 width-1。 */
    public static int clampToWindow(int value, int limit) {
        if (limit <= 0) {
            return 0;
        }
        if (value < 0) {
            return 0;
        }
        if (value >= limit) {
            return limit - 1;
        }
        return value;
    }

    private static double clampToWindow(double value, int limit) {
        if (limit <= 0 || !isFinite(value)) {
            return 0.0;
        }
        if (value < 0.0) {
            return 0.0;
        }
        if (value >= limit) {
            return limit - 1.0;
        }
        return value;
    }

    private static boolean isFinite(double value) {
        return !Double.isNaN(value) && !Double.isInfinite(value);
    }
}
