package com.yumo233.mcadb.config;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 「配置文件在哪 / 现在生效的是什么」的纯文本报告。
 *
 * <p>这个类刻意不 import 任何 Minecraft / NeoForge 类型：路径由调用方传进来
 * （游戏里是 {@code FMLPaths.CONFIGDIR.get()}，单元测试里是临时目录），
 * 这样纯 JVM 单测就能把每一行文案都断言一遍。
 *
 * <p>文件名为什么带 {@code -common} 后缀：NeoForge 按
 * {@code <modid>-<ModConfig.Type小写>.toml} 落配置文件，
 * 本模组 modid = {@code mcadb}、注册的是 {@code ModConfig.Type.COMMON}，
 * 所以真实文件名就是 {@code mcadb-common.toml}（见
 * {@link com.yumo233.mcadb.AiScaffoldMod} 构造器里的 {@code registerConfig}）。
 */
public final class ScaffoldConfigReport {

    /**
     * 配置文件名。写死在常量里，避免代码、日志、指令、README 各写各的再次对不上。
     */
    public static final String FILE_NAME = "mcadb-common.toml";

    private ScaffoldConfigReport() {
    }

    /**
     * 报告里要展示的开关生效值。字段顺序和 {@code mcadb-common.toml}
     * 里的配置段一一对应，方便人对着文件看。
     */
    public record Values(boolean httpEnabled, int httpPort, String httpToken, int schedulerMaxTasks,
                         boolean autoConfirmExperimentalWorld,
                         boolean autoDismissBlockingScreens) {
    }

    /** 配置文件目录的绝对路径（展开用户目录 / 相对路径后再规范化）。 */
    public static Path dir(Path configDir) {
        return configDir.toAbsolutePath().normalize();
    }

    /**
     * 本模组配置文件的绝对路径：{@code <configDir>/mcadb-common.toml}。
     */
    public static Path configFile(Path configDir) {
        return dir(configDir).resolve(FILE_NAME);
    }

    /**
     * 启动时打的那一行（服务端 / 专用服务端 / 客户端都打）。
     * 此时 NeoForge 的 Config loading 早就跑完了，所以文件通常已经写出，
     * 没写出也照实说，不打哑谜。
     */
    public static String startupLine(Path configDir) {
        return "[mc-adb] 配置文件目录：" + dir(configDir) + "，" + FILE_NAME + "："
                + configFile(configDir) + existenceSuffix(configDir);
    }

    /**
     * {@code /mcadb config} 的完整输出，一行一条。
     */
    public static List<String> lines(Path configDir, Values values) {
        Path file = configFile(configDir);
        List<String> out = new ArrayList<>();

        out.add("[mc-adb] 配置文件目录：" + dir(configDir));
        out.add("[mc-adb] 配置文件：" + file + "（"
                + (Files.isRegularFile(file) ? "存在" : "不存在，NeoForge 会在启动时按默认值写出") + "）");
        out.add("[mc-adb] 文件名固定是 " + FILE_NAME + "（带 -common 后缀，别去找不带后缀的那份）。");

        out.add("[mc-adb] 生效值 [http]：enabled=" + on(values.httpEnabled())
                + "，port=" + values.httpPort()
                + "，token=" + tokenText(values.httpToken()));
        out.add("[mc-adb] 生效值 [scheduler]：maxTasks=" + values.schedulerMaxTasks());
        out.add("[mc-adb] 生效值 [client]：autoConfirmExperimentalWorld=" + on(values.autoConfirmExperimentalWorld())
                + "，autoDismissBlockingScreens=" + on(values.autoDismissBlockingScreens()));

        out.add("[mc-adb] 改完怎么生效：保存文件即可，不用手动 /reload —— NeoForge 监听到文件变化会自己重载，");
        out.add("[mc-adb]             上面这些开关都是每次使用时现读快照，重载完立刻生效。");
        out.add("[mc-adb]             只有 [http] 的 port / token / enabled 需要重启客户端或服务端：");
        out.add("[mc-adb]             HTTP 服务在启动阶段才拉起，端口在那一步绑死 127.0.0.1，token 也是那时读的。");
        return out;
    }

    private static String existenceSuffix(Path configDir) {
        return Files.isRegularFile(configFile(configDir)) ? "（已存在）" : "（尚未生成）";
    }

    private static String on(boolean value) {
        return value ? "true" : "false";
    }

    private static String tokenText(String token) {
        if (token == null || token.isBlank()) {
            return "空（不鉴权，本机工具随便调）";
        }
        return "已设置（非空，请求要带 X-Scaffold-Token 头）";
    }
}
