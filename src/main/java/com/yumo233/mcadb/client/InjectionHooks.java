package com.yumo233.mcadb.client;

/**
 * 自定义注入回调注册口（缺陷 3 / 给 AUI 那类自绘界面用）。
 *
 * <p>脚手架的合成输入默认只认原版 {@link net.minecraft.client.gui.screens.Screen} 的输入路径：
 * 点击直接调 {@code mouseClicked/mouseReleased}、文本直接调 {@code charTyped}。自绘界面
 * （比如 AUI 的页面元素）不挂在这条路上，它的输入监听挂在界面事件层
 * （{@code ScreenEvent.CharacterTyped} / {@code InputEvent.MouseButton}）上，
 * 所以脚手架会再退到「与真人同路」的 {@link HumanPathInjector}。
 *
 * <p>还有些界面连界面事件层都不走（自己收原始 GLFW 回调、或者输入框在别的对象里）。
 * 这类模组可以在客户端初始化时注册一个 {@link Handler}：脚手架会<b>优先</b>问它，
 * 它返回 {@code true} 就表示「吃掉了」，不再走默认路径。
 *
 * <p>用法（别的模组侧）：
 * <pre>{@code
 * InjectionHooks.register(new InjectionHooks.Handler() {
 *     @Override
 *     public boolean text(String text) {
 *         MyPanel panel = MyPanel.current();
 *         if (panel == null) {
 *             return false;      // 我现在不接管，让脚手架走默认路径
 *         }
 *         panel.focusBox().insert(text);
 *         return true;           // 我吃掉了
 *     }
 *
 *     @Override
 *     public boolean click(double guiX, double guiY, int button) {
 *         MyPanel panel = MyPanel.current();
 *         return panel != null && panel.handleClick(guiX, guiY, button);
 *     }
 * });
 * }</pre>
 *
 * <p>约定：
 * <ul>
 *     <li>回调在<b>渲染线程</b>上调用（脚手架已经跳好线程）。</li>
 *     <li>坐标是 GUI 缩放后的界面坐标，和 {@code Screen#mouseClicked} 收的一样。</li>
 *     <li>{@code button} 用 GLFW 编号：0 左键、1 右键、2 中键。</li>
 *     <li>返回 {@code false} 表示「这次不接管」，脚手架继续走默认路径（不会报错）。</li>
 *     <li>同一时刻只保留一个处理器；后来的会覆盖前面的，{@link #unregister(Handler)} 只撤自己。</li>
 * </ul>
 *
 * <p>本仓库不依赖任何自绘界面模组，这里只留接口。
 */
public final class InjectionHooks {

    /** 自定义注入处理器。两个方法都有默认实现（都返回 false = 不接管）。 */
    public interface Handler {

        /** 往当前界面输入一段文本；吃掉返回 true。 */
        default boolean text(String text) {
            return false;
        }

        /** 在当前界面上点一下；吃掉返回 true。 */
        default boolean click(double guiX, double guiY, int button) {
            return false;
        }
    }

    private static volatile Handler handler;

    private InjectionHooks() {
    }

    /** 注册（覆盖之前注册的）。传 {@code null} 等于清空。 */
    public static void register(Handler newHandler) {
        handler = newHandler;
    }

    /** 撤销注册；只有当前处理器就是它时才清，避免把别人注册的顺手抹掉。 */
    public static void unregister(Handler oldHandler) {
        if (oldHandler != null && handler == oldHandler) {
            handler = null;
        }
    }

    /** 当前注册的处理器，没有则 null。 */
    public static Handler handler() {
        return handler;
    }

    /** 问一声自定义处理器要不要接管文本输入。 */
    static boolean handleText(String text) {
        Handler current = handler;
        return current != null && current.text(text);
    }

    /** 问一声自定义处理器要不要接管点击。 */
    static boolean handleClick(double guiX, double guiY, int button) {
        Handler current = handler;
        return current != null && current.click(guiX, guiY, button);
    }
}
