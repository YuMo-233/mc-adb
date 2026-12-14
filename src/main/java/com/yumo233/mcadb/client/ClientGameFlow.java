package com.yumo233.mcadb.client;

import com.yumo233.mcadb.core.FunctionRegistry;
import com.yumo233.mcadb.core.ScaffoldServer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.WorldOpenFlows;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.storage.LevelStorageException;
import net.minecraft.world.level.storage.LevelStorageSource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 游戏流程（spec §7）：进存档 / 建存档 / 退到标题界面。
 * <p>
 * 优先走游戏内部 API（{@link WorldOpenFlows#openWorld} / {@link WorldOpenFlows#createFreshLevel}），
 * 这样不需要点 UI、不受窗口焦点影响。轮询 {@code Minecraft#level} 判完成，每 100ms 一次。
 * <p>
 * 「进世界完成」的判据是 {@link InputReadiness#inputReady}：level 与 player 到位，
 * **且过渡加载界面（{@code ReceivingLevelScreen} 等）已经退场**。界面没退场时回 ok 就是假绿——
 * 调用方以为能按键了，实际那一刻的键进不了 KeyMapping（Item 149）。
 */
public final class ClientGameFlow {

    private static final long JOIN_TIMEOUT_MS = 120_000L;
    private static final long CREATE_TIMEOUT_MS = 180_000L;
    private static final long LEAVE_TIMEOUT_MS = 60_000L;
    private static final long POLL_MS = 100L;
    private static final int MAX_STEP_RETRIES = 3;

    /**
     * 进世界后等「界面退场、能收游戏按键」的上限。比 {@code ReceivingLevelScreen}
     * 自身的 30 秒上限略长，保证那个界面到点自己关掉时这里一定等得到。
     */
    private static final long INPUT_READY_TIMEOUT_MS = 35_000L;

    private ClientGameFlow() {
    }

    // ------------------------------------------------------------------
    // enter
    // ------------------------------------------------------------------

    public static Map<String, Object> enterWorld(String query) throws Exception {
        AiControl.requireAi("client.enterWorld");
        AiControl.beginInjection();
        try {
            return enterWorldInternal(query);
        } finally {
            AiControl.endInjection();
        }
    }

    private static Map<String, Object> enterWorldInternal(String query) throws Exception {
        String needle = query == null ? "" : query.trim();
        if (needle.isEmpty()) {
            return error("missing_world_name", null);
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level != null) {
            Map<String, Object> out = ok();
            out.put("joined", true);
            out.put("alreadyInWorld", true);
            out.put("world", currentWorldName(minecraft));
            return out;
        }
        List<String> candidates = ClientThread.callOnClient(ClientGameFlow::listWorlds);
        List<String> matches = fuzzyMatch(candidates, needle);
        if (matches.isEmpty()) {
            Map<String, Object> out = error("world_not_found", null);
            out.put("world", needle);
            out.put("available", candidates);
            return out;
        }
        if (matches.size() > 1) {
            Map<String, Object> out = error("ambiguous", null);
            out.put("candidates", matches);
            return out;
        }
        String world = matches.get(0);
        boolean started = false;
        for (int attempt = 1; attempt <= MAX_STEP_RETRIES && !started; attempt++) {
            try {
                ClientThread.runOnClient(() -> {
                    WorldOpenFlows flows = Minecraft.getInstance().createWorldOpenFlows();
                    flows.openWorld(world, () -> ScaffoldServer.LOGGER.warn("mcadb 打开存档失败: {}", world));
                });
                started = true;
            } catch (Throwable throwable) {
                ScaffoldServer.LOGGER.warn("mcadb 打开存档第 {} 次失败: {}", attempt, throwable.toString());
                ClientThread.waitTicks(5);
            }
        }
        if (!started) {
            Map<String, Object> out = error("step_failed", "open_world");
            out.put("world", world);
            return out;
        }
        if (!waitForWorld(minecraft, JOIN_TIMEOUT_MS)) {
            Map<String, Object> out = error("join_timeout", null);
            out.put("world", world);
            out.put("timeoutMs", JOIN_TIMEOUT_MS);
            return out;
        }
        // 等客户端真正拿到 level（进世界后还有一段加载）
        waitForClientLevel(minecraft, 30_000L);
        // 「level/player 有了」不等于「能按键」：进世界时原版先铺一回事界面，
        // 那面盖着的时候注入的键进不了 KeyMapping（见 InputReadiness）。
        // 所以进世界的完成判据补上「界面退场」这一段，回 ok 就意味着键能收到。
        if (!waitForInputReady(minecraft)) {
            String screenName = ClientThread.callOnClient(() -> InputReadiness.screenName(Minecraft.getInstance()));
            ScaffoldServer.LOGGER.warn("mcadb 进世界后 {}ms 内界面还没退场（{}），键位收不到键",
                    INPUT_READY_TIMEOUT_MS, screenName);
            Map<String, Object> out = error("input_not_ready", null);
            out.put("world", world);
            out.put("screen", screenName);
            out.put("timeoutMs", INPUT_READY_TIMEOUT_MS);
            return out;
        }
        Map<String, Object> out = ok();
        out.put("joined", true);
        out.put("world", world);
        out.put("inputReady", true);
        return out;
    }

    // ------------------------------------------------------------------
    // create
    // ------------------------------------------------------------------

    public static Map<String, Object> createWorld(String name, String seed, String gamemode, String worldType) throws Exception {
        AiControl.requireAi("client.createWorld");
        AiControl.beginInjection();
        try {
            return createWorldInternal(name, seed, gamemode, worldType);
        } finally {
            AiControl.endInjection();
        }
    }

    private static Map<String, Object> createWorldInternal(String name, String seed, String gamemode, String worldType) throws Exception {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level != null) {
            Map<String, Object> out = error("already_in_world", null);
            out.put("world", currentWorldName(minecraft));
            return out;
        }
        String requested = (name == null || name.trim().isEmpty()) ? "scaffold" : name.trim();
        List<String> existing = ClientThread.callOnClient(ClientGameFlow::listWorlds);
        String finalName = uniqueName(requested, existing);
        GameType gameType = parseGameType(gamemode);
        long worldSeed = parseSeed(seed);

        WorldOptions options = new WorldOptions(worldSeed, true, false);
        LevelSettings settings = new LevelSettings(
                finalName,
                gameType,
                false,
                Difficulty.NORMAL,
                gameType == GameType.CREATIVE,
                new net.minecraft.world.level.GameRules(),
                WorldDataConfiguration.DEFAULT);

        boolean started = false;
        Throwable lastError = null;
        for (int attempt = 1; attempt <= MAX_STEP_RETRIES && !started; attempt++) {
            try {
                final String levelName = finalName;
                ClientThread.runOnClient(() -> {
                    Minecraft client = Minecraft.getInstance();
                    WorldOpenFlows flows = client.createWorldOpenFlows();
                    flows.createFreshLevel(
                            levelName,
                            settings,
                            options,
                            access -> WorldPresets.createNormalWorldDimensions(access),
                            new TitleScreen());
                });
                started = true;
            } catch (Throwable throwable) {
                lastError = throwable;
                ScaffoldServer.LOGGER.warn("mcadb 创建存档第 {} 次失败: {}", attempt, throwable.toString());
                ClientThread.waitTicks(5);
            }
        }
        if (!started) {
            Map<String, Object> out = error("step_failed", "create_world");
            out.put("detail", lastError == null ? null : FunctionRegistry.errorMessage(lastError));
            return out;
        }
        if (!waitForWorld(minecraft, CREATE_TIMEOUT_MS)) {
            Map<String, Object> out = error("create_timeout", null);
            out.put("world", finalName);
            out.put("timeoutMs", CREATE_TIMEOUT_MS);
            return out;
        }
        waitForClientLevel(minecraft, 30_000L);
        // 同上：world 建好了但 ReceivingLevelScreen 还盖着时，回 ok 就是假绿——
        // 调用方以为能按键了，实际键会被那面吃掉。
        if (!waitForInputReady(minecraft)) {
            String screenName = ClientThread.callOnClient(() -> InputReadiness.screenName(Minecraft.getInstance()));
            ScaffoldServer.LOGGER.warn("mcadb 建世界后 {}ms 内界面还没退场（{}），键位收不到键",
                    INPUT_READY_TIMEOUT_MS, screenName);
            Map<String, Object> out = error("input_not_ready", null);
            out.put("world", finalName);
            out.put("screen", screenName);
            out.put("timeoutMs", INPUT_READY_TIMEOUT_MS);
            return out;
        }
        Map<String, Object> out = ok();
        out.put("world", finalName);
        out.put("requested", requested);
        out.put("gamemode", gameType.getName());
        out.put("seed", worldSeed);
        out.put("worldType", worldType == null ? "normal" : worldType.toLowerCase(Locale.ROOT));
        out.put("inputReady", true);
        return out;
    }

    // ------------------------------------------------------------------
    // leave
    // ------------------------------------------------------------------

    public static Map<String, Object> leaveWorld() throws Exception {
        AiControl.requireAi("client.leaveWorld");
        AiControl.beginInjection();
        try {
            return leaveWorldInternal();
        } finally {
            AiControl.endInjection();
        }
    }

    private static Map<String, Object> leaveWorldInternal() throws Exception {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            Map<String, Object> out = ok();
            out.put("left", true);
            out.put("alreadyOut", true);
            return out;
        }
        ClientThread.runOnClient(() -> {
            Minecraft client = Minecraft.getInstance();
            // 关键：先让客户端连接发一条 disconnect，集成服务端收到 onDisconnect 才会 halt()，
            // 否则 Minecraft.disconnect() 会卡在「等集成服务端关停」的 runTick 忙循环里。
            // 原版 PauseScreen.onDisconnect() 也是这么两步走的。
            if (client.level != null) {
                client.level.disconnect();
            }
            client.disconnect(new TitleScreen());
        });
        long deadline = System.currentTimeMillis() + LEAVE_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            Boolean out;
            try {
                // 退世界时客户端线程要存盘，单次跳线程可能等很久，超时就当「还没好」继续轮询
                out = ClientThread.callOnClient(() -> Minecraft.getInstance().level == null, 10, "polling level");
            } catch (ScaffoldServer.ServerCallTimeoutException timeout) {
                out = Boolean.FALSE;
            }
            if (Boolean.TRUE.equals(out)) {
                Map<String, Object> result = ok();
                result.put("left", true);
                return result;
            }
            Thread.sleep(POLL_MS);
        }
        return error("leave_timeout", null);
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static boolean waitForWorld(Minecraft minecraft, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            Boolean inWorld = ClientThread.callOnClient(() -> {
                Minecraft client = Minecraft.getInstance();
                return client.level != null && client.getSingleplayerServer() != null;
            });
            if (Boolean.TRUE.equals(inWorld)) {
                return true;
            }
            Thread.sleep(POLL_MS);
        }
        return false;
    }

    private static void waitForClientLevel(Minecraft minecraft, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            Boolean ready = ClientThread.callOnClient(() -> {
                Minecraft client = Minecraft.getInstance();
                return client.level != null && client.player != null;
            });
            if (Boolean.TRUE.equals(ready)) {
                return;
            }
            Thread.sleep(POLL_MS);
        }
    }

    /**
     * 等「能收游戏按键」：世界、玩家在，且界面已退场（{@link InputReadiness#inputReady}）。
     * 轮询真实状态，不靠 sleep 猜时长；超时就回 false 让调用方报错，不静默当成功。
     */
    private static boolean waitForInputReady(Minecraft minecraft) throws Exception {
        long deadline = System.currentTimeMillis() + INPUT_READY_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            Boolean ready = ClientThread.callOnClient(() -> InputReadiness.inputReady(Minecraft.getInstance()));
            if (Boolean.TRUE.equals(ready)) {
                return true;
            }
            Thread.sleep(POLL_MS);
        }
        return false;
    }

    private static String currentWorldName(Minecraft minecraft) {
        if (minecraft.getSingleplayerServer() != null) {
            return minecraft.getSingleplayerServer().getWorldData().getLevelName();
        }
        return minecraft.level == null ? null : minecraft.level.dimension().location().toString();
    }

    /** 列出 saves/ 下所有存档目录名。 */
    private static List<String> listWorlds() {
        List<String> names = new ArrayList<>();
        try {
            LevelStorageSource.LevelCandidates candidates = Minecraft.getInstance().getLevelSource().findLevelCandidates();
            for (LevelStorageSource.LevelDirectory directory : candidates.levels()) {
                names.add(directory.directoryName());
            }
        } catch (LevelStorageException exception) {
            ScaffoldServer.LOGGER.warn("mcadb 读取存档列表失败: {}", exception.getMessage());
        }
        return names;
    }

    /** 不区分大小写的模糊匹配：先精确，再前缀，再包含。 */
    static List<String> fuzzyMatch(List<String> candidates, String needle) {
        String lower = needle.toLowerCase(Locale.ROOT);
        List<String> exact = new ArrayList<>();
        List<String> prefix = new ArrayList<>();
        List<String> contains = new ArrayList<>();
        for (String candidate : candidates) {
            String candidateLower = candidate.toLowerCase(Locale.ROOT);
            if (candidateLower.equals(lower)) {
                exact.add(candidate);
            } else if (candidateLower.startsWith(lower)) {
                prefix.add(candidate);
            } else if (candidateLower.contains(lower)) {
                contains.add(candidate);
            }
        }
        if (!exact.isEmpty()) {
            return exact;
        }
        if (!prefix.isEmpty()) {
            return prefix;
        }
        return contains;
    }

    /** 名字重复就加 -2 / -3 后缀。 */
    static String uniqueName(String requested, List<String> existing) {
        List<String> lower = new ArrayList<>();
        for (String candidate : existing) {
            lower.add(candidate.toLowerCase(Locale.ROOT));
        }
        if (!lower.contains(requested.toLowerCase(Locale.ROOT))) {
            return requested;
        }
        for (int suffix = 2; suffix < 1000; suffix++) {
            String candidate = requested + "-" + suffix;
            if (!lower.contains(candidate.toLowerCase(Locale.ROOT))) {
                return candidate;
            }
        }
        return requested + "-" + System.currentTimeMillis();
    }

    static GameType parseGameType(String raw) {
        if (raw == null || raw.isBlank()) {
            return GameType.CREATIVE;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "survival", "0" -> GameType.SURVIVAL;
            case "creative", "1" -> GameType.CREATIVE;
            case "adventure", "2" -> GameType.ADVENTURE;
            case "spectator", "3" -> GameType.SPECTATOR;
            default -> GameType.CREATIVE;
        };
    }

    static long parseSeed(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return java.util.concurrent.ThreadLocalRandom.current().nextLong();
        }
        String trimmed = raw.trim();
        try {
            return Long.parseLong(trimmed);
        } catch (NumberFormatException numberFormatException) {
            return trimmed.hashCode();
        }
    }

    static Map<String, Object> ok() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        return out;
    }

    static Map<String, Object> error(String code, String step) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", false);
        out.put("error", code);
        if (step != null) {
            out.put("step", step);
        }
        return out;
    }
}
