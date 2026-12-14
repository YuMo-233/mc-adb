package com.yumo233.mcadb.mixin;

import com.yumo233.mcadb.client.AiControl;
import com.yumo233.mcadb.client.MouseFocusRules;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.Slot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 缺陷 2：AI 接管状态下，人类把鼠标滑到背包里的物品上，物品描述（tooltip）照常弹出来。
 *
 * <p>为什么只能在这里拦：NeoForge 21.1.268 的 {@code ScreenEvent} 里
 * 没有 MouseMoved / hover 事件（Init / Render / BackgroundRendered /
 * MouseButtonPressed / Released / MouseDragged / MouseScrolled / KeyPressed /
 * KeyReleased / CharacterTyped / Opening / Closing 全列过），
 * {@code InputEvent} 里也没有，{@code net.neoforged.neoforge.client.event} 下
 * 也没有 RenderTooltip —— 悬停提示是 vanilla 在渲染阶段自己算出来的，
 * 事件面根本碰不到，只有 mixin 能拦。
 *
 * <p>两条注入都走同一个判断 {@link MouseFocusRules#shouldHideHover}：
 * <b>AI 态且不在注入期</b>才吞。HUMAN 态、以及 AI 自己注入期间的悬停照常显示
 * （AI 截图自检时要看得见自己的操作反馈）。
 *
 * <p>覆盖范围：所有继承 {@link AbstractContainerScreen} 的界面（玩家背包、
 * 箱子、工作台、创造模式物品栏……）的物品 tooltip 与槽位高亮。
 * 创造模式物品栏里还有两处<b>不经过</b>这个方法的提示——页签名字
 * （{@code checkTabHovering}）和垃圾桶槽位，它们直接调
 * {@code GuiGraphics.renderTooltip(Font, Component, int, int)}；
 * 那两处由 {@link GuiGraphicsTooltipMixin} 兜住。
 *
 * <p>仍然没覆盖的一类：控件自带的悬停提示（生存背包的配方书按钮之类），
 * 走 {@code Screen.renderWithTooltip} 的延迟 tooltip 通道，
 * 是所有界面共用的，报告里作为已知例外写明。
 */
@Mixin(AbstractContainerScreen.class)
public abstract class AbstractContainerScreenMixin {

    /**
     * 物品 tooltip（vanilla {@code protected void renderTooltip(GuiGraphics, int, int)}）。
     *
     * <p>方法体本身就只在「手上没抓着东西 + 悬停的槽位有物品」时才画，
     * 所以这里直接在最前面拦掉，代价是零。
     */
    @Inject(
            method = "renderTooltip(Lnet/minecraft/client/gui/GuiGraphics;II)V",
            at = @At("HEAD"),
            cancellable = true
    )
    private void mcadb$hideTooltipWhileAi(GuiGraphics guiGraphics, int x, int y, CallbackInfo ci) {
        if (MouseFocusRules.shouldHideHover(AiControl.isAi(), AiControl.isInjecting())) {
            ci.cancel();
        }
    }

    /**
     * 槽位悬停高亮（vanilla {@code protected void renderSlotHighlight(GuiGraphics, Slot, int, int, float)}）。
     *
     * <p>高亮本身没有 tooltip 那么刺眼，但它和 tooltip 是同一件事的两半：
     * 光标所在槽位被框出来 = 告诉人「这里能点」。AI 接管时一起吞掉，
     * 界面就彻底不响应人类的悬停了。
     *
     * <p>注意只拦这一个重载（渲染循环里每帧只调它一次），两个
     * {@code public static renderSlotHighlight(GuiGraphics,int,int,...)} 是纯绘制工具，
     * 别处（比如快速合成预览）也会用，不动它们。
     */
    @Inject(
            method = "renderSlotHighlight(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/world/inventory/Slot;IIF)V",
            at = @At("HEAD"),
            cancellable = true
    )
    private void mcadb$hideSlotHighlightWhileAi(GuiGraphics guiGraphics, Slot slot,
                                                    int mouseX, int mouseY, float partialTick, CallbackInfo ci) {
        if (MouseFocusRules.shouldHideHover(AiControl.isAi(), AiControl.isInjecting())) {
            ci.cancel();
        }
    }
}
