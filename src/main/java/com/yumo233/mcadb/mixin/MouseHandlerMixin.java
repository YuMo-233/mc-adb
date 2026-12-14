package com.yumo233.mcadb.mixin;

import com.mojang.blaze3d.platform.Window;
import com.yumo233.mcadb.client.AiControl;
import com.yumo233.mcadb.client.MouseCursorTarget;
import com.yumo233.mcadb.client.MouseFocusRules;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 鼠标回调入口的所有权闸门。
 *
 * <p>AI 且非注入期，onMove/onPress/onScroll 在入口整体取消：既不更新
 * {@code MouseHandler.xpos/ypos} 和 accumulatedDX/DY，也不会进入 Screen 或世界视角。
 * 真鼠标坐标在取消前记入独立旁路，只供接管按钮和悬停音效使用。
 *
 * <p>接口中「逻辑写字段」与「HUMAN 调试移动系统光标」是两条分开的方法，防止 AI
 * 移动误走 GLFW。AI 态即使误调 HUMAN 方法，也只写字段，不触碰系统光标。
 */
@Mixin(MouseHandler.class)
public class MouseHandlerMixin implements MouseCursorTarget {

    @Shadow
    @Final
    private Minecraft minecraft;

    @Shadow
    private double xpos;

    @Shadow
    private double ypos;

    @Unique
    private double mcadb$nativeX;

    @Unique
    private double mcadb$nativeY;

    @Unique
    private boolean mcadb$hasNativePosition;

    @Inject(method = "onMove", at = @At("HEAD"), cancellable = true)
    private void mcadb$cutHumanMove(long windowPointer, double movedX, double movedY, CallbackInfo ci) {
        mcadb$rememberNative(windowPointer, movedX, movedY);
        if (MouseFocusRules.shouldCutHumanMouse(AiControl.isAi(), AiControl.isInjecting())) {
            ci.cancel();
        }
    }

    @Inject(method = "onPress", at = @At("HEAD"), cancellable = true)
    private void mcadb$cutHumanPress(long windowPointer, int button, int action, int modifiers,
                                          CallbackInfo ci) {
        if (!MouseFocusRules.shouldCutHumanMouse(AiControl.isAi(), AiControl.isInjecting())) {
            return;
        }
        // 在 HEAD 取消会绕过 vanilla 末尾的 NeoForge InputEvent，因此接管按钮在这里显式处理。
        // 点击被按钮消费，仍取消原回调，不能顺带点到按钮下面的游戏控件。
        AiControl.onNativeMousePress(action);
        ci.cancel();
    }

    @Inject(method = "onScroll", at = @At("HEAD"), cancellable = true)
    private void mcadb$cutHumanScroll(long windowPointer, double horizontal, double vertical, CallbackInfo ci) {
        if (MouseFocusRules.shouldCutHumanMouse(AiControl.isAi(), AiControl.isInjecting())) {
            ci.cancel();
        }
    }

    @Unique
    @Override
    public void mcadb$setLogicalCursorPosition(double x, double y) {
        this.xpos = x;
        this.ypos = y;
    }

    @Unique
    @Override
    public void mcadb$setHumanCursorPosition(double x, double y) {
        this.xpos = x;
        this.ypos = y;
        Window window = this.minecraft.getWindow();
        if (window == null) {
            return;
        }
        mcadb$rememberNative(window.getWindow(), x, y);
        if (MouseFocusRules.shouldBlockSystemCursorMove(AiControl.isAi())) {
            return;
        }
        long handle = window.getWindow();
        if (handle != 0L) {
            GLFW.glfwSetCursorPos(handle, x, y);
        }
    }

    @Unique
    @Override
    public boolean mcadb$hasNativePosition() {
        return mcadb$hasNativePosition;
    }

    @Unique
    @Override
    public double mcadb$nativeX() {
        return mcadb$nativeX;
    }

    @Unique
    @Override
    public double mcadb$nativeY() {
        return mcadb$nativeY;
    }

    @Unique
    private void mcadb$rememberNative(long windowPointer, double x, double y) {
        Window window = this.minecraft.getWindow();
        if (window == null || windowPointer != window.getWindow()) {
            return;
        }
        mcadb$nativeX = x;
        mcadb$nativeY = y;
        mcadb$hasNativePosition = true;
    }
}
