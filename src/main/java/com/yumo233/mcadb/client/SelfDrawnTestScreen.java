package com.yumo233.mcadb.client;

import com.yumo233.mcadb.core.ScaffoldServer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Q6 用的「自绘界面替身」。
 *
 * <p><b>它是什么</b>：一个只画不认的原版 {@link Screen} 子类，<b>故意不实现</b>
 * {@code charTyped} / {@code mouseClicked}（既没重写、也没有子控件），所以脚手架原来那条
 * 「直接调界面对象」的路对它<b>完全无效</b>——{@code Screen#charTyped} 和
 * {@code Screen#mouseClicked} 都返回 {@code false}。它的输入<b>只</b>从界面事件层进来：
 * {@code ScreenEvent.CharacterTyped.Post} 和 {@code ScreenEvent.MouseButtonPressed.Post}，
 * 也就是 AUI 那类自绘面板的挂法。用它当替身，就能证明「与真人同路」的注入路径真的把
 * 文本和点击送到了自绘界面上。
 *
 * <p><b>怎么打开</b>：客户端指令 {@code /mcadbclient aui}，或
 * {@code POST /api/clientcommand {"command":"mcadbclient aui"}}。
 *
 * <p><b>看结果</b>：界面上会实时显示「已输入」和「按钮点击」计数，
 * {@code /api/screen/state} 的 {@code selfDrawn} 字段也会回报同样的值
 * （{@code open / typed / clicks}），日志里另有逐条的
 * 「自绘界面替身收到合成字符 / 合成点击」记录。
 *
 * <p>本类只是自测靶子，不参与任何正式功能。
 */
public final class SelfDrawnTestScreen extends Screen {

    /** 界面标题。 */
    public static final String TITLE_TEXT = "mcadb 自绘界面替身";
    /** 按钮在界面里的纵向范围（GUI 缩放坐标）。 */
    private static final int BUTTON_TOP = 90;
    private static final int BUTTON_HEIGHT = 24;
    private static final int BUTTON_HALF_WIDTH = 100;

    private static volatile SelfDrawnTestScreen current;
    private static boolean listenersRegistered;

    private final StringBuilder typed = new StringBuilder();
    private int clicks;

    public SelfDrawnTestScreen() {
        super(Component.literal(TITLE_TEXT));
        ensureListeners();
    }

    /** 当前打开着的那一个（没开就是 null）。 */
    public static SelfDrawnTestScreen active() {
        return current;
    }

    /**
     * 状态快照：{@code open / typed / clicks}。给 {@code /api/screen/state} 和日志用。
     * 关掉以后 {@code typed / clicks} 归零（只反映当前这次）。
     */
    public static Map<String, Object> snapshot() {
        SelfDrawnTestScreen screen = current;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("open", screen != null);
        out.put("typed", screen == null ? "" : screen.typed.toString());
        out.put("clicks", screen == null ? 0 : screen.clicks);
        return out;
    }

    // ------------------------------------------------------------------
    // 输入只走事件层（这就是「自绘界面」的关键）
    // ------------------------------------------------------------------

    private static void ensureListeners() {
        if (listenersRegistered) {
            return;
        }
        listenersRegistered = true;
        NeoForge.EVENT_BUS.addListener(SelfDrawnTestScreen::onCharacterTyped);
        NeoForge.EVENT_BUS.addListener(SelfDrawnTestScreen::onMousePressed);
    }

    private static void onCharacterTyped(ScreenEvent.CharacterTyped.Post event) {
        SelfDrawnTestScreen screen = current;
        if (screen == null || event.getScreen() != screen) {
            return;
        }
        char character = event.getCodePoint();
        screen.typed.append(character);
        ScaffoldServer.LOGGER.info("[mc-adb] 自绘界面替身收到合成字符 '{}'（事件层），当前文本：{}",
                character, screen.typed);
    }

    private static void onMousePressed(ScreenEvent.MouseButtonPressed.Post event) {
        SelfDrawnTestScreen screen = current;
        if (screen == null || event.getScreen() != screen) {
            return;
        }
        if (event.getButton() != KeyCodes.MOUSE_LEFT) {
            return;
        }
        if (!screen.hitsButton(event.getMouseX(), event.getMouseY())) {
            return;
        }
        screen.clicks++;
        ScaffoldServer.LOGGER.info("[mc-adb] 自绘界面替身收到合成点击 ({}, {})（事件层），按钮累计 {} 次",
                Math.round(event.getMouseX()), Math.round(event.getMouseY()), screen.clicks);
    }

    private boolean hitsButton(double guiX, double guiY) {
        int left = this.width / 2 - BUTTON_HALF_WIDTH;
        int right = this.width / 2 + BUTTON_HALF_WIDTH;
        return guiX >= left && guiX <= right && guiY >= BUTTON_TOP && guiY <= BUTTON_TOP + BUTTON_HEIGHT;
    }

    // ------------------------------------------------------------------
    // 生命周期与绘制
    // ------------------------------------------------------------------

    @Override
    protected void init() {
        super.init();
        current = this;
    }

    @Override
    public void removed() {
        if (current == this) {
            current = null;
        }
        super.removed();
    }

    /** 单人游戏里开着它不暂停世界，方便边跑边注入。 */
    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        super.render(guiGraphics, mouseX, mouseY, partialTick);
        guiGraphics.fill(0, 0, this.width, this.height, 0xC0101010);
        guiGraphics.drawCenteredString(this.font, TITLE_TEXT, this.width / 2, 30, 0xFFFFFF);
        guiGraphics.drawCenteredString(this.font, "已输入：" + this.typed, this.width / 2, 56, 0xA0FFA0);
        int left = this.width / 2 - BUTTON_HALF_WIDTH;
        int right = this.width / 2 + BUTTON_HALF_WIDTH;
        boolean hovered = mouseX >= left && mouseX <= right && mouseY >= BUTTON_TOP && mouseY <= BUTTON_TOP + BUTTON_HEIGHT;
        guiGraphics.fill(left, BUTTON_TOP, right, BUTTON_TOP + BUTTON_HEIGHT, hovered ? 0xFF4A6FA5 : 0xFF2B3A4F);
        guiGraphics.drawCenteredString(this.font, "合成点击按钮", this.width / 2, BUTTON_TOP + 8, 0xFFFFFF);
        guiGraphics.drawCenteredString(this.font, "按钮点击次数：" + this.clicks, this.width / 2, BUTTON_TOP + BUTTON_HEIGHT + 8,
                0xFFD060);
    }
}
