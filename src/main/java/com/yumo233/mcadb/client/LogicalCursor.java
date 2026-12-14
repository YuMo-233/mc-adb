package com.yumo233.mcadb.client;

import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.gui.screens.Screen;

/**
 * AI 态唯一权威的游戏内光标，坐标与 {@link MouseHandler#xpos()} 同用窗口屏幕像素。
 *
 * <p>这里只保存和分派逻辑坐标。写入 {@code MouseHandler.xpos/ypos} 必须经过
 * {@link MouseCursorTarget#mcadb$setLogicalCursorPosition(double, double)}，
 * 该方法只写字段、不调用 GLFW。人类真鼠标的位置由 {@code MouseHandlerMixin} 的
 * 旁路记录，本类不拿它覆盖 AI 的位置。
 *
 * <p>所有入口都允许从 HTTP 工作线程调用；真正接触 Minecraft 对象与写坐标的调用由
 * 既有的 {@link ClientThread} 切回客户端线程，坐标字段因此只在客户端线程读写。
 */
public final class LogicalCursor {

    private static volatile boolean hasPosition;
    private static volatile double x;
    private static volatile double y;

    private LogicalCursor() {
    }

    /**
     * 进入 AI 态时给逻辑光标一个起点：优先用断流旁路记到的人类真鼠标位置，
     * 否则沿用 MouseHandler 当前位置。已有 AI 移动结果时不覆盖。
     */
    public static void activate(Minecraft minecraft) {
        if (hasPosition) {
            apply(minecraft);
            return;
        }
        MouseHandler mouse = minecraft.mouseHandler;
        double startX = mouse.xpos();
        double startY = mouse.ypos();
        if (mouse instanceof MouseCursorTarget target && target.mcadb$hasNativePosition()) {
            startX = target.mcadb$nativeX();
            startY = target.mcadb$nativeY();
        }
        setPosition(startX, startY);
        apply(minecraft);
    }

    /** HUMAN 态逻辑光标失效，下一次进 AI 会重新从旁路取起点。 */
    public static void deactivate() {
        hasPosition = false;
    }

    /** 每 tick 强制同步；vanilla 或别的 mod 中途写了中心点，也会在下一 tick 被扳回。 */
    public static void tick(Minecraft minecraft) {
        if (!MouseFocusRules.shouldSyncLogicalCursor(AiControl.isAi())) {
            return;
        }
        if (!hasPosition) {
            activate(minecraft);
            return;
        }
        apply(minecraft);
    }

    /**
     * AI 的 move：只更新逻辑坐标和 MouseHandler 字段，并向当前 Screen 派发 mouseMoved。
     * 参数是窗口屏幕像素，不触碰系统光标。
     */
    public static void moveToScreen(Minecraft minecraft, double screenX, double screenY) {
        setPosition(screenX, screenY);
        apply(minecraft);
        dispatchMouseMoved(minecraft);
    }

    /**
     * AI 的 tap/swipe：输入参数是 GUI 坐标，先换算成屏幕像素写入逻辑光标，
     * 再派发同一位置的 Screen.mouseMoved，保证后续点击与悬停指向同一个点。
     */
    public static void moveToGui(Minecraft minecraft, double guiX, double guiY) {
        Window window = minecraft.getWindow();
        double screenX = guiX;
        double screenY = guiY;
        if (window.getGuiScaledWidth() > 0 && window.getGuiScaledHeight() > 0) {
            screenX = guiX * window.getScreenWidth() / window.getGuiScaledWidth();
            screenY = guiY * window.getScreenHeight() / window.getGuiScaledHeight();
        }
        moveToScreen(minecraft, screenX, screenY);
    }

    /** 读接口在 AI 态始终读逻辑值，避免 vanilla 写字段到读数之间的短暂中心点泄漏。 */
    public static double[] positionForRead(Minecraft minecraft) {
        if (AiControl.isAi() && hasPosition) {
            return new double[]{x, y};
        }
        return new double[]{minecraft.mouseHandler.xpos(), minecraft.mouseHandler.ypos()};
    }

    private static void setPosition(double newX, double newY) {
        x = newX;
        y = newY;
        hasPosition = true;
    }

    private static void apply(Minecraft minecraft) {
        MouseHandler mouse = minecraft.mouseHandler;
        if (!(mouse instanceof MouseCursorTarget target)) {
            return;
        }
        Window window = minecraft.getWindow();
        double[] synced = MouseFocusRules.syncedPosition(
                AiControl.isAi(), hasPosition, x, y, mouse.xpos(), mouse.ypos(),
                window.getScreenWidth(), window.getScreenHeight());
        if (AiControl.isAi() && hasPosition) {
            x = synced[0];
            y = synced[1];
        }
        target.mcadb$setLogicalCursorPosition(synced[0], synced[1]);
    }

    private static void dispatchMouseMoved(Minecraft minecraft) {
        Screen screen = minecraft.screen;
        if (screen == null) {
            return;
        }
        Window window = minecraft.getWindow();
        double[] gui = MouseFocusRules.nativeToGui(
                x, y, window.getScreenWidth(), window.getScreenHeight(),
                window.getGuiScaledWidth(), window.getGuiScaledHeight());
        screen.mouseMoved(gui[0], gui[1]);
    }
}
