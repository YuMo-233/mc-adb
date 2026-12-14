package com.yumo233.mcadb.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.yumo233.mcadb.config.ScaffoldConfig;
import com.yumo233.mcadb.config.ScaffoldConfigReport;
import com.yumo233.mcadb.core.FunctionRegistry;
import com.yumo233.mcadb.core.ScaffoldScheduler;
import com.yumo233.mcadb.core.ScaffoldServer;
import com.yumo233.mcadb.http.JsonUtil;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.loading.FMLPaths;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 游戏内指令树 {@code /scaffold ...}，op 等级 2（单人游戏默认就是 op，方便开发调试）。
 *
 * <ul>
 *   <li>{@code /scaffold list} —— 列出所有已注册函数</li>
 *   <li>{@code /scaffold state} —— 打印世界摘要</li>
 *   <li>{@code /scaffold call <name> [json]} —— 调用一个函数</li>
 *   <li>{@code /scaffold schedule <name> <delayTicks> [json]} —— 一次性定时</li>
 *   <li>{@code /scaffold every <name> <intervalTicks> [json]} —— 重复定时</li>
 *   <li>{@code /scaffold tasks} —— 列出当前定时任务</li>
 *   <li>{@code /scaffold cancel <id>} —— 取消一个定时任务</li>
 *   <li>{@code /scaffold http} —— 显示本地 HTTP 服务状态</li>
 *   <li>{@code /scaffold config} —— 打印配置文件在哪、每个开关的生效值、改完要不要重启</li>
 * </ul>
 *
 * <p>同一棵指令树同时挂在 {@code /scaffold} 和 {@code /mcadb} 两个根下（后者是
 * 文档和习惯里的叫法，功能完全一样），所以 {@code /mcadb config} 也能用。
 */
public final class ScaffoldCommand {

    /** 主根。 */
    private static final String ROOT_SCAFFOLD = "scaffold";
    /** 别名根，和主根走同一份实现。 */
    private static final String ROOT_ALIAS = "mcadb";

    private static final int OP_LEVEL = 2;

