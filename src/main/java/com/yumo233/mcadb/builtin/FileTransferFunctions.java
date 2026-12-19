package com.yumo233.mcadb.builtin;

import com.yumo233.mcadb.api.Param;
import com.yumo233.mcadb.api.ScaffoldApi;
import com.yumo233.mcadb.core.FileTransfer;
import com.yumo233.mcadb.core.FunctionRegistry;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import net.neoforged.fml.loading.FMLPaths;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 文件传输 / 日志读取具名函数（{@code mcadb.filePush} / {@code mcadb.filePull} / {@code mcadb.logcat}）。
 *
 * <p>纯 Java 文件 IO，路径都相对实例 run/ 目录（{@link #runRoot()}），越界直接拒绝。
 * CLI 的 {@code mcadb push/pull/logcat} 走 HTTP 端点 /api/fs/* 与 /api/logcat（直调本类静态方法，
 * 不依赖是否加载了世界）；这里注册到函数表是为了 {@code mcadb call} 与 {@code mcadb functions} 可见。
 * <p>注意：SERVER 作用域函数经 {@code mcadb call} 调用时，{@code ScaffoldServer.invokeFunction}
 * 会走 {@code callOnServerThread}，专用服务器没加载世界会返回 NOT_SUPPORTED（no world loaded）；
 * 这时改用 HTTP 端点即可。
 */
public final class FileTransferFunctions {

    private static final Logger LOGGER = LoggerFactory.getLogger(FileTransferFunctions.class);

    private FileTransferFunctions() {
    }

    /** 实例 run/ 目录根。客户端与专用服务端各取自己所在实例的 gamdir。 */
    public static Path runRoot() {
        return FMLPaths.GAMEDIR.get().toAbsolutePath().normalize();
    }

    public static void registerAll(FunctionRegistry registry) {
        ScaffoldApi.registerBuiltin("mcadb.filePush",
                "把文本内容写到实例 run/ 目录内（相对路径，越界拒绝），单文件上限 32MB",
                List.of(Param.stringParam("path"), Param.stringParam("data")),
                args -> {
                    String path = (String) args.get("path");
                    String data = (String) args.get("data");
                    byte[] bytes = data == null ? new byte[0] : data.getBytes(StandardCharsets.UTF_8);
                    return FileTransfer.push(runRoot(), path, bytes);
                });

        ScaffoldApi.registerBuiltin("mcadb.filePull",
                "从实例 run/ 目录内读取相对路径文件（越界拒绝），上限 32MB",
                List.of(Param.stringParam("path")),
                args -> {
                    String path = (String) args.get("path");
                    return FileTransfer.pull(runRoot(), path);
                });

        ScaffoldApi.registerBuiltin("mcadb.logcat",
                "读实例 run/logs/latest.log 末尾若干行（默认 200，最多 5000）",
                List.of(Param.intParam("lines", 200)),
                args -> {
                    Integer lines = (Integer) args.get("lines");
                    int count = lines == null ? 200 : lines;
                    return FileTransfer.logcat(runRoot(), count);
                });
    }
}
