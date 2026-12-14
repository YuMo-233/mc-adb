package com.yumo233.mcadb.client;

import com.yumo233.mcadb.core.ScaffoldServer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.neoforged.neoforge.client.ClientHooks;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;

/**
 * 「与真人同路」的注入路径（缺陷 3）。
 *
 * <p>骨架原来的注入是<b>直接调界面对象</b>：{@code Screen#mouseClicked}、
 * {@code #mouseReleased}、{@code #charTyped}。原版界面没问题，但自绘界面
 * （AUI 那类页面元素）根本不挂在这几个方法上——它们的输入监听在<b>界面事件层</b>
 * （{@code ScreenEvent.CharacterTyped} / {@code ScreenEvent.MouseButtonPressed}），
 * 所以直接调对象等于没点、文字也进不去（输入框一直显示占位文本）。
 *
 * <p>真人敲键盘时走的路线是：
 * <pre>
 * GLFW 回调 → KeyboardHandler#charTyped → ScreenEvent.CharacterTyped.Pre
 *            → Screen#charTyped → ScreenEvent.CharacterTyped.Post
 * GLFW 回调 → MouseHandler#onPress   → InputEvent.MouseButton.Pre
 *            → ScreenEvent.MouseButtonPressed.Pre → Screen#mouseClicked
 *            → ScreenEvent.MouseButtonPressed.Post
 * </pre>
 * 这里把这条路线原样复刻一遍，只把起点从 GLFW 换成本类的方法。于是挂在事件层上的
 * 界面（自绘界面、别的模组的界面）就收到了「和真人一样」的事件流。
 *
 * <p><b>只读不猜</b>：返回值是「这次输入有没有被吃掉」。调用方只在「直接调界面对象
 * 完全没反应」之后才走这条路；这条路的返回值只用于报告，不会再把事件倒回给对象方法。
 *
 * <p><b>线程约定</b>：所有方法都必须在<b>渲染线程</b>上调用（调用方用
 * {@link ClientThread#callOnClient} 跳过来）。
 *
 * <p><b>与 AI 拦截器的关系</b>：{@code AiControl} 在 AI 态会取消各路 {@code .Pre} 事件，
 * 但它对「正在注入」（{@link AiControl#isInjecting()}）一律放行，所以这里不会被自己人吃掉。
 */
final class HumanPathInjector {

    /** GLFW_PRESS / GLFW_RELEASE。 */
    private static final int GLFW_PRESS = 1;
    private static final int GLFW_RELEASE = 0;

    /** 真人敲字时附带的修饰键，注入一律用 0（无 Shift/Ctrl/Alt）。 */
    private static final int NO_MODIFIERS = 0;

    private HumanPathInjector() {
    }

    /** 当前能不能走这条路：有界面、且没有覆盖层（和原版 {@code MouseHandler#onPress} 的判据一致）。 */
    static boolean applicable() {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft.screen != null && minecraft.getOverlay() == null;
    }

    // ------------------------------------------------------------------
    // 点击：InputEvent.MouseButton.Pre → ScreenEvent.MouseButtonPressed.Pre
    //      → Screen#mouseClicked → .Post
    // ------------------------------------------------------------------

    /**
     * 鼠标按下（坐标是 GUI 缩放后的界面坐标）。
     *
     * @return 有没有被吃掉（事件被取消、或 {@code Screen#mouseClicked} 返回 true）
     */
    static boolean press(double guiX, double guiY, int button) {
        Minecraft minecraft = Minecraft.getInstance();
        Screen screen = minecraft.screen;
        if (screen == null || minecraft.getOverlay() != null) {
            return false;
        }
        if (NeoForge.EVENT_BUS.post(new InputEvent.MouseButton.Pre(button, GLFW_PRESS, NO_MODIFIERS)).isCanceled()) {
            // 被别的模组（或 AI 拦截器）取消了：这次点击作废，别自作主张往下走
            ScaffoldServer.LOGGER.debug("[mc-adb] 合成点击被 InputEvent.MouseButton.Pre 取消，不派发到界面");
            return true;
        }
        boolean[] handled = new boolean[1];
        Screen.wrapScreenError(() -> {
            handled[0] = ClientHooks.onScreenMouseClickedPre(screen, guiX, guiY, button);
            if (!handled[0]) {
                handled[0] = screen.mouseClicked(guiX, guiY, button);
                handled[0] = ClientHooks.onScreenMouseClickedPost(screen, guiX, guiY, button, handled[0]);
            }
        }, "mouseClicked event handler", screen.getClass().getCanonicalName());
        NeoForge.EVENT_BUS.post(new InputEvent.MouseButton.Post(button, GLFW_PRESS, NO_MODIFIERS));
        return handled[0];
    }

