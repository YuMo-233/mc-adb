package com.yumo233.mcadb.client;

import com.mojang.brigadier.CommandDispatcher;
import com.yumo233.mcadb.core.FunctionRegistry;
import com.yumo233.mcadb.core.ScaffoldServer;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.ClientCommandHandler;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.common.NeoForge;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 指令直通（spec §4.4）。
 * <p>
 * {@code POST /api/clientcommand} → {@link #run(String)}：先把整条指令派回<b>渲染线程</b>
 * 执行（{@code Minecraft#execute}），拿到结果再回给 HTTP 调用方。客户端指令被
 * {@link ClientCommandHandler} 收拾掉就记 {@code executed=client}；否则交给服务端
 * （{@code sendCommand}）记 {@code executed=server}，{@code ok} 只表示「派发完成」，
 * 服务端结果是异步回来的。
 * <p>
 * <b>为什么必须回渲染线程</b>：{@code /openconfig ...} 这类指令会在执行时创建并打开界面，
 * 界面初始化碰渲染系统 / OpenGL。以前直接在 HTTP 流线程上跑，日志抛
 * 「渲染系统被错误的线程调用」，界面初始化只做了一半，下一帧渲染回调拿到空对象，
 * 客户端直接崩。真人手敲没事，是因为键盘事件本来就在渲染线程上派发。
 * <p>
 * 这里刻意不用 {@code player.chat("/...")}：那会把内容写进聊天历史并触发聊天事件，
 * 而且服务端会把它当成普通文本再打回来。
 */
public final class ClientCommands {

    /** 等渲染线程执行指令的上限（毫秒）。超时不无限阻塞，直接回 {@code timeout}。 */
    private static final long CLIENT_THREAD_TIMEOUT_MILLIS = 5000L;

    private ClientCommands() {
    }

    /** 注册内置客户端指令（{@code RegisterClientCommandsEvent}，挂在主事件总线）。 */
    public static void register() {
        // RegisterClientCommandsEvent 继承的是 net.neoforged.bus.api.Event，
        // 不是 IModBusEvent，只能挂 NeoForge.EVENT_BUS（挂在 mod 总线会直接崩）。
        NeoForge.EVENT_BUS.addListener(ClientCommands::onRegisterClientCommands);
    }

    private static void onRegisterClientCommands(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(
                Commands.literal("mcadbclient")
                        .then(Commands.literal("ping").executes(ctx -> ping(ctx.getSource())))
                        .then(Commands.literal("status").executes(ctx -> status(ctx.getSource())))
                        // 缺陷 3 / Q6 的自测靶子：打开一个「自绘界面替身」，它的输入只走
                        // ScreenEvent（模拟 AUI 那类不在 Screen#charTyped / #mouseClicked 上的界面）
                        .then(Commands.literal("aui").executes(ctx -> openStandInScreen())));
    }

    private static int ping(CommandSourceStack source) {
        int count = ClientDebugState.incrementPing();
        source.sendSuccess(() -> Component.literal("[mcadb] 客户端指令通道正常"), false);
        ScaffoldServer.LOGGER.info("[mc-adb] 客户端指令执行成功：/mcadbclient ping（第 {} 次）", count);
        return count;
    }

    private static int status(CommandSourceStack source) {
        source.sendSuccess(() -> Component.literal(
                "[mcadb] 客户端指令通道正常，state=" + AiControl.snapshot().get("state")), false);
        return 0;
    }

    /** 打开 Q6 用的自绘界面替身（详见 {@link SelfDrawnTestScreen}）。 */
    private static int openStandInScreen() {
        Minecraft minecraft = Minecraft.getInstance();
        SelfDrawnTestScreen screen = new SelfDrawnTestScreen();
        minecraft.setScreen(screen);
        ScaffoldServer.LOGGER.info("[mc-adb] 客户端指令执行成功：/mcadbclient aui（自绘界面替身已打开）");
        return 1;
    }

    /**
     * 执行一条指令（可带前导 {@code /}）。
     *
     * @return {@code {ok:true, executed:"client"|"server", command:"..."}}；
     *         不在世界内返回 {@code {ok:false, error:"not_in_game"}}，
     *         渲染线程 5 秒没跑完返回 {@code {ok:false, error:"timeout"}}，
     *         客户端 / 服务端都不认识的指令返回 {@code {ok:false, error:"unknown_command"}}。
     */
    public static Map<String, Object> run(String rawCommand) {
        Minecraft minecraft = Minecraft.getInstance();
        String command = normalize(rawCommand);
        if (command.isEmpty()) {
            return error("empty command");
        }
        // 不在世界里时连客户端指令的 SourceStack 都建不出来（getSource() 取 Minecraft.player）
        if (minecraft.getConnection() == null) {
            return error("not_in_game");
        }
        if (ClientThread.isClientThread()) {
            return runOnClientThread(command);
        }
        CompletableFuture<Map<String, Object>> future = new CompletableFuture<>();
        minecraft.execute(() -> {
            try {
                future.complete(runOnClientThread(command));
            } catch (Throwable throwable) {
                future.completeExceptionally(throwable);
            }
        });
        try {
            return future.get(CLIENT_THREAD_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException timeoutException) {
            ScaffoldServer.LOGGER.warn("[mc-adb] 客户端指令 5 秒内没跑完，按超时返回：/{}", command);
            return error("timeout");
        } catch (ExecutionException executionException) {
            Throwable cause = executionException.getCause() == null ? executionException : executionException.getCause();
            return error("client command failed: " + FunctionRegistry.errorMessage(cause));
        } catch (InterruptedException interruptedException) {
            Thread.currentThread().interrupt();
            return error("interrupted");
        }
    }

    /** 真正的执行体，只在渲染线程上调。 */
    private static Map<String, Object> runOnClientThread(String command) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.getConnection() == null) {
            return error("not_in_game");
        }
        boolean handledByClient;
        try {
            handledByClient = ClientCommandHandler.runCommand(command);
        } catch (RuntimeException e) {
            // 客户端指令语法错误：交还服务端，不让调用方拿到 500
            ScaffoldServer.LOGGER.debug("[mc-adb] 客户端指令执行异常，尝试交给服务端：{}", e.getMessage());
            handledByClient = false;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        if (handledByClient) {
            out.put("executed", "client");
            out.put("command", command);
            return out;
        }
        if (!serverCommandExists(minecraft, command)) {
            return error("unknown_command");
        }
        try {
            minecraft.getConnection().sendCommand(command);
        } catch (RuntimeException e) {
            return error("send failed: " + FunctionRegistry.errorMessage(e));
        }
        out.put("executed", "server");
        out.put("command", command);
        return out;
    }

    /**
     * 服务端认不认得这条指令：客户端手里有一份服务端同步下来的指令表
     * （{@code ClientboundCommandsPacket} → {@code getCommands()}），只看第一个词有没有对应节点。
     * 指令表还没到手时不做判断，照旧发出去。
     */
    private static boolean serverCommandExists(Minecraft minecraft, String command) {
        String literal = firstWord(command);
        if (literal == null) {
            return false;
        }
        // 客户端指令（/mcadbclient 这类）不归服务端管。注意 getCommands() 是「服务端指令 + 客户端指令」
        // 的合并表（NeoForge 为了补全把两边并在一起了），不能只看它：ClientCommandHandler 自己没接住，
        // 说明这条客户端指令写错了，直接报 unknown_command，别丢给服务端再挨一句「未知指令」。
        CommandDispatcher<CommandSourceStack> clientDispatcher = ClientCommandHandler.getDispatcher();
        if (clientDispatcher != null && clientDispatcher.getRoot().getChild(literal) != null) {
            return false;
        }
        CommandDispatcher<SharedSuggestionProvider> dispatcher = minecraft.getConnection().getCommands();
        if (dispatcher == null || dispatcher.getRoot().getChildren().isEmpty()) {
            return true;
        }
        return dispatcher.getRoot().getChild(literal) != null;
    }

    private static String firstWord(String command) {
        int space = command.indexOf(' ');
        String head = space < 0 ? command : command.substring(0, space);
        return head.isBlank() ? null : head;
    }

    /** 去掉前导 {@code /} 和首尾空白。 */
    private static String normalize(String rawCommand) {
        String command = rawCommand == null ? "" : rawCommand.trim();
        while (command.startsWith("/")) {
            command = command.substring(1).trim();
        }
        return command;
    }

    private static Map<String, Object> error(String message) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", false);
        out.put("error", message);
        return out;
    }
}
