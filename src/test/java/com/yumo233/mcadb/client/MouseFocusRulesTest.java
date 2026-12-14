package com.yumo233.mcadb.client;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MO3：鼠标所有权四条纯逻辑的无头单测。
 *
 * <p>被测的 {@link MouseFocusRules} 不 import 任何 {@code net.minecraft} 类型，
 * 纯 JVM 即可运行；客户端 mixin 只执行判定，不在这里启动游戏。
 */
class MouseFocusRulesTest {

    private static final double EPSILON = 0.0001;

    // ------------------------------------------------------------------
    // 1. 断流开关：ai / injecting 四种组合
    // ------------------------------------------------------------------

    @Test
    @DisplayName("AI 且非注入期：人类鼠标在回调入口整体断流")
    void cutsHumanMouseWhenAiAndNotInjecting() {
        assertTrue(MouseFocusRules.shouldCutHumanMouse(true, false));
    }

    @Test
    @DisplayName("AI 注入期不断流：AI 自己的输入必须能进来")
    void keepsMouseWhileAiInjects() {
        assertFalse(MouseFocusRules.shouldCutHumanMouse(true, true));
    }

    @Test
    @DisplayName("HUMAN 态两种注入组合都放行")
    void keepsMouseForHuman() {
        assertFalse(MouseFocusRules.shouldCutHumanMouse(false, false));
        assertFalse(MouseFocusRules.shouldCutHumanMouse(false, true));
    }

    @Test
    @DisplayName("渲染兜底与断流同语义：AI 非注入期才藏悬停")
    void hidesHoverOnlyWhenAiAndNotInjecting() {
        assertTrue(MouseFocusRules.shouldHideHover(true, false));
        assertFalse(MouseFocusRules.shouldHideHover(true, true));
        assertFalse(MouseFocusRules.shouldHideHover(false, false));
        assertFalse(MouseFocusRules.shouldHideHover(false, true));
    }

    // ------------------------------------------------------------------
    // 2. 逻辑光标同步判定
    // ------------------------------------------------------------------

    @Test
    @DisplayName("AI 态：逻辑光标覆盖 MouseHandler 当前值")
    void logicalCursorWinsInAi() {
        assertTrue(MouseFocusRules.shouldSyncLogicalCursor(true));
        assertArrayEquals(new double[]{300.0, 240.0},
                MouseFocusRules.syncedPosition(true, true, 300.0, 240.0, 640.0, 360.0, 1280, 720),
                EPSILON);
    }

    @Test
    @DisplayName("HUMAN 态：逻辑光标失效，当前值原样保留")
    void logicalCursorIgnoredForHuman() {
        assertFalse(MouseFocusRules.shouldSyncLogicalCursor(false));
        assertArrayEquals(new double[]{640.0, 360.0},
                MouseFocusRules.syncedPosition(false, true, 300.0, 240.0, 640.0, 360.0, 1280, 720),
                EPSILON);
    }

    @Test
    @DisplayName("AI 态还没有逻辑位置：不凭空造中心，保留当前值")
    void fallsBackToCurrentWithoutLogicalPosition() {
        assertArrayEquals(new double[]{111.0, 222.0},
                MouseFocusRules.syncedPosition(true, false, 300.0, 240.0, 111.0, 222.0, 1280, 720),
                EPSILON);
    }

    @Test
    @DisplayName("逻辑坐标越界夹到窗口边，不甩回正中")
    void clampsLogicalToWindowEdges() {
        assertArrayEquals(new double[]{1279.0, 300.0},
                MouseFocusRules.syncedPosition(true, true, 2000.0, 300.0, 0.0, 0.0, 1280, 720),
                EPSILON);
        assertArrayEquals(new double[]{300.0, 719.0},
                MouseFocusRules.syncedPosition(true, true, 300.0, 900.0, 0.0, 0.0, 1280, 720),
                EPSILON);
        assertArrayEquals(new double[]{0.0, 0.0},
                MouseFocusRules.syncedPosition(true, true, -8.0, -9.0, 640.0, 360.0, 1280, 720),
                EPSILON);
    }

