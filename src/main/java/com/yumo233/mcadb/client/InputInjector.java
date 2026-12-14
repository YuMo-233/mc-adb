package com.yumo233.mcadb.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.yumo233.mcadb.core.ScaffoldServer;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 输入注入（spec §4）。
 * <p>
 * 只用游戏内部事件通道，不碰操作系统级键鼠（不做 Robot / SendInput / CGEvent）。
 * 注入分三条路，按优先级试：
 * <ol>
 *     <li><b>自定义回调</b>：模组通过 {@link InjectionHooks#register} 注册了处理器时优先用它
 *     （给 AUI 那类自己管输入的界面用）。</li>
 *     <li><b>直接调界面对象</b>：{@link Screen#mouseClicked}/{@code mouseReleased}/{@code charTyped}。
 *     原版控件都在这条路上。</li>
 *     <li><b>与真人同路</b>（缺陷 3，{@link HumanPathInjector}）：走界面事件层
 *     （{@code ScreenEvent.CharacterTyped} / {@code InputEvent.MouseButton}），
 *     自绘界面只有这一条路能收到。</li>
 * </ol>
 * 第 2 条路返回 {@code false}（界面不认）时自动落到第 3 条；原版界面照旧走第 2 条，不受影响。
 * 没有界面（在世界里）时鼠标走 {@code MultiPlayerGameMode}、键盘走
 * {@link net.minecraft.client.KeyboardHandler#keyPress(long, int, int, int, int)}。
 * <p>
 * 所有方法都在**流线程**上跑，需要碰客户端状态时通过 {@link ClientThread#callOnClient} 跳线程，
 * 因此等待 tick 不会卡住渲染。
 */
public final class InputInjector {

    /** 按下到松开之间的等待 tick 数。 */
    private static final int PRESS_HOLD_TICKS = 1;

    /**
     * 等过渡加载界面退场的上限，与 {@code ReceivingLevelScreen} 自身的 30 秒上限对齐
     * （它自己到点也会 {@code onClose()}，所以这个等待是有界的，不是无限重试）。
     */
    private static final long LOADING_WAIT_MS = 30_000L;

    /** 等加载界面时的轮询间隔（毫秒）。 */
    private static final long POLL_MS = 100L;

    private InputInjector() {
    }

    // ------------------------------------------------------------------
    // tap
    // ------------------------------------------------------------------

    /** 点一下（左键）。 */
    public static Map<String, Object> tap(int x, int y) throws Exception {
        return tap(x, y, KeyCodes.MOUSE_LEFT);
    }

    /** 点一下指定鼠标键。 */
    public static Map<String, Object> tap(int x, int y, int button) throws Exception {
        return guarded("client.tap", () -> tapInternal(x, y, button));
    }

    private static Map<String, Object> tapInternal(int x, int y, int button) throws Exception {
        Minecraft minecraft = Minecraft.getInstance();
        // AI 的 tap 先落逻辑光标并派发 mouseMoved：点击位置与悬停状态指向同一个点，
        // 全程不触碰系统光标。
        ClientThread.callOnClient(() -> {
            LogicalCursor.moveToGui(Minecraft.getInstance(), x, y);
            return null;
        });
        Screen screen = ClientThread.callOnClient(() -> Minecraft.getInstance().screen);
        String mode;
        Boolean eventPress = null;
        Boolean eventRelease = null;
        if (Boolean.TRUE.equals(ClientThread.callOnClient(() -> InjectionHooks.handleClick(x, y, button)))) {
            // 模组注册过自定义点击回调，它吃掉了：不再走两条内置路径
            mode = "hook";
        } else if (screen == null) {
            ClientThread.callOnClient(() -> {
                worldClick(minecraft, button);
                return null;
            });
            ClientThread.waitTicks(PRESS_HOLD_TICKS);
            mode = "world";
        } else {
            // 第一条路：直接调界面对象（原版控件都在这条路上）
            boolean direct = Boolean.TRUE.equals(ClientThread.callOnClient(() -> {
                Screen current = Minecraft.getInstance().screen;
                return current != null && current.mouseClicked(x, y, button);
            }));
            ClientThread.waitTicks(PRESS_HOLD_TICKS);
            if (direct) {
                ClientThread.callOnClient(() -> {
                    Screen current = Minecraft.getInstance().screen;
                    if (current != null) {
                        current.mouseReleased(x, y, button);
                    }
                    return null;
                });
                mode = "screen";
            } else {
                // 第二条路（缺陷 3）：直接调对象没反应 → 与真人同路，走界面事件层
                eventPress = ClientThread.callOnClient(() -> HumanPathInjector.press(x, y, button));
                ClientThread.waitTicks(PRESS_HOLD_TICKS);
                eventRelease = ClientThread.callOnClient(() -> HumanPathInjector.release(x, y, button));
                mode = "screen-event";
                ScaffoldServer.LOGGER.debug("[mc-adb] 合成点击 ({}, {}) 直接调界面无效，改走界面事件层（吃到：按下={} 抬起={}）",
                        x, y, eventPress, eventRelease);
            }
        }
        Map<String, Object> out = ok();
        out.put("x", x);
        out.put("y", y);
        out.put("button", button);
        out.put("mode", mode);
        if (eventPress != null) {
            out.put("eventPress", eventPress);
            out.put("eventRelease", eventRelease);
        }
        return out;
    }

    /** 世界内点击：左键破坏/攻击，右键使用物品。 */
    private static void worldClick(Minecraft minecraft, int button) {
        if (minecraft.player == null || minecraft.gameMode == null) {
            return;
        }
        HitResult hit = minecraft.hitResult;
        if (button == KeyCodes.MOUSE_RIGHT) {
            if (hit instanceof BlockHitResult blockHit) {
                minecraft.gameMode.useItemOn(minecraft.player, InteractionHand.MAIN_HAND, blockHit);
            } else {
                minecraft.gameMode.useItem(minecraft.player, InteractionHand.MAIN_HAND);
            }
        } else if (hit instanceof BlockHitResult blockHit) {
            minecraft.gameMode.startDestroyBlock(blockHit.getBlockPos(), blockHit.getDirection());
            minecraft.gameMode.stopDestroyBlock();
        } else if (hit instanceof EntityHitResult entityHit) {
            minecraft.gameMode.attack(minecraft.player, entityHit.getEntity());
        }
        minecraft.player.swing(InteractionHand.MAIN_HAND);
    }

    // ------------------------------------------------------------------
    // swipe
    // ------------------------------------------------------------------

    /** 从 (x1,y1) 拖到 (x2,y2)，{@code durationMs} 内分 {@code max(2, durationMs/50)} 段。 */
    public static Map<String, Object> swipe(int x1, int y1, int x2, int y2, int durationMs) throws Exception {
        return guarded("client.swipe", () -> swipeInternal(x1, y1, x2, y2, durationMs));
    }

    private static Map<String, Object> swipeInternal(int x1, int y1, int x2, int y2, int durationMs) throws Exception {
        int segments = Math.max(2, Math.max(durationMs, 100) / 50);
        Screen screen = ClientThread.callOnClient(() -> Minecraft.getInstance().screen);
        Map<String, Object> out = ok();
        out.put("segments", segments);
        if (screen == null) {
            // 世界里没有「拖拽」概念，退化成一次点击（避免瞎转镜头）
            tap(x2, y2);
            out.put("mode", "world");
            out.put("degraded", "tap");
            return out;
        }
        ClientThread.callOnClient(() -> {
            // 起点同样先落逻辑光标：拖拽前的悬停位置与按下位置一致。
            LogicalCursor.moveToGui(Minecraft.getInstance(), x1, y1);
            Screen current = Minecraft.getInstance().screen;
            if (current != null) {
                current.mouseClicked(x1, y1, KeyCodes.MOUSE_LEFT);
            }
            return null;
        });
        ClientThread.waitTicks(1);
        double lastX = x1;
        double lastY = y1;
        for (int index = 1; index <= segments; index++) {
            double ratio = (double) index / segments;
            double currentX = x1 + (x2 - x1) * ratio;
            double currentY = y1 + (y2 - y1) * ratio;
            double dragX = currentX - lastX;
            double dragY = currentY - lastY;
            lastX = currentX;
            lastY = currentY;
            ClientThread.callOnClient(() -> {
                // 每段先写逻辑光标并派发 mouseMoved，再派发 dragged；
                // 系统光标仍然零触碰。
                LogicalCursor.moveToGui(Minecraft.getInstance(), currentX, currentY);
                Screen current = Minecraft.getInstance().screen;
                if (current != null) {
                    current.mouseDragged(currentX, currentY, KeyCodes.MOUSE_LEFT, dragX, dragY);
                }
                return null;
            });
            ClientThread.waitTicks(1);
        }
        ClientThread.callOnClient(() -> {
            Screen current = Minecraft.getInstance().screen;
            if (current != null) {
                current.mouseReleased(x2, y2, KeyCodes.MOUSE_LEFT);
            }
            return null;
        });
        out.put("mode", "screen");
        return out;
    }

    // ------------------------------------------------------------------
    // key
    // ------------------------------------------------------------------

    /** 按一个键：{@code KEYCODE_E} 或裸名 {@code E}/{@code ESC}/{@code ENTER}。 */
    public static Map<String, Object> key(String rawKey) throws Exception {
        return guarded("client.key", () -> keyInternal(rawKey));
    }

    private static Map<String, Object> keyInternal(String rawKey) throws Exception {
        Integer glfwCode = KeyCodes.resolve(rawKey);
        if (glfwCode == null) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", false);
            out.put("error", "unknown_key");
            out.put("key", rawKey);
            return out;
        }
        int code = glfwCode;
        // 过渡加载界面（进世界那一刻的 ReceivingLevelScreen 等）会把键彻底吞掉：
        // KeyboardHandler.keyPress 里 screen != null 就进不了 KeyMapping（见 InputReadiness）。
        // 所以先等它退场再投键；等不到就明说，不假装投递成功。
        String blockedBy = awaitLoadingScreenClear();
        if (blockedBy != null) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", false);
            out.put("error", "screen_loading");
            out.put("key", rawKey == null ? null : rawKey.toUpperCase(Locale.ROOT));
            out.put("code", code);
            out.put("screen", blockedBy);
            out.put("inputReady", false);
            out.put("waitedMs", LOADING_WAIT_MS);
            ScaffoldServer.LOGGER.warn("mcadb 按键 {} 没投出去：加载界面 {} 等了 {}ms 还没退",
                    rawKey, blockedBy, LOADING_WAIT_MS);
            return out;
        }
        // 按下与「投给谁」必须在同一次客户端线程调用里定：先读一次 screen 再按键的话，
        // 两次之间界面冒出/消失都会让键投错地方（Item 149 的 TOCTOU）。
        String mode = ClientThread.callOnClient(() -> {
            Screen current = Minecraft.getInstance().screen;
            if (current == null) {
                long window = Minecraft.getInstance().getWindow().getWindow();
                Minecraft.getInstance().keyboardHandler.keyPress(window, code, 0, 1, 0);
                return "keyboard";
            }
            current.keyPressed(code, 0, 0);
            return "screen";
        });
        ClientThread.waitTicks(PRESS_HOLD_TICKS);
        ClientThread.callOnClient(() -> {
            Screen current = Minecraft.getInstance().screen;
            if (current == null) {
                long window = Minecraft.getInstance().getWindow().getWindow();
                Minecraft.getInstance().keyboardHandler.keyPress(window, code, 0, 0, 0);
                return null;
            }
            current.keyReleased(code, 0, 0);
            return null;
        });
        Map<String, Object> out = ok();
        out.put("key", rawKey == null ? null : rawKey.toUpperCase(Locale.ROOT));
        out.put("code", code);
        out.put("mode", mode);
        // inputReady=true 表示这次键真的进了键映射（== 走的是键盘那条路），
        // 调用方不用再猜「mode=screen 到底是界面吃掉了还是界面自己处理了」。
        out.put("inputReady", "keyboard".equals(mode));
        // 顺便把已绑定键的 KeyMapping 状态复位，防止卡在按下状态
        resetKeyMappings(Minecraft.getInstance(), code);
        return out;
    }

    /**
     * 当前挡着的是过渡加载界面就等它退场（轮询状态，不是按毫秒数瞎等），
     * 返回 {@code null} 表示此刻可以投键，否则返回挡住了的界面类名。
     * <p>
     * 三个加载界面（{@code ReceivingLevelScreen} / {@code LevelLoadingScreen} /
     * {@code ProgressScreen}）都不消费游戏键位、{@code shouldCloseOnEsc()} 全为 false，
     * 所以「等」不会错过任何用户可触发的动作；而它们都会自己退场
     * （{@code ReceivingLevelScreen.tick()} 收到地形或满 30 秒就 {@code onClose()}）。
     */
    private static String awaitLoadingScreenClear() throws Exception {
        String blockedBy = ClientThread.callOnClient(() -> {
            Screen current = Minecraft.getInstance().screen;
            return InputReadiness.isLoadingScreen(current) ? current.getClass().getName() : null;
        });
        if (blockedBy == null) {
            return null;
        }
        long start = System.currentTimeMillis();
        long deadline = start + LOADING_WAIT_MS;
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(POLL_MS);
            Boolean cleared = ClientThread.callOnClient(() -> {
                Screen current = Minecraft.getInstance().screen;
                return current == null || !InputReadiness.isLoadingScreen(current);
            });
            if (Boolean.TRUE.equals(cleared)) {
                ScaffoldServer.LOGGER.info("mcadb 加载界面 {} 已退场（等了 {}ms），继续按键",
                        blockedBy, System.currentTimeMillis() - start);
                return null;
            }
        }
        return blockedBy;
    }

    private static void resetKeyMappings(Minecraft minecraft, int glfwCode) {
        try {
            InputConstants.Key key = InputConstants.Type.KEYSYM.getOrCreate(glfwCode);
            KeyMapping.set(key, false);
        } catch (Throwable throwable) {
            ScaffoldServer.LOGGER.debug("mcadb 复位键位失败: {}", throwable.toString());
        }
    }

    // ------------------------------------------------------------------
    // text
    // ------------------------------------------------------------------

    /** 输入文本；没有界面时先按 T 打开聊天栏再逐字符输入。 */
    public static Map<String, Object> text(String text) throws Exception {
        return guarded("client.text", () -> textInternal(text));
    }

    private static Map<String, Object> textInternal(String text) throws Exception {
        String value = text == null ? "" : text;
        boolean openedChat = false;
        // 自定义回调优先：它自己知道该往哪个输入框里塞字，不需要界面，也不需要聊天栏
        if (Boolean.TRUE.equals(ClientThread.callOnClient(() -> InjectionHooks.handleText(value)))) {
            Map<String, Object> out = ok();
            out.put("text", value);
            out.put("length", value.length());
            out.put("openedChat", false);
            out.put("mode", "hook");
            out.put("consumed", value.length());
            out.put("dispatched", 0);
            return out;
        }
        Screen screen = ClientThread.callOnClient(() -> Minecraft.getInstance().screen);
        if (screen == null) {
            key("T");
            // 等聊天界面打开（最多 1 秒）
            long deadline = System.currentTimeMillis() + 1000L;
            while (System.currentTimeMillis() < deadline) {
                Screen current = ClientThread.callOnClient(() -> Minecraft.getInstance().screen);
                if (current instanceof ChatScreen) {
                    break;
                }
                ClientThread.waitTicks(1);
            }
            openedChat = true;
        }
        // 第一条路：直接调界面对象的 charTyped（原版输入框、聊天栏都在这条路上）
        int consumed = ClientThread.callOnClient(() -> {
            Screen current = Minecraft.getInstance().screen;
            if (current == null) {
                return 0;
            }
            int count = 0;
            for (char character : value.toCharArray()) {
                if (current.charTyped(character, 0)) {
                    count++;
                }
            }
            return count;
        });
        String mode;
        int dispatched = 0;
        if (consumed == 0 && !value.isEmpty()) {
            // 第二条路（缺陷 3）：一个字符都没吃 → 与真人同路，走界面事件层。
            // 事件层的 .Post 没有「有没有被吃掉」的返回值，所以这里只能报「派发了几次」，
            // 真正进没进输入框要看界面自己的读数（自绘界面替身走 /api/state 的 selfDrawn.typed）。
            dispatched = ClientThread.callOnClient(() -> HumanPathInjector.typeText(value));
            mode = "screen-event";
            ScaffoldServer.LOGGER.debug("[mc-adb] 合成文本「{}」直接调界面无效，改走界面事件层（派发 {} 字）",
                    value, dispatched);
        } else {
            mode = "screen";
        }
        Map<String, Object> out = ok();
        out.put("text", value);
        out.put("length", value.length());
        out.put("openedChat", openedChat);
        out.put("mode", mode);
        out.put("consumed", consumed);
        out.put("dispatched", dispatched);
        return out;
    }

    /**
     * 注入闸门：HUMAN 控制权下直接拒绝（{@code human_control}），
     * 否则标记「正在注入」——注入期间人类输入不拦截、接管按钮也不响应
     * （spec §13.4 注入隔离）。
     */
    private static <T> T guarded(String action, Injection<T> body) throws Exception {
        AiControl.requireAi(action);
        AiControl.beginInjection();
        try {
            return body.run();
        } finally {
            AiControl.endInjection();
        }
    }

    /** 允许抛受检异常的注入动作。 */
    @FunctionalInterface
    private interface Injection<T> {
        T run() throws Exception;
    }

    static Map<String, Object> ok() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        return out;
    }
}
