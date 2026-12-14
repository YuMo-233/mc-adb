package com.yumo233.mcadb.mixin;

import com.yumo233.mcadb.client.AiControl;
import com.yumo233.mcadb.client.MouseFocusRules;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 缺陷 2 的补漏：容器界面里还有几处 tooltip 不经过
 * {@link AbstractContainerScreen#renderTooltip(GuiGraphics, int, int)}，
 * 而是自己直接调 {@code GuiGraphics.renderTooltip(Font, Component, int, int)}。
 *
 * <p>目前核实过的两处都在创造模式物品栏里：
 * <ul>
 *   <li>页签名字 —— {@code CreativeModeInventoryScreen#checkTabHovering}
 *       里 {@code guiGraphics.renderTooltip(this.font, creativeModeTab.getDisplayName(), mouseX, mouseY)}；</li>
 *   <li>垃圾桶槽位 —— {@code CreativeModeInventoryScreen#render} 里
 *       {@code guiGraphics.renderTooltip(this.font, TRASH_SLOT_TOOLTIP, mouseX, mouseY)}，
 *       只在「选中物品栏页签 + 悬停销毁槽」时出现。</li>
 * </ul>
 * 两处都落到同一个重载 {@code renderTooltip(Font, Component, int, int)} 上，
 * 所以在这里一次性拦掉，不用再为创造模式界面单独开一个 mixin。
 *
 * <p>为什么加 {@code screen instanceof AbstractContainerScreen} 的限制：
 * 这个重载别的界面（聊天栏、暂停菜单、HUD 提示……）也在用，AI 接管只跟
 * 容器界面有关，别的界面一律不碰。
 *
 * <p>还有一类没覆盖：控件自带的悬停提示（比如生存背包右上角「配方书」按钮）
 * 走的是 {@code Screen.renderWithTooltip} 里延迟渲染的 tooltip 队列，
 * 那是所有界面共用的通道，拦它等于拦全游戏所有控件的提示——代价和风险都
 * 超出本单范围，报告里作为已知例外写明了。
 */
@Mixin(GuiGraphics.class)
public abstract class GuiGraphicsTooltipMixin {

    @Inject(
            method = "renderTooltip(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;II)V",
            at = @At("HEAD"),
            cancellable = true
    )
    private void mcadb$hideContainerTooltipWhileAi(Font font, Component text,
                                                       int mouseX, int mouseY, CallbackInfo ci) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || !(minecraft.screen instanceof AbstractContainerScreen)) {
            return;
        }
        if (MouseFocusRules.shouldHideHover(AiControl.isAi(), AiControl.isInjecting())) {
            ci.cancel();
        }
    }
}