    @Test
    @DisplayName("非有限逻辑坐标退回当前值；窗口单边没尺寸时只归零该边")
    void handlesNonFiniteAndZeroSizedWindow() {
        assertArrayEquals(new double[]{640.0, 360.0},
                MouseFocusRules.syncedPosition(true, true, Double.NaN, 240.0, 640.0, 360.0, 1280, 720),
                EPSILON);
        assertArrayEquals(new double[]{640.0, 360.0},
                MouseFocusRules.syncedPosition(true, true, 300.0, Double.POSITIVE_INFINITY,
                        640.0, 360.0, 1280, 720),
                EPSILON);
        assertArrayEquals(new double[]{0.0, 240.0},
                MouseFocusRules.syncedPosition(true, true, 300.0, 240.0, 640.0, 360.0, 0, 720),
                EPSILON);
        assertArrayEquals(new double[]{300.0, 0.0},
                MouseFocusRules.syncedPosition(true, true, 300.0, 240.0, 640.0, 360.0, 1280, 0),
                EPSILON);
        assertArrayEquals(new double[]{0.0, 0.0},
                MouseFocusRules.syncedPosition(true, true, 300.0, 240.0, 640.0, 360.0, 0, 0),
                EPSILON);
    }

    // ------------------------------------------------------------------
    // 3. 系统光标拦截判定
    // ------------------------------------------------------------------

    @Test
    @DisplayName("AI 态任何后台/注入组合都禁止 glfwSetCursorPos")
    void blocksSystemCursorMoveWheneverAi() {
        assertTrue(MouseFocusRules.shouldBlockSystemCursorMove(true));
    }

    @Test
    @DisplayName("HUMAN 态系统光标照常移动")
    void allowsSystemCursorMoveForHuman() {
        assertFalse(MouseFocusRules.shouldBlockSystemCursorMove(false));
    }

    @Test
    @DisplayName("AI 态拦下世界内 GRABBED，cursor mode 一律压成自由 NORMAL")
    void aiNeverCapturesSystemCursor() {
        // 0x34003 = GLFW_CURSOR_DISABLED（vanilla 世界内抓鼠标，会捕获系统光标）
        assertEquals(MouseFocusRules.GLFW_CURSOR_NORMAL,
                MouseFocusRules.cursorModeForAi(true, 0x34003));
        // 界面里的 NORMAL 请求也保持 NORMAL
        assertEquals(MouseFocusRules.GLFW_CURSOR_NORMAL,
                MouseFocusRules.cursorModeForAi(true, 0x34001));
        assertEquals(0x34003, MouseFocusRules.cursorModeForAi(false, 0x34003));
        assertEquals(0x34001, MouseFocusRules.cursorModeForAi(false, 0x34001));
    }

    // ------------------------------------------------------------------
    // 3b. 焦点 × 所有权决定 cursor mode（MO-FOCUS-1 / MO-FOCUS-2）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("唯一放行捕获的组合：聚焦 + 人类 + 世界里 + 无界面")
    void onlyFocusedHumanInWorldWithoutScreenMayCapture() {
        assertTrue(MouseFocusRules.mayCaptureSystemCursor(false, true, true, true));

        assertFalse(MouseFocusRules.mayCaptureSystemCursor(true, true, true, true),
                "AI 态前台世界里也不能捕获系统光标");
        assertFalse(MouseFocusRules.mayCaptureSystemCursor(false, false, true, true),
                "后台/最小化的人类态不能捕获");
        assertFalse(MouseFocusRules.mayCaptureSystemCursor(false, true, false, true),
                "主菜单不能捕获");
        assertFalse(MouseFocusRules.mayCaptureSystemCursor(false, true, true, false),
                "开着界面（背包/聊天/标题）不能捕获");
    }

    @Test
    @DisplayName("cursorModeForState：放行组合透传，其余全压 NORMAL")
    void cursorModeFollowsFocusAndOwnership() {
        int disabled = MouseFocusRules.GLFW_CURSOR_DISABLED;
        int normal = MouseFocusRules.GLFW_CURSOR_NORMAL;

        assertEquals(disabled,
                MouseFocusRules.cursorModeForState(false, true, true, true, disabled),
                "聚焦人类世界内：vanilla 抓取原样透传");

        assertEquals(normal,
                MouseFocusRules.cursorModeForState(true, true, true, true, disabled),
                "AI 前台世界里：压成 NORMAL");
        assertEquals(normal,
                MouseFocusRules.cursorModeForState(false, false, true, true, disabled),
                "人类后台世界里：压成 NORMAL（MO-FOCUS-1）");
        assertEquals(normal,
                MouseFocusRules.cursorModeForState(false, true, true, false, disabled),
                "人类前台开着背包：压成 NORMAL");
        assertEquals(normal,
                MouseFocusRules.cursorModeForState(false, true, false, true, disabled),
                "人类前台主菜单：压成 NORMAL");
    }

