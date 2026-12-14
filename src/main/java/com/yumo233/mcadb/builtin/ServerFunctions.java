package com.yumo233.mcadb.builtin;

import com.yumo233.mcadb.api.Param;
import com.yumo233.mcadb.api.ScaffoldApi;
import com.yumo233.mcadb.core.FunctionRegistry;
import com.yumo233.mcadb.core.ScaffoldServer;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Difficulty;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * {@code mc.*} 内置函数：以服务器控制台身份跑指令、读世界摘要、改时间 / 天气、广播、写日志。
 */
public final class ServerFunctions {

    private ServerFunctions() {
    }

    public static void registerAll(FunctionRegistry registry) {
        ScaffoldApi.registerBuiltin("mc.runCommand",
                "以服务器控制台身份（权限等级 4）执行一条原版指令，比如 say hello / time set day",
                List.of(Param.stringParam("command")),
                args -> runCommand((String) args.get("command")));

        ScaffoldApi.registerBuiltin("mc.getWorldInfo", "读取世界摘要：维度、时间、天气、难度、实体数、加载区块数",
                List.of(),
                args -> getWorldInfo());

        ScaffoldApi.registerBuiltin("mc.setTime", "设置主世界的世界时间（0=白天，13000=夜晚，18000=午夜）",
                List.of(Param.longParam("time")),
                args -> setTime(((Number) args.get("time")).longValue()));

        ScaffoldApi.registerBuiltin("mc.setWeather", "设置主世界天气：clear / rain / thunder，durationTicks 默认 6000",
                List.of(Param.stringParam("weather"), Param.intParam("durationTicks", 6000)),
                args -> setWeather((String) args.get("weather"), (Integer) args.get("durationTicks")));

        ScaffoldApi.registerBuiltin("mc.chat", "向所有在线玩家广播一条聊天消息",
                List.of(Param.stringParam("message")),
                args -> chat((String) args.get("message")));

        ScaffoldApi.registerBuiltin("mc.log", "往模组日志里写一行，level 可选 debug / info / warn / error",
                List.of(Param.stringParam("level", "info"), Param.stringParam("message")),
                args -> log((String) args.get("level"), (String) args.get("message")));
    }

    // ------------------------------------------------------------------
    // 实现
    // ------------------------------------------------------------------

    /**
     * 以控制台身份执行指令。
     *
     * <p>用原版的 {@link Commands#performPrefixedCommand} + {@code withCallback}，
     * 回调里拿到 {@code (success, result)} 再完成 future —— 这样指令是真的在服务端线程
     * 按原版流程执行的，而不是另起一条旁路。
     *
     * <p>注意：rcon / 控制台执行指令的「输出」原版不对外暴露，所以这里返回的是
     * 执行成功与否 + 原版给的计数值，不是指令的文本输出（想看文本输出请看服务端控制台）。
     */
    private static Object runCommand(String command) {
        MinecraftServer server = ScaffoldServer.server();
        if (server == null) {
            return FunctionRegistry.error("no world loaded");
        }
        String text = command == null ? "" : command.trim();
        if (text.startsWith("/")) {
            text = text.substring(1).trim();
        }
        if (text.isEmpty()) {
            return FunctionRegistry.error("command is empty");
        }
        java.util.concurrent.CompletableFuture<CommandOutcome> future = new java.util.concurrent.CompletableFuture<>();
        CommandSourceStack source = server.createCommandSourceStack()
                .withPermission(4)
                .withCallback((success, result) -> future.complete(new CommandOutcome(success, result)));
        try {
            server.getCommands().performPrefixedCommand(source, text);
        } catch (Throwable t) {
            return FunctionRegistry.error(FunctionRegistry.errorMessage(t));
        }
        CommandOutcome outcome;
        try {
            outcome = future.get(10, java.util.concurrent.TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            return FunctionRegistry.error("command timed out after 10s: " + text);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return FunctionRegistry.error("interrupted while running command: " + text);
        } catch (Exception e) {
            return FunctionRegistry.error(FunctionRegistry.errorMessage(e));
        }
        if (!outcome.success()) {
            return FunctionRegistry.error("command failed (result=" + outcome.result() + "): " + text);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("result", "success (count=" + outcome.result() + "): " + text);
        return out;
    }

    private record CommandOutcome(boolean success, int result) {
    }

    private static Object getWorldInfo() {
        ServerLevel level = ScaffoldServer.requireLevel();
        if (level == null) {
            return FunctionRegistry.error("no world loaded");
        }
        MinecraftServer server = level.getServer();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("dimension", level.dimension().location().toString());
        out.put("dayTime", level.getDayTime());
        out.put("gameTime", level.getGameTime());
        out.put("weather", ScaffoldServer.weatherName(level));
        Difficulty difficulty = level.getDifficulty();
        out.put("difficulty", difficulty == null ? "unknown" : difficulty.getKey());
        out.put("entityCount", ScaffoldServer.countEntities(level));
        out.put("loadedChunkCount", level.getChunkSource().getLoadedChunksCount());
        out.put("playerCount", server.getPlayerList().getPlayerCount());
        out.put("levelName", server.getWorldData().getLevelName());
        return out;
    }

    private static Object setTime(long time) {
        ServerLevel level = ScaffoldServer.requireLevel();
        if (level == null) {
            return FunctionRegistry.error("no world loaded");
        }
        long previous = level.getDayTime();
        level.setDayTime(time);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("previous", previous);
        return out;
    }

    private static Object setWeather(String weather, int durationTicks) {
        ServerLevel level = ScaffoldServer.requireLevel();
        if (level == null) {
            return FunctionRegistry.error("no world loaded");
        }
        String mode = weather == null ? "" : weather.trim().toLowerCase(Locale.ROOT);
        int duration = Math.max(1, durationTicks);
        switch (mode) {
            case "clear" -> level.setWeatherParameters(duration, 0, false, false);
            case "rain" -> level.setWeatherParameters(0, duration, true, false);
            case "thunder" -> level.setWeatherParameters(0, duration, true, true);
            default -> {
                return FunctionRegistry.error("weather must be one of: clear, rain, thunder (got " + weather + ")");
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("weather", mode);
        out.put("durationTicks", duration);
        return out;
    }

    private static Object chat(String message) {
        MinecraftServer server = ScaffoldServer.server();
        if (server == null) {
            return FunctionRegistry.error("no world loaded");
        }
        String text = message == null ? "" : message;
        server.getPlayerList().broadcastSystemMessage(Component.literal(text), false);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("recipients", server.getPlayerList().getPlayerCount());
        return out;
    }

    private static Object log(String level, String message) {
        String text = message == null ? "" : message;
        String normalized = level == null || level.isBlank() ? "info" : level.trim().toLowerCase(Locale.ROOT);
        switch (normalized) {
            case "debug" -> ScaffoldServer.LOGGER.debug("[function] {}", text);
            case "info" -> ScaffoldServer.LOGGER.info("[function] {}", text);
            case "warn", "warning" -> ScaffoldServer.LOGGER.warn("[function] {}", text);
            case "error" -> ScaffoldServer.LOGGER.error("[function] {}", text);
            default -> {
                return FunctionRegistry.error("level must be one of: debug, info, warn, error (got " + level + ")");
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("level", normalized);
        return out;
    }
}