package com.yumo233.mcadb.core;

import com.yumo233.mcadb.api.ScaffoldResult;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 实例 run/ 目录内的文件读写（{@code mcadb push / pull / logcat} 的承载）。
 *
 * <p>纯 Java、不碰 Minecraft：路径校验、上限预算、信封构造都在这里，测试可以直接跑，
 * 不需要游戏环境。远端根固定是实例的 run/ 目录（客户端 / 服务端各自为
 * {@link com.yumo233.mcadb.client.ScreenRecorder#runRoot()} 返回的同一处）。
 */
public final class FileTransfer {

    /** 单文件上限 32MB（push / pull 一致）。 */
    public static final long MAX_FILE_BYTES = 32L * 1024 * 1024;

    /** logcat 一次最多取多少行。 */
    public static final int MAX_LOGCAT_LINES = 5000;

    private static final String HINT_PATH = "远端路径必须是相对实例 run/ 目录的相对路径，不能是绝对路径、不能含 .. 穿越";
    private static final String HINT_ARG = "先跑 mcadb help --json 看 push/pull/logcat 的参数";

    private FileTransfer() {
    }

    /** 路径越界等参数类失败。 */
    public static final class Rejected extends Exception {
        private final String code;
        private final String hint;

        Rejected(String code, String message, String hint) {
            super(message);
            this.code = code;
            this.hint = hint == null || hint.isBlank() ? HINT_PATH : hint;
        }

        public String code() {
            return code;
        }

        public String hint() {
            return hint;
        }
    }

    /**
     * 把远端相对路径解析成绝对路径。绝对路径、含 {@code ..} 的穿越、或解析后逃到 run/ 之外的，
     * 一律抛 {@link Rejected}（code {@code PATH_ESCAPE}）。
     */
    public static Path resolve(Path root, String remotePath) throws Rejected {
        if (remotePath == null || remotePath.isBlank()) {
            throw new Rejected("INVALID_ARGS", "path is required", HINT_ARG);
        }
        String text = remotePath.trim().replace('\\', '/');
        if (text.startsWith("/")) {
            throw new Rejected("PATH_ESCAPE", "absolute path is not allowed: " + remotePath, HINT_PATH);
        }
        for (String segment : text.split("/")) {
            if ("..".equals(segment)) {
                throw new Rejected("PATH_ESCAPE", "path traversal is not allowed: " + remotePath, HINT_PATH);
            }
        }
        if (Paths.get(text).isAbsolute()) {
            throw new Rejected("PATH_ESCAPE", "absolute path is not allowed: " + remotePath, HINT_PATH);
        }
        Path base = root.toAbsolutePath().normalize();
        Path target = base.resolve(text).normalize();
        if (!target.startsWith(base)) {
            throw new Rejected("PATH_ESCAPE", "path escapes the run directory: " + remotePath, HINT_PATH);
        }
        return target;
    }

    /** 把字节写到实例 run/ 下的相对路径；超预算或越界返回失败信封。 */
    public static Map<String, Object> push(Path root, String remotePath, byte[] data) {
        byte[] payload = data == null ? new byte[0] : data;
        if (payload.length > MAX_FILE_BYTES) {
            return CapabilityGateway.budgetExceeded("mcadb.filePush", payload.length, MAX_FILE_BYTES);
        }
        Path target;
        try {
            target = resolve(root, remotePath);
        } catch (Rejected rejected) {
            return FunctionRegistry.error(rejected.code(), rejected.getMessage(), rejected.hint());
        }
        try {
            Path parent = target.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.write(target, payload, StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("path", remotePath);
            out.put("bytes", payload.length);
            return out;
        } catch (IOException e) {
            return FunctionRegistry.error("IO_ERROR", "failed to write " + remotePath + ": " + e.getMessage(),
                    "检查实例 run/ 目录是否可写");
        }
    }

    /** 读实例 run/ 下的相对路径；成功回二进制，失败回信封。 */
    public static Object pull(Path root, String remotePath) {
        Path target;
        try {
            target = resolve(root, remotePath);
        } catch (Rejected rejected) {
            return FunctionRegistry.error(rejected.code(), rejected.getMessage(), rejected.hint());
        }
        try {
            if (!Files.isRegularFile(target)) {
                return FunctionRegistry.error("FILE_NOT_FOUND", "no such file: " + remotePath,
                        "先 mcadb logcat 或 mcadb pull 一个确实存在的相对路径");
            }
            long size = Files.size(target);
            if (size > MAX_FILE_BYTES) {
                return CapabilityGateway.budgetExceeded("mcadb.filePull", size, MAX_FILE_BYTES);
            }
            return ScaffoldResult.binary("application/octet-stream", Files.readAllBytes(target));
        } catch (IOException e) {
            return FunctionRegistry.error("IO_ERROR", "failed to read " + remotePath + ": " + e.getMessage(),
                    "检查实例 run/ 目录是否可读");
        }
    }

    /** 读实例 run/logs/latest.log 的末尾若干行。 */
    public static Map<String, Object> logcat(Path root, int lines) {
        int count = lines <= 0 ? 200 : Math.min(lines, MAX_LOGCAT_LINES);
        String relative = "logs/latest.log";
        Path target = root.toAbsolutePath().normalize().resolve(relative);
        try {
            if (!Files.isRegularFile(target)) {
                return FunctionRegistry.error("FILE_NOT_FOUND", "no such file: " + relative,
                        "先 mcadb launch --project . 跑过一次，再 mcadb logcat");
            }
            Deque<String> deque = new ArrayDeque<>(count);
            try (BufferedReader reader = Files.newBufferedReader(target, StandardCharsets.UTF_8)) {
                String line;
                while ((line = reader.readLine()) != null) {
                    deque.addLast(line);
                    if (deque.size() > count) {
                        deque.removeFirst();
                    }
                }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("path", relative);
            out.put("lines", deque.size());
            out.put("content", String.join("\n", deque));
            return out;
        } catch (IOException e) {
            return FunctionRegistry.error("IO_ERROR", "failed to read " + relative + ": " + e.getMessage(),
                    "检查实例 run/ 目录是否可读");
        }
    }
}