    private ScaffoldCommand() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        registerTree(dispatcher, ROOT_SCAFFOLD);
        registerTree(dispatcher, ROOT_ALIAS);
    }

    private static void registerTree(CommandDispatcher<CommandSourceStack> dispatcher, String root) {
        dispatcher.register(
                Commands.literal(root)
                        .requires(source -> source.hasPermission(OP_LEVEL))
                        .then(Commands.literal("list").executes(ScaffoldCommand::list))
                        .then(Commands.literal("state").executes(ScaffoldCommand::state))
                        .then(Commands.literal("call")
                                .then(Commands.argument("name", StringArgumentType.string())
                                        .executes(ctx -> call(ctx, "name"))
                                        .then(Commands.argument("args", StringArgumentType.greedyString())
                                                .executes(ctx -> call(ctx, "name")))))
                        .then(Commands.literal("schedule")
                                .then(Commands.argument("name", StringArgumentType.string())
                                        .then(Commands.argument("delayTicks", IntegerArgumentType.integer(1))
                                                .executes(ctx -> schedule(ctx, "name", "delayTicks", false))
                                                .then(Commands.argument("args", StringArgumentType.greedyString())
                                                        .executes(ctx -> schedule(ctx, "name", "delayTicks", false))))))
                        .then(Commands.literal("every")
                                .then(Commands.argument("name", StringArgumentType.string())
                                        .then(Commands.argument("intervalTicks", IntegerArgumentType.integer(1))
                                                .executes(ctx -> schedule(ctx, "name", "intervalTicks", true))
                                                .then(Commands.argument("args", StringArgumentType.greedyString())
                                                        .executes(ctx -> schedule(ctx, "name", "intervalTicks", true))))))
                        .then(Commands.literal("tasks").executes(ScaffoldCommand::tasks))
                        .then(Commands.literal("cancel")
                                .then(Commands.argument("id", StringArgumentType.word())
                                        .executes(ScaffoldCommand::cancel)))
                        .then(Commands.literal("http").executes(ScaffoldCommand::http))
                        .then(Commands.literal("config").executes(ScaffoldCommand::config))
        );
    }

    // ------------------------------------------------------------------
    // 子命令
    // ------------------------------------------------------------------

    private static int list(CommandContext<CommandSourceStack> ctx) {
        FunctionRegistry registry = FunctionRegistry.instance();
        List<FunctionRegistry.RegisteredFunction> functions = registry.list();
        ctx.getSource().sendSuccess(
                () -> Component.literal("已注册函数 " + functions.size() + " 个："), false);
        for (FunctionRegistry.RegisteredFunction fn : functions) {
            StringBuilder line = new StringBuilder("  ").append(fn.name())
                    .append(" [").append(fn.builtin() ? "builtin" : "mod:").append(fn.builtin() ? "" : fn.mod()).append("]")
                    .append(" - ").append(fn.description());
            ctx.getSource().sendSuccess(() -> Component.literal(line.toString()), false);
            for (com.yumo233.mcadb.api.Param param : fn.params()) {
                StringBuilder p = new StringBuilder("      ").append(param.name())
                        .append(" : ").append(param.type().wireName());
                if (!param.required()) {
                    p.append(" (可选, 默认 ").append(param.defaultValue()).append(")");
                }
                if (param.description() != null && !param.description().isBlank()) {
                    p.append(" - ").append(param.description());
                }
                ctx.getSource().sendSuccess(() -> Component.literal(p.toString()), false);
            }
        }
        return Command.SINGLE_SUCCESS;
    }

    private static int state(CommandContext<CommandSourceStack> ctx) {
        if (ScaffoldServer.server() == null) {
            ctx.getSource().sendFailure(Component.literal("没有世界（服务端还没起来）"));
            return 0;
        }
        Object result = ScaffoldServer.invokeFunction("mc.getWorldInfo", Map.of());
        ctx.getSource().sendSuccess(() -> Component.literal(JsonUtil.toJson(result)), false);
        return Command.SINGLE_SUCCESS;
    }

    private static int call(CommandContext<CommandSourceStack> ctx, String nameArg) {
        String name = ctx.getArgument(nameArg, String.class);
        String raw = rawJson(ctx);
        Map<String, Object> args = parseArgs(ctx, raw);
        if (args == null) {
            return 0;
        }
        Object result = ScaffoldServer.invokeFunction(name, args);
        ctx.getSource().sendSuccess(() -> Component.literal(JsonUtil.toJson(result)), false);
        return asSuccess(result);
    }

    private static int schedule(CommandContext<CommandSourceStack> ctx, String nameArg, String ticksArg, boolean repeating) {
        String name = ctx.getArgument(nameArg, String.class);
        int ticks = ctx.getArgument(ticksArg, Integer.class);
        String raw = rawJson(ctx);
        Map<String, Object> args = parseArgs(ctx, raw);
        if (args == null) {
            return 0;
        }
        ScaffoldScheduler scheduler = ScaffoldServer.scheduler();
        if (scheduler == null) {
            ctx.getSource().sendFailure(Component.literal("没有世界（服务端还没起来）"));
            return 0;
        }
        ScaffoldScheduler.ScheduleResult result = repeating
                ? scheduler.schedule(name, args, ticks, ticks)
                : scheduler.schedule(name, args, ticks);
        if (!result.ok()) {
            ctx.getSource().sendFailure(Component.literal("排程失败: " + result.error()));
            return 0;
        }
        String what = repeating ? "重复" : "一次性";
        ctx.getSource().sendSuccess(
                () -> Component.literal("已排" + what + "任务 id=" + result.id()
                        + " name=" + name + " ticks=" + ticks), false);
        return Command.SINGLE_SUCCESS;
    }

    private static int tasks(CommandContext<CommandSourceStack> ctx) {
        ScaffoldScheduler scheduler = ScaffoldServer.scheduler();
        List<ScaffoldScheduler.TaskInfo> tasks = scheduler == null ? List.of() : scheduler.list();
        if (tasks.isEmpty()) {
            ctx.getSource().sendSuccess(() -> Component.literal("当前没有定时任务"), false);
            return Command.SINGLE_SUCCESS;
        }
        ctx.getSource().sendSuccess(() -> Component.literal("定时任务 " + tasks.size() + " 个："), false);
        for (ScaffoldScheduler.TaskInfo task : tasks) {
            StringBuilder line = new StringBuilder("  id=").append(task.id())
                    .append(" name=").append(task.name())
                    .append(" delayTicks=").append(task.delayTicks())
                    .append(" intervalTicks=").append(task.intervalTicks())
                    .append(" remaining=").append(task.remainingTicks())
                    .append(" runs=").append(task.runs())
                    .append(" failures=").append(task.failures())
                    .append(argsText(task.args()));
            ctx.getSource().sendSuccess(() -> Component.literal(line.toString()), false);
        }
        return Command.SINGLE_SUCCESS;
    }

    private static int cancel(CommandContext<CommandSourceStack> ctx) {
        ScaffoldScheduler scheduler = ScaffoldServer.scheduler();
        if (scheduler == null) {
            ctx.getSource().sendFailure(Component.literal("没有世界（服务端还没起来）"));
            return 0;
        }
        String id = ctx.getArgument("id", String.class);
        if (scheduler.cancel(id)) {
            ctx.getSource().sendSuccess(() -> Component.literal("已取消任务 " + id), false);
            return Command.SINGLE_SUCCESS;
        }
        ctx.getSource().sendFailure(Component.literal("没有这个任务: " + id));
        return 0;
    }

    private static int http(CommandContext<CommandSourceStack> ctx) {
        String text = "本地 HTTP 服务：" + httpStatus();
        ctx.getSource().sendSuccess(() -> Component.literal(text), false);
        return Command.SINGLE_SUCCESS;
    }

    /** HTTP 服务当前状态（「/scaffold http」和「config」共用一句话，别两处各说各的）。 */
    private static String httpStatus() {
        String host = "127.0.0.1";
        int port = ScaffoldServer.httpPort();
        if (ScaffoldServer.isRunning() && ScaffoldServer.httpServer() != null) {
            return "http://" + host + ":" + port + "（运行中）";
        }
        return "没有启动（端口被占用或 enabled=false，游戏照常运行）";
    }

    /**
     * {@code /mcadb config}：配置文件到底在哪、现在生效的是什么、改完要不要重启。
     *
     * <p>文案全部由 {@link ScaffoldConfigReport} 生成（纯 java.nio，不碰 Minecraft，
     * 所以有纯 JVM 单测盯着），这里只负责取运行时值和眼下这一份快照。
     */
    private static int config(CommandContext<CommandSourceStack> ctx) {
        ScaffoldConfig.Snapshot snapshot = ScaffoldConfig.snapshot();
        ScaffoldConfigReport.Values values = new ScaffoldConfigReport.Values(
                snapshot.httpEnabled(),
                snapshot.httpPort(),
                snapshot.httpToken(),
                snapshot.schedulerMaxTasks(),
                snapshot.clientAutoConfirmExperimentalWorld(),
                snapshot.clientAutoDismissBlockingScreens());
        List<String> lines = new ArrayList<>(ScaffoldConfigReport.lines(FMLPaths.CONFIGDIR.get(), values));
        lines.add("[mc-adb] 本地 HTTP 服务：" + httpStatus());
        for (String line : lines) {
            ctx.getSource().sendSuccess(() -> Component.literal(line), false);
        }
        return Command.SINGLE_SUCCESS;
    }

    // ------------------------------------------------------------------
    // 小工具
    // ------------------------------------------------------------------

    /** 取可选的 {@code args} 参数原文；没写就返回 null（brigadier 对缺失参数抛异常）。 */
    private static String rawJson(CommandContext<CommandSourceStack> ctx) {
        try {
            return ctx.getArgument("args", String.class);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** JSON 解析失败时发一条错误消息并返回 null。 */
    private static Map<String, Object> parseArgs(CommandContext<CommandSourceStack> ctx, String raw) {
        if (raw == null || raw.isBlank()) {
            return Map.of();
        }
        try {
            Object plain = JsonUtil.toPlainJava(JsonUtil.parse(raw));
            if (plain instanceof Map<?, ?> map) {
                Map<String, Object> args = new java.util.LinkedHashMap<>();
                map.forEach((key, value) -> args.put(String.valueOf(key), value));
                return args;
            }
            throw new IllegalArgumentException("args must be a JSON object");
        } catch (Exception e) {
            ctx.getSource().sendFailure(Component.literal("参数 JSON 解析失败: " + e.getMessage()));
            return null;
        }
    }

    private static int asSuccess(Object result) {
        if (result instanceof Map<?, ?> map) {
            Object ok = map.get("ok");
            if (Boolean.FALSE.equals(ok)) {
                return 0;
            }
        }
        return Command.SINGLE_SUCCESS;
    }

    private static String argsText(Map<String, Object> args) {
        if (args == null || args.isEmpty()) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, Object> entry : args.entrySet()) {
            parts.add(entry.getKey() + "=" + entry.getValue());
        }
        return " args=" + String.join(", ", parts);
    }
}