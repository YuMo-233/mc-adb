package com.yumo233.mcadb.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 客户端版 {@code /api/state}（spec §6）。
 * <p>
 * 比服务端版本多 {@code screen / player / world / heldItem} 四个字段，字段只增不改。
 * 不在世界内时 {@code player / world / heldItem} 为 null。
 */
public final class ClientState {

    private ClientState() {
    }

    public static Map<String, Object> build() {
        Minecraft minecraft = Minecraft.getInstance();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("side", "client");
        out.put("screen", screen(minecraft));
        out.put("player", player(minecraft));
        out.put("world", world(minecraft));
        out.put("heldItem", heldItem(minecraft));
        return out;
    }

    private static Map<String, Object> screen(Minecraft minecraft) {
        Map<String, Object> entry = new LinkedHashMap<>();
        Screen screen = minecraft.screen;
        entry.put("name", screen == null ? null : screen.getClass().getName());
        entry.put("width", minecraft.getWindow().getGuiScaledWidth());
        entry.put("height", minecraft.getWindow().getGuiScaledHeight());
        entry.put("scale", minecraft.getWindow().getGuiScale());
        entry.put("mouseX", round2(scaledMouseX(minecraft)));
        entry.put("mouseY", round2(scaledMouseY(minecraft)));
        // 指令直通自测靶子的计数器：/mcadbclient ping 执行一次 +1（spec §4.4 / G26）
        entry.put("clientPingCount", ClientDebugState.pingCount());
        // AI 态会释放指针（人类移动鼠标不转视角），HUMAN 态在游戏里重新抓住；
        // 调试 / 门禁（G34）需要一个不靠猜的读数。
        entry.put("mouseGrabbed", minecraft.mouseHandler != null && minecraft.mouseHandler.isMouseGrabbed());
        // Q6 靶子：自绘界面替身（/mcadbclient aui）收到了多少文本和点击。
        // 字段只增不改，替身没开时是 {open:false, typed:"", clicks:0}。
        entry.put("selfDrawn", SelfDrawnTestScreen.snapshot());
        // Item 149：现在按游戏键能不能进 KeyMapping。加载世界的过渡界面（ReceivingLevelScreen 等）
        // 盖着时为 false，那一刻注入的键会被界面吞掉 —— 调用方要看这个字段，不要靠 sleep 猜。
        entry.put("inputReady", InputReadiness.inputReady(minecraft));
        entry.put("loadingScreen", InputReadiness.isLoadingScreen(screen));
        return entry;
    }

    /** 物理鼠标坐标 → GUI 缩放后的屏幕坐标。 */
    public static double scaledMouseX(Minecraft minecraft) {
        int guiWidth = minecraft.getWindow().getGuiScaledWidth();
        int pixelWidth = Math.max(1, minecraft.getWindow().getWidth());
        return minecraft.mouseHandler.xpos() * (double) guiWidth / pixelWidth;
    }

    public static double scaledMouseY(Minecraft minecraft) {
        int guiHeight = minecraft.getWindow().getGuiScaledHeight();
        int pixelHeight = Math.max(1, minecraft.getWindow().getHeight());
        return minecraft.mouseHandler.ypos() * (double) guiHeight / pixelHeight;
    }

    private static Map<String, Object> player(Minecraft minecraft) {
        if (minecraft.player == null || minecraft.level == null) {
            return null;
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("name", minecraft.player.getGameProfile().getName());
        entry.put("uuid", minecraft.player.getUUID().toString());
        entry.put("x", round2(minecraft.player.getX()));
        entry.put("y", round2(minecraft.player.getY()));
        entry.put("z", round2(minecraft.player.getZ()));
        entry.put("yaw", round2(minecraft.player.getYRot()));
        entry.put("pitch", round2(minecraft.player.getXRot()));
        entry.put("dimension", minecraft.level.dimension().location().toString());
        entry.put("health", round2(minecraft.player.getHealth()));
        entry.put("food", minecraft.player.getFoodData().getFoodLevel());
        GameType gameType = minecraft.gameMode == null ? null : minecraft.gameMode.getPlayerMode();
        entry.put("gamemode", gameType == null ? null : gameType.getName());
        return entry;
    }

    private static Map<String, Object> world(Minecraft minecraft) {
        if (minecraft.level == null) {
            return null;
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        String levelName = null;
        if (minecraft.getSingleplayerServer() != null) {
            levelName = minecraft.getSingleplayerServer().getWorldData().getLevelName();
        }
        entry.put("name", levelName);
        long dayTime = minecraft.level.getDayTime();
        entry.put("day", dayTime / 24000L + 1L);
        entry.put("time", dayTime % 24000L);
        entry.put("gameTime", minecraft.level.getGameTime());
        entry.put("weather", weather(minecraft));
        entry.put("difficulty", minecraft.level.getLevelData().getDifficulty().getKey());
        entry.put("dimension", minecraft.level.dimension().location().toString());
        return entry;
    }

    private static Map<String, Object> heldItem(Minecraft minecraft) {
        if (minecraft.player == null) {
            return null;
        }
        ItemStack stack = minecraft.player.getMainHandItem();
        if (stack.isEmpty()) {
            return null;
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("id", net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        entry.put("count", stack.getCount());
        entry.put("name", stack.getHoverName().getString());
        return entry;
    }

    public static String weather(Minecraft minecraft) {
        if (minecraft.level == null) {
            return "unknown";
        }
        if (minecraft.level.isThundering()) {
            return "thunder";
        }
        return minecraft.level.isRaining() ? "rain" : "clear";
    }

    static double round2(double value) {
        return Math.round(value * 100.0D) / 100.0D;
    }

    static Map<String, Object> pos(BlockPos pos) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("x", pos.getX());
        entry.put("y", pos.getY());
        entry.put("z", pos.getZ());
        return entry;
    }
}
