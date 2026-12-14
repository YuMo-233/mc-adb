package com.yumo233.mcadb.mixin;

import com.yumo233.mcadb.client.AutoConfirm;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 无值守客户端护栏 C8：自动按掉<b>首次启动的辅助功能引导</b>。
 *
 * <p>目标类：{@code net.minecraft.client.gui.screens.AccessibilityOnboardingScreen}（1.21.1 官方映射）。
 *
 * <p>它什么时候出现：{@code Minecraft#buildInitialScreens} 里
 * {@code if (this.options.onboardAccessibility) { ... new AccessibilityOnboardingScreen(...) }}，
 * 也就是 {@code options.txt} 里 {@code onboardAccessibility} 为 true 或整个键缺失时，
 * 它排在主菜单<b>前面</b>。不点 Continue 就一直挡着，无人值守的客户端等于死在门口。
 *
 * <p>为什么点「Continue」就一劳永逸：那个按钮的回调是 {@code this.onClose()}
 * → {@code close(true, onClose)} → {@code options.onboardingAccessibilityFinished()}，
 * 后者把 {@code options.onboardAccessibility} 置 false 并写进 {@code options.txt}，
 * 然后才切到主菜单。所以自动按一次 = 人手点一次，第二次启动不再出现。
 *
 * <p>真正的按键逻辑在 {@link AutoConfirm} 里（只点一次 / 渲染线程 / 不抢焦点 / 开关）。
 */
@Mixin(AccessibilityOnboardingScreen.class)
public abstract class AccessibilityOnboardingScreenMixin {

    /** 同一个界面实例只自动按一次（init 会因为窗口缩放被反复调用）。 */
    @Unique
    private boolean mcadb$autoDismissed;

    @Inject(method = "init", at = @At("TAIL"))
    private void mcadb$autoDismissOnboarding(CallbackInfo ci) {
        if (this.mcadb$autoDismissed) {
            return;
        }
        this.mcadb$autoDismissed = AutoConfirm.accessibilityOnboarding((AccessibilityOnboardingScreen) (Object) this);
    }
}
