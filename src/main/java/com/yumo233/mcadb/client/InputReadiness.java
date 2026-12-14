package com.yumo233.mcadb.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.ProgressScreen;
import net.minecraft.client.gui.screens.ReceivingLevelScreen;
import net.minecraft.client.gui.screens.Screen;

/**
 * 「客户端现在能不能收游戏按键」的唯一判据（Item 149）。
 * <p>
 * 原版 {@code KeyboardHandler.keyPress} 里 {@code flag4 = this.minecraft.screen == null}
 * （KeyboardHandler.java:429），只有 {@code flag4} 为真才会
 * {@code KeyMapping.set(key, true); KeyMapping.click(key)}（:476-483）；同时
 * {@code Minecraft.runTick} 也只在没有 overlay / 没有 screen 时调用 {@code handleKeybinds()}
 * （Minecraft.java:1847 {@code if (this.overlay == null && this.screen == null)}）。
 * 也就是说：**只要 {@code Minecraft.screen != null}，此刻注入的键必然进不了 KeyMapping**。
 * <p>
 * 而加载世界时铺的那三个界面——{@link ReceivingLevelScreen}（收完地形自己关，上限 30 秒）、
 * {@link LevelLoadingScreen}、{@link ProgressScreen}——都不消费游戏键位、也都不转发
 * （三个都 {@code shouldCloseOnEsc() == false}，也没有重写 {@code keyPressed}）。
 * 所以「界面还在」的那一刻按键，就是彻底丢键：不是慢一点，是永远收不到。
 * <p>
 * 进世界的 API（{@code /api/game/create}、{@code /api/client.enterWorld}）因此以
 * {@link #inputReady(Minecraft)} 为「完成」判据，注入 API（{@code /api/input/key}）则以
 * {@link #isLoadingScreen(Screen)} 为「要不要先等一等」的信号。两处都读这里，
 * 判据不靠魔法数字、也不靠调用方自己 sleep 猜时长。
 */
public final class InputReadiness {

    private InputReadiness() {
    }

    /** 当前界面是不是过渡加载界面：自己会退场、也不接收游戏键位。 */
    public static boolean isLoadingScreen(Screen screen) {
        return screen instanceof ReceivingLevelScreen
                || screen instanceof LevelLoadingScreen
                || screen instanceof ProgressScreen;
    }

    /** 当前界面的类名；没有界面返回 {@code null}。 */
    public static String screenName(Minecraft minecraft) {
        Screen screen = minecraft.screen;
        return screen == null ? null : screen.getClass().getName();
    }

    /**
     * 现在按一下游戏键，能不能到 KeyMapping：世界与玩家在、且没有界面挡着。
     * 有别的界面（聊天栏、自绘界面）时按键会交给界面，这不算「没准备好」。
     */
    public static boolean inputReady(Minecraft minecraft) {
        return minecraft.level != null
                && minecraft.player != null
                && minecraft.screen == null;
    }
}
