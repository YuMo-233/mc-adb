package com.yumo233.mcadb.mixin;

import com.yumo233.mcadb.client.WindowFocusSync;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 窗口焦点变化的入口：vanilla 的 {@code Minecraft.setWindowActive} 只记一个
 * boolean，从不主动释放抓取的指针。这里在 TAIL 接上
 * {@link WindowFocusSync}，让失焦立刻把光标还给系统、聚焦时按当前状态重新
 * 决定模式（MO-FOCUS-1 / MO-FOCUS-2）。
 */
@Mixin(Minecraft.class)
public class MinecraftFocusMixin {

    @Inject(method = "setWindowActive(Z)V", at = @At("TAIL"))
    private void mcadb$syncCursorModeOnFocus(boolean focused, CallbackInfo ci) {
        WindowFocusSync.onWindowFocusChanged((Minecraft) (Object) this, focused);
    }
}