    /**
     * 鼠标抬起，路线同上（{@code MouseButtonReleased} 那一路）。
     *
     * @return 有没有被吃掉
     */
    static boolean release(double guiX, double guiY, int button) {
        Minecraft minecraft = Minecraft.getInstance();
        Screen screen = minecraft.screen;
        if (screen == null || minecraft.getOverlay() != null) {
            return false;
        }
        if (NeoForge.EVENT_BUS.post(new InputEvent.MouseButton.Pre(button, GLFW_RELEASE, NO_MODIFIERS)).isCanceled()) {
            ScaffoldServer.LOGGER.debug("[mc-adb] 合成抬起被 InputEvent.MouseButton.Pre 取消，不派发到界面");
            return true;
        }
        boolean[] handled = new boolean[1];
        Screen.wrapScreenError(() -> {
            handled[0] = ClientHooks.onScreenMouseReleasedPre(screen, guiX, guiY, button);
            if (!handled[0]) {
                handled[0] = screen.mouseReleased(guiX, guiY, button);
                handled[0] = ClientHooks.onScreenMouseReleasedPost(screen, guiX, guiY, button, handled[0]);
            }
        }, "mouseReleased event handler", screen.getClass().getCanonicalName());
        NeoForge.EVENT_BUS.post(new InputEvent.MouseButton.Post(button, GLFW_RELEASE, NO_MODIFIERS));
        return handled[0];
    }

    // ------------------------------------------------------------------
    // 文本：ScreenEvent.CharacterTyped.Pre → Screen#charTyped → .Post
    // ------------------------------------------------------------------

    /**
     * 打一个字符，路线和 {@code KeyboardHandler#charTyped} 一致（不含聊天栏开关）。
     *
     * @return 有没有被吃掉（事件被取消，或 {@code Screen#charTyped} 返回 true）
     */
    static boolean character(char character) {
        Minecraft minecraft = Minecraft.getInstance();
        Screen screen = minecraft.screen;
        if (screen == null || minecraft.getOverlay() != null) {
            return false;
        }
        boolean[] handled = new boolean[1];
        Screen.wrapScreenError(() -> {
            if (ClientHooks.onScreenCharTypedPre(screen, character, NO_MODIFIERS)) {
                // 界面事件层吃掉了（自绘界面就在这一步收字符）
                handled[0] = true;
                return;
            }
            if (screen.charTyped(character, NO_MODIFIERS)) {
                handled[0] = true;
                return;
            }
            ClientHooks.onScreenCharTypedPost(screen, character, NO_MODIFIERS);
        }, "charTyped event handler", screen.getClass().getCanonicalName());
        return handled[0];
    }

    /**
     * 打一段文本，返回<b>派发出去的字符数</b>。
     * <p>{@code ScreenEvent.CharacterTyped.Post} 没有「有没有被吃掉」的返回值，所以这里只能数派发次数；
     * 真正进没进输入框要看界面自己的读数（自绘界面替身走 {@code /api/screen/state} 的 {@code selfDrawn.typed}）。
     * <p>按 Unicode 码点切分再逐 char 派发，和处理输入法的原版路径相同
     * （BMP 外字符会被拆成代理对，两个 char 一起发）。
     */
    static int typeText(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int dispatched = 0;
        for (int index = 0; index < text.length(); ) {
            int codePoint = text.codePointAt(index);
            index += Character.charCount(codePoint);
            for (char character : Character.toChars(codePoint)) {
                character(character);
                dispatched++;
            }
        }
        return dispatched;
    }
}
