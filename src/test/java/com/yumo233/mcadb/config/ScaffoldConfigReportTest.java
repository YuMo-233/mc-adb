package com.yumo233.mcadb.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ScaffoldConfigReport} 的单测：不启动 MC，纯临时目录。
 *
 * <p>盯的是 {@code /mcadb config} 的实际输出——这条指令的每一行都由这个类生成，
 * 所以这里断言的就是玩家在游戏里看到的那几行。重点是别再让人照着文档去找
 * 一个不存在的配置文件名。
 */
class ScaffoldConfigReportTest {

    /** 面板用的典型值：HTTP 开着、端口默认、token 空、两个客户端开关都开。 */
    private static final ScaffoldConfigReport.Values OPEN = new ScaffoldConfigReport.Values(
            true, 25599, "", 1000, true, true);

    @TempDir
    Path tmp;

    @Test
    @DisplayName("配置文件路径落在配置目录下的 mcadb-common.toml")
    void configFileResolvesUnderConfigDir() {
        Path file = ScaffoldConfigReport.configFile(tmp);

        assertTrue(file.isAbsolute(), "报告里的路径必须是绝对路径，实际：" + file);
        assertEquals(ScaffoldConfigReport.dir(tmp).resolve("mcadb-common.toml"), file);
        assertEquals("mcadb-common.toml", file.getFileName().toString());
    }

    @Test
    @DisplayName("config 指令输出里必须有真实文件名 mcadb-common.toml")
    void outputMentionsRealFileName() {
        String text = joined(ScaffoldConfigReport.lines(tmp, OPEN));

        assertTrue(text.contains("mcadb-common.toml"),
                "config 指令输出必须含 mcadb-common.toml，实际：\n" + text);
        assertTrue(text.contains(tmp.toAbsolutePath().normalize().toString()),
                "config 指令输出必须含配置目录绝对路径，实际：\n" + text);
    }

    @Test
    @DisplayName("文件不存在 / 存在两种状态都要照实说")
    void outputReportsFileExistence() throws IOException {
        String missing = joined(ScaffoldConfigReport.lines(tmp, OPEN));
        assertTrue(missing.contains("不存在"), "文件还没写出时要说不存在，实际：\n" + missing);

        Files.createFile(ScaffoldConfigReport.configFile(tmp));
        String present = joined(ScaffoldConfigReport.lines(tmp, OPEN));
        assertTrue(present.contains("（存在）"), "文件写出后要说存在，实际：\n" + present);
        assertFalse(present.contains("不存在"), "文件写出后不该再说「不存在」，实际：\n" + present);
    }

    @Test
    @DisplayName("各开关的生效值逐项打出来")
    void outputShowsEffectiveValues() {
        ScaffoldConfigReport.Values mixed = new ScaffoldConfigReport.Values(
                false, 25621, "", 42, false, true);
        String text = joined(ScaffoldConfigReport.lines(tmp, mixed));

        assertTrue(text.contains("enabled=false"), "实际：\n" + text);
        assertTrue(text.contains("port=25621"), "实际：\n" + text);
        assertTrue(text.contains("maxTasks=42"), "实际：\n" + text);
        assertTrue(text.contains("autoConfirmExperimentalWorld=false"), "实际：\n" + text);
        assertTrue(text.contains("autoDismissBlockingScreens=true"), "实际：\n" + text);
        assertTrue(text.contains("token=空"), "空 token 要写「空」而不是留白，实际：\n" + text);
    }

    @Test
    @DisplayName("token 设了就只说「已设置」，不能把明文打到聊天栏")
    void outputNeverPrintsTokenValue() {
        ScaffoldConfigReport.Values withToken = new ScaffoldConfigReport.Values(
                true, 25599, "s3cr3t-token", 1000, true, true);
        String text = joined(ScaffoldConfigReport.lines(tmp, withToken));

        assertTrue(text.contains("已设置"), "实际：\n" + text);
        assertFalse(text.contains("s3cr3t-token"), "token 明文不许出现在指令输出里，实际：\n" + text);
    }

    @Test
    @DisplayName("要写清楚哪些改动需要重启")
    void outputExplainsRestartRequirement() {
        String text = joined(ScaffoldConfigReport.lines(tmp, OPEN));

        assertTrue(text.contains("重启"), "必须告诉玩家什么情况下要重启，实际：\n" + text);
        assertTrue(text.contains("[http]"), "要指出 [http] 那一段是重启项，实际：\n" + text);
        assertTrue(text.contains("port"), "要指出端口是重启项，实际：\n" + text);
    }

    @Test
    @DisplayName("启动日志那一行同时含目录、绝对路径和文件名")
    void startupLineHasDirAndAbsoluteFile() throws IOException {
        String before = ScaffoldConfigReport.startupLine(tmp);
        assertTrue(before.contains(tmp.toAbsolutePath().normalize().toString()), "实际：" + before);
        assertTrue(before.contains(ScaffoldConfigReport.configFile(tmp).toString()), "实际：" + before);
        assertTrue(before.contains("mcadb-common.toml"), "实际：" + before);
        assertTrue(before.contains("尚未生成"), "文件不在时要照实说，实际：" + before);

        Files.createFile(ScaffoldConfigReport.configFile(tmp));
        String after = ScaffoldConfigReport.startupLine(tmp);
        assertTrue(after.contains("已存在"), "文件在时要照实说，实际：" + after);
    }

    private static String joined(List<String> lines) {
        assertFalse(lines.isEmpty(), "报告不该是空的");
        return String.join("\n", lines);
    }
}