    @Test
    @DisplayName("重新聚焦只给「人类 + 世界里 + 无界面」抓回，并修复后台陈旧字段")
    void regrabOnlyHumanInWorldWithoutScreen() {
        int normal = MouseFocusRules.GLFW_CURSOR_NORMAL;
        int disabled = MouseFocusRules.GLFW_CURSOR_DISABLED;

        assertTrue(MouseFocusRules.shouldRegrabOnFocusGained(false, true, true, false, normal));
        assertTrue(MouseFocusRules.shouldRegrabOnFocusGained(false, true, true, true, normal),
                "后台启动陈旧字段：mouseGrabbed=true 但系统其实 NORMAL，必须重抓");
        assertFalse(MouseFocusRules.shouldRegrabOnFocusGained(false, true, true, true, disabled),
                "字段与系统都已在抓取：不重复抓");

        assertFalse(MouseFocusRules.shouldRegrabOnFocusGained(true, true, true, false, normal),
                "AI 态重新聚焦不抓系统光标");
        assertFalse(MouseFocusRules.shouldRegrabOnFocusGained(false, false, true, false, normal),
                "主菜单重新聚焦不抓");
        assertFalse(MouseFocusRules.shouldRegrabOnFocusGained(false, true, false, false, normal),
                "界面打开中重新聚焦不抓");
    }

    // ------------------------------------------------------------------
    // 4. 接管按钮旁路 hitTest
    // ------------------------------------------------------------------

    @Test
    @DisplayName("旁路坐标按 GUI 缩放换算")
    void convertsNativeToGui() {
        assertArrayEquals(new double[]{160.0, 16.0},
                MouseFocusRules.nativeToGui(640.0, 64.0, 1280, 720, 320, 180),
                EPSILON);
        // 尺寸未知时原样返回，不除零、不放大
        assertArrayEquals(new double[]{640.0, 64.0},
                MouseFocusRules.nativeToGui(640.0, 64.0, 0, 720, 320, 180),
                EPSILON);
    }

    @Test
    @DisplayName("旁路坐标命中接管按钮中心；别处不命中")
    void takeoverHitTestUsesNativePosition() {
        // 1280x720 窗口、320x180 GUI：按钮中心 GUI(160,16) = 物理(640,64)
        assertTrue(MouseFocusRules.takeoverHitTest(640.0, 64.0, 1280, 720, 320, 180));
        assertFalse(MouseFocusRules.takeoverHitTest(100.0, 100.0, 1280, 720, 320, 180));
        // 同一个物理点，窗口缩放不同也必须按缩放重新判定
        assertFalse(MouseFocusRules.takeoverHitTest(640.0, 64.0, 1280, 720, 640, 360));
    }

    @Test
    @DisplayName("接管按钮矩形与 TakeoverOverlay 的绘制常量一致")
    void takeoverButtonBoundsMatchOverlay() {
        int guiWidth = 320;
        double centerX = (guiWidth - TakeoverOverlay.WIDTH) / 2.0 + TakeoverOverlay.WIDTH / 2.0;
        double centerY = TakeoverOverlay.TOP_MARGIN + TakeoverOverlay.HEIGHT / 2.0;
        assertTrue(MouseFocusRules.isInsideTakeoverButton(centerX, centerY, guiWidth));
        assertFalse(MouseFocusRules.isInsideTakeoverButton(centerX, centerY + TakeoverOverlay.HEIGHT, guiWidth));
    }

    // ------------------------------------------------------------------
    // 既有 API 的整数坐标夹取
    // ------------------------------------------------------------------

    @Test
    @DisplayName("move 坐标夹进窗口范围")
    void clampsMoveInsideWindow() {
        assertEquals(300, MouseFocusRules.clampToWindow(300, 1280));
        assertEquals(0, MouseFocusRules.clampToWindow(-10, 1280));
        // 右下角最后一像素是 width-1
        assertEquals(1279, MouseFocusRules.clampToWindow(1280, 1280));
        assertEquals(1279, MouseFocusRules.clampToWindow(9999, 1280));
        // 窗口尺寸未知（0）时不炸
        assertEquals(0, MouseFocusRules.clampToWindow(300, 0));
    }
}
