package com.yumo233.mcadb.mixin;

import com.yumo233.mcadb.client.AutoConfirm;
import net.minecraft.client.gui.screens.BackupConfirmScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 启动护栏 B：自动确认<b>打开已有沙盘世界</b>时弹的那个框。
 *
 * <p>目标类：{@code net.minecraft.client.gui.screens.BackupConfirmScreen}
 * （注意包是 {@code client.gui.screens}，<b>不在</b> {@code worldselection} 下面）。
 *
 * <p>为什么是它而不是工单点名的 {@code ConfirmExperimentalFeaturesScreen}：
 * 那个类只用于<b>新建世界</b>（{@code CreateWorldScreen} 里唯一一处 {@code new}），
 * 而「打开一个早已存在的沙盘存档」走的是 {@code WorldOpenFlows#openWorldCheckWorldStemCompatibility}：
 * {@code flag = worldGenOptions().isOldCustomizedWorld()}、{@code flag1 = worldGenSettingsLifecycle() != Lifecycle.stable()}，
 * 含 {@code worldbox:sandbox} 的存档两者都不 stable → {@code askForBackup(...)} →
 * {@code new BackupConfirmScreen(cancel, proceed, 标题, 描述, false)}。标题是
 * {@code selectWorld.backupQuestion.experimental}（「Worlds using Experimental Settings are not supported」，
 * 就是主人截到的那一句），按钮 {@code selectWorld.backupJoinSkipButton}（「I know what I'm doing!」）→
 * {@code onProceed.proceed(false, eraseCache)}，NeoForge 的回调里再把
 * {@code PrimaryLevelData#withConfirmedWarning(true)} 写回去。
 *
 * <p>所以这里只需要：界面 init 完（按钮都建好了）之后，按标题认人、按一次「跳过备份」。
 * 真正的按键逻辑在 {@link AutoConfirm#pressButtonOnce}，那里管「只点一次 / 渲染线程 / 不抢焦点 / 开关」。
 */
@Mixin(BackupConfirmScreen.class)
public abstract class BackupConfirmScreenMixin {

    /** 同一个界面实例只自动按一次（init 会因为窗口缩放被反复调用）。 */
    @Unique
    private boolean mcadb$autoConfirmed;

    @Inject(method = "init", at = @At("TAIL"))
    private void mcadb$autoConfirmExperimentalWorld(CallbackInfo ci) {
        if (this.mcadb$autoConfirmed) {
            return;
        }
        this.mcadb$autoConfirmed = AutoConfirm.experimentalWorldConfirm((BackupConfirmScreen) (Object) this);
    }
}