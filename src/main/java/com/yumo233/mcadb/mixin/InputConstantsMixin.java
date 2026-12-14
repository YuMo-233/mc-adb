package com.yumo233.mcadb.mixin;

import com.mojang.blaze3d.platform.InputConstants;
import com.yumo233.mcadb.client.AiControl;
import com.yumo233.mcadb.client.MouseFocusRules;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 系统光标零触碰的单点闸门。
 *
 * <p>vanilla 的 {@code InputConstants.grabOrReleaseMouse} 会先把光标摆到
 * {@code glfwSetCursorPos(x, y)} 再切 cursor mode；grab/release 两条路（开关界面、
 * 最小化恢复、原版正常流转）都会被它拽一次系统光标。这里按
 * {@link MouseFocusRules#cursorModeForState} 重新决定模式：
 *
 * <ul>
 *   <li>AI 态：任何路径都不摆系统光标，mode 一律不捕获；</li>
 *   <li>窗口失焦（后台/最小化）：不摆系统光标，mode 压成 NORMAL，禁止后台窗口
 *       继续持有 DISABLED 把系统光标锁进游戏；</li>
 *   <li>只有「聚焦 + HUMAN + 在世界里 + 无 Screen」放行 vanilla 原样执行
 *       （世界内抓取的 DISABLED 与摆回中心都保留）。</li>
 * </ul>
 *
 * <p>光标模式的判定只有一个入口；焦点变化时刻的另一处写入在
 * {@link com.yumo233.mcadb.client.WindowFocusSync}，同样走这套判定。
 */
@Mixin(InputConstants.class)
public class InputConstantsMixin {

    @Inject(method = "grabOrReleaseMouse", at = @At("HEAD"), cancellable = true)
    private static void mcadb$skipSystemCursorWarp(long window, int cursorValue, double xPos, double yPos,
                                                        CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        boolean ai = AiControl.isAi();
        // 不能只信 Minecraft.isWindowActive()：构造函数一开始无条件写 true，
        // 后台首次启动时这个标志可能还没来得及收到 GLFW 的失焦回调。
        // 以操作系统对这个窗口句柄的实时焦点为准，才挡得住后台启动抓取。
        boolean focused = mc != null && window != 0L
                && GLFW.glfwGetWindowAttrib(window, GLFW.GLFW_FOCUSED) == GLFW.GLFW_TRUE;
        boolean inWorld = mc != null && mc.level != null;
        boolean noScreen = mc != null && mc.screen == null && mc.getOverlay() == null;
        int mode = MouseFocusRules.cursorModeForState(ai, focused, inWorld, noScreen, cursorValue);
        if (!ai && focused && mode == cursorValue) {
            // 聚焦人类的正常流转（世界内抓取、关界面释放）原样执行：
            // 保留 vanilla 把系统光标摆回中心的行为。
            return;
        }
        // AI 或后台/非法请求：位置零触碰，只下发重新决定后的 mode。
        // AI 世界内请求的 GLFW_CURSOR_DISABLED 会捕获系统光标，不能原样下发。
        GLFW.glfwSetInputMode(window, GLFW.GLFW_CURSOR, mode);
        ci.cancel();
    }
}
