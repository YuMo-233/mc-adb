package com.yumo233.mcadb.mixin;

import com.yumo233.mcadb.client.AutoConfirm;
import com.yumo233.mcadb.config.ScaffoldConfig;
import net.minecraft.client.gui.screens.worldselection.ConfirmExperimentalFeaturesScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 启动护栏 B 的第二半：<b>新建世界</b>时启用了实验性数据包/维度的确认框。
 *
 * <p>目标类：{@code net.minecraft.client.gui.screens.worldselection.ConfirmExperimentalFeaturesScreen}
 * （工单点名的那一个）。它只在 {@code CreateWorldScreen} 里被 {@code new} 出来一次，
 * 标题 {@code selectWorld.experimental.title}，按钮 {@code gui.proceed} → {@code callback.accept(true)}。
 *
 * <p>和 {@link BackupConfirmScreenMixin} 共用 {@link AutoConfirm#pressButtonOnce}：
 * 只点一次、渲染线程、推迟一帧、界面被换掉就让位。开关同样是
 * {@code client.autoConfirmExperimentalWorld}。
 */
@Mixin(ConfirmExperimentalFeaturesScreen.class)
public abstract class ConfirmExperimentalFeaturesScreenMixin {

    @Unique
    private boolean mcadb$autoConfirmed;

    @Inject(method = "init", at = @At("TAIL"))
    private void mcadb$autoConfirmExperimentalFeatures(CallbackInfo ci) {
        if (this.mcadb$autoConfirmed) {
            return;
        }
        this.mcadb$autoConfirmed = AutoConfirm.pressButtonOnce(
                (ConfirmExperimentalFeaturesScreen) (Object) this,
                "selectWorld.experimental.title",
                "gui.proceed",
                "新建世界的实验性特性确认框",
                "client.autoConfirmExperimentalWorld",
                ScaffoldConfig.snapshot().clientAutoConfirmExperimentalWorld());
    }
}