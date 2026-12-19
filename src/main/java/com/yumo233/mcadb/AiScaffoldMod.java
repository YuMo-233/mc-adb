package com.yumo233.mcadb;

import com.yumo233.mcadb.builtin.DiscoveryFunctions;
import com.yumo233.mcadb.builtin.FileTransferFunctions;
import com.yumo233.mcadb.builtin.ServerFunctions;
import com.yumo233.mcadb.builtin.WorldFunctions;
import com.yumo233.mcadb.command.ScaffoldCommand;
import com.yumo233.mcadb.config.ScaffoldConfig;
import com.yumo233.mcadb.config.ScaffoldConfigReport;
import com.yumo233.mcadb.core.FunctionRegistry;
import com.yumo233.mcadb.core.ScaffoldServer;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

/**
 * mc-adb —— Minecraft 版 ADB（Android Debug Bridge）。
 *
 * <p>这个模组本身不做玩法，只提供一套「AI 可调用的函数注册表」给别的模组复用：
 * 任何模组都可以把自己的功能注册进来，AI（或人）通过本地 HTTP 接口或游戏内
 * {@code /scaffold} 指令查状态、调函数、定时触发。
 *
 * <p>mod id 必须是 {@code mcadb}，且与 neoforge.mods.toml 里的 modId 一致。
 */
@Mod(AiScaffoldMod.MODID)
public final class AiScaffoldMod {

    /** 模组 id。 */
    public static final String MODID = "mcadb";
    /** 日志。 */
    public static final Logger LOGGER = LogUtils.getLogger();

    public AiScaffoldMod(IEventBus modEventBus, ModContainer modContainer) {
        // 配置：config/mcadb-common.toml（NeoForge 按 <modid>-common.toml 生成），端口 / 开关 / token / 任务上限
        modContainer.registerConfig(ModConfig.Type.COMMON, ScaffoldConfig.SPEC);

        // 别的模组在 FMLCommonSetupEvent 之前就能注册函数，所以内置函数在这里就注册好
        registerBuiltins();

        modEventBus.addListener(this::onCommonSetup);
        modEventBus.addListener(this::onConfigEvent);
        // @ScaffoldExpose 扫描必须等到「所有模组的类都能加载」之后，
        // 也就是 FMLLoadCompleteEvent（构造器阶段别人的类还 load 不出来）
        modEventBus.addListener(this::onLoadComplete);
        // RegisterCommandsEvent / 服务器生命周期都是游戏总线事件，不是 mod 总线
        NeoForge.EVENT_BUS.addListener(this::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(this::onServerStarting);
        NeoForge.EVENT_BUS.addListener(this::onServerStopping);

        // 客户端控制层：只在物理客户端初始化。专用服务器上这个分支不执行，
        // client 包里的类（引用 net.minecraft.client.*）永远不会被加载。
        if (net.neoforged.fml.loading.FMLEnvironment.dist == net.neoforged.api.distmarker.Dist.CLIENT) {
            com.yumo233.mcadb.client.AiscaffoldClient.init();
        }
    }

    /**
     * 注册内置函数。放在构造函数里而不是 common setup，是为了让客户端侧
     * （进世界前）也能看到完整的函数表。
     */
    private static void registerBuiltins() {
        FunctionRegistry registry = FunctionRegistry.instance();
        int before = registry.size();
        WorldFunctions.registerAll(registry);
        ServerFunctions.registerAll(registry);
        DiscoveryFunctions.registerAll(registry);
        FileTransferFunctions.registerAll(registry);
        LOGGER.info("mc-adb 内置函数注册完成，共 {} 个", registry.size() - before);
    }

    // ------------------------------------------------------------------
    // 事件接线
    // ------------------------------------------------------------------

    private void onCommonSetup(FMLCommonSetupEvent event) {
        // 配置文件到底在哪：物理客户端 / 专用服务端都会跑到这里，路径现取 FMLPaths.CONFIGDIR，
        // 不写死任何盘符或用户名。NeoForge 的 Config loading 在本事件之前已经完成
        // （CommonModLoader.begin 里 loadConfigs 先跑），所以这时 mcadb-common.toml 通常已经写出。
        LOGGER.info(ScaffoldConfigReport.startupLine(FMLPaths.CONFIGDIR.get()));
        LOGGER.info("mc-adb common setup 完成，已注册函数 {} 个", FunctionRegistry.instance().size());
    }

    /**
     * 加载收尾：此时所有模组的 ClassLoader 都就绪，
     * 可以安全地反射加载 {@code @ScaffoldExpose} 标注的方法了。
     */
    private void onLoadComplete(net.neoforged.fml.event.lifecycle.FMLLoadCompleteEvent event) {
        com.yumo233.mcadb.core.ExposeScanner.scan();
        // G42 自检：注解挂载完成之后，再手动注册同名函数，验证「覆盖而不是报错」
        ScaffoldSelfTest.registerManualOverrides();
    }

    /** 配置加载 / 重载完成后刷新运行时快照。 */
    private void onConfigEvent(ModConfigEvent event) {
        ScaffoldConfig.update(ScaffoldConfig.SPEC);
        ScaffoldConfig.Snapshot snapshot = ScaffoldConfig.snapshot();
        LOGGER.info("mc-adb 配置已生效：HTTP {} 端口 {} token {} maxTasks {}",
                snapshot.httpEnabled() ? "启用" : "关闭",
                snapshot.httpPort(),
                snapshot.httpToken().isEmpty() ? "未设置" : "已设置",
                snapshot.schedulerMaxTasks());
    }

    private void onRegisterCommands(RegisterCommandsEvent event) {
        ScaffoldCommand.register(event.getDispatcher());
        LOGGER.info("mc-adb 已注册 /scaffold 指令");
    }

    private void onServerStarting(ServerStartingEvent event) {
        ScaffoldServer.start(event.getServer());
    }

    private void onServerStopping(ServerStoppingEvent event) {
        ScaffoldServer.onServerStopping();
    }
}
