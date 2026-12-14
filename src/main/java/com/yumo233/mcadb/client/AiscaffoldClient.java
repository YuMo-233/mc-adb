package com.yumo233.mcadb.client;

import com.yumo233.mcadb.core.ScaffoldServer;
import net.minecraft.client.Minecraft;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.GameShuttingDownEvent;

/**
 * 客户端控制层入口。
 * <p>
 * <b>只在物理客户端加载</b>：common 代码（{@code AiScaffoldMod}）只在
 * {@code FMLEnvironment.dist == Dist.CLIENT} 时才引用本类，专用服务器不会碰它，
 * 因此不会出现 {@code NoClassDefFoundError: net/minecraft/client/...}。
 */
public final class AiscaffoldClient {

    private static boolean initialized;
    private static boolean httpKickstarted;

    private AiscaffoldClient() {
    }

    /** 由 {@code AiScaffoldMod} 在构造器里按 dist 调用一次。 */
    public static synchronized void init() {
        if (initialized) {
            return;
        }
        initialized = true;
        int count = ClientFunctions.registerAll();
        // 客户端作用域函数的执行线程：HTTP/指令线程 → 流线程 → （按需）客户端线程
        ScaffoldServer.setClientBridge(ClientThread::callLong);
        ScaffoldServer.setClientStateProvider(ClientState::build);
        ScaffoldServer.setInstanceSide("client");

        // 截图必须在同一个帧事件里最先跑（HIGHEST），接管按钮最后画（LOWEST），
        // 这样 /api/screen/shot 抓到的帧缓冲里没有接管按钮（G22）。
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, ScreenshotCapture::onRenderFrame);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, TakeoverOverlay::onRenderFrame);

        // 接管状态机：人类输入拦截 + 每 tick 收尾
        NeoForge.EVENT_BUS.addListener(AiControl::onClientTick);
        NeoForge.EVENT_BUS.addListener(AiControl::onMouseButtonPre);
        NeoForge.EVENT_BUS.addListener(AiControl::onKey);
        NeoForge.EVENT_BUS.addListener(AiControl::onMouseScroll);
        NeoForge.EVENT_BUS.addListener(AiControl::onScreenOpening);
        NeoForge.EVENT_BUS.addListener(AiControl::onScreenKeyPressed);
        NeoForge.EVENT_BUS.addListener(AiControl::onScreenKeyReleased);
        NeoForge.EVENT_BUS.addListener(AiControl::onScreenCharTyped);
        NeoForge.EVENT_BUS.addListener(AiControl::onScreenMouseButtonPressed);
        NeoForge.EVENT_BUS.addListener(AiControl::onScreenMouseButtonReleased);
        NeoForge.EVENT_BUS.addListener(AiControl::onScreenMouseDragged);
        NeoForge.EVENT_BUS.addListener(AiControl::onScreenMouseScrolled);

        NeoForge.EVENT_BUS.addListener(AiscaffoldClient::onClientTick);
        NeoForge.EVENT_BUS.addListener(AiscaffoldClient::onScreenInit);
        NeoForge.EVENT_BUS.addListener(AiscaffoldClient::onLoggingIn);
        NeoForge.EVENT_BUS.addListener(AiscaffoldClient::onLoggingOut);
        NeoForge.EVENT_BUS.addListener(AiscaffoldClient::onShuttingDown);

        // 内置客户端指令 /mcadbclient ping|status（指令直通自测靶子）
        ClientCommands.register();

        // 记录玩家自己的「失焦自动暂停」设置，再进 tick 循环。
        // 这时候 Minecraft 实例可能还没建出来（mod 构造早于 Minecraft 构造），
        // 那就由 enforceNoPauseOnLostFocus() 在第一个 tick 补记——顺序永远是
        // 「先记录原值，再压成 false」，退出时才能还原回去。
        AiControl.rememberPauseOnLostFocus(Minecraft.getInstance());
        AiControl.enforceNoPauseOnLostFocus();
        ScaffoldServer.LOGGER.info("[mc-adb] 客户端控制层就绪：{} 个 client.* 函数，AI 接管层已挂载", count);
    }

    /**
     * 第一次有界面初始化时拉起 HTTP。放在这里而不是构造器里，是因为此时
     * {@code config/mcadb-common.toml} 一定已经加载完，端口/token 都是用户配置的值。
     */
    private static void onScreenInit(ScreenEvent.Init.Post event) {
        if (httpKickstarted) {
            return;
        }
        httpKickstarted = true;
        ScaffoldServer.ensureStarted();
        refreshPlayerIdentity();
    }

    /** 每 tick 收尾：确认失焦不暂停（G19）等常驻约束。 */
    private static void onClientTick(ClientTickEvent.Post event) {
        AiControl.enforceNoPauseOnLostFocus();
    }

    private static void onLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        refreshPlayerIdentity();
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.getCurrentServer() != null) {
            ScaffoldServer.setInstanceWorld(minecraft.getCurrentServer().name);
        }
    }

    private static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        ScaffoldServer.setInstanceWorld(null);
        refreshPlayerIdentity();
    }

    private static void onShuttingDown(GameShuttingDownEvent event) {
        // NeoForge 21.1 没有 ClientStoppingEvent / FMLClientStoppingEvent，
        // 客户端退出统一走 GameShuttingDownEvent（由 Minecraft.stop() 在关窗时抛出），
        // 这就是「Minecraft 的 onClose 路径」。
        // 先把玩家自己的 pauseOnLostFocus 还原回去，再停服务（G31）。
        AiControl.restorePauseOnLostFocusOnExit();
        ScaffoldServer.stopAll();
    }

    /** 实例 id 用登录的 Minecraft 账号名（spec §12）。 */
    private static void refreshPlayerIdentity() {
        ScaffoldServer.setInstancePlayer(Minecraft.getInstance().getUser().getName());
    }
}