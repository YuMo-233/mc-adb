package com.yumo233.mcadb.instance;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 跨进程共享的实例注册表（spec §十二）。
 *
 * <p>每个 mcadb 进程启动时往 {@code %APPDATA%/mcadb/instances.json} 写一条记录，
 * 退出时删掉；{@code mcadb devices} 读这个文件列出全部实例，{@code mcadb -s <id> <cmd>}
 * 按 id 转发到对应端口。
 *
 * <p>记录形如：
 * <pre>{@code
 * {"id":"Steve","port":25599,"side":"client","world":"scaffold测试","player":"Steve",
 *  "startedAt":1731234567890,"pid":12345}
 * }</pre>
 *
 * <p>并发：同进程用类锁串行化，跨进程用 {@code instances.lock} 上的
 * {@link FileLock} 串行化；写入走「临时文件 + ATOMIC_MOVE」防撕裂，读到的永远是完整 JSON。
 *
 * <p><b>只本地</b>：注册表里只有 127.0.0.1 上的端口，不涉及任何网络暴露。
 */
public final class InstanceRegistry {

    private static final Logger LOGGER = LoggerFactory.getLogger("mc-adb");

    /** 文件名（spec 指定）。 */
    public static final String FILE_NAME = "instances.json";
    private static final String LOCK_NAME = "instances.lock";
    private static final String TMP_NAME = "instances.json.tmp";

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    /** 同进程串行化（FileLock 在同一 JVM 内不可重入，靠这把锁兜住）。 */
    private static final Object MONITOR = new Object();

    /** 本进程写入的 id，用于退出时精确摘除。 */
    private static volatile String selfId;
    private static volatile long selfPid = ProcessHandle.current().pid();

    private InstanceRegistry() {
    }

    // ------------------------------------------------------------------
    // 路径
    // ------------------------------------------------------------------

    /**
     * 注册表目录：{@code -Dmcadb.home} &gt; 平台默认。
     *
     * <ul>
     *   <li>Windows：{@code %APPDATA%/mcadb}</li>
     *   <li>macOS：{@code ~/Library/Application Support/mcadb}</li>
     *   <li>其它（Linux）：{@code $XDG_CONFIG_HOME/mcadb}，没有就用 {@code ~/.config/mcadb}</li>
     * </ul>
     */
    public static Path home() {
        String override = System.getProperty("mcadb.home");
        if (override != null && !override.isBlank()) {
            return Path.of(override.trim());
        }
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        if (os.contains("win")) {
            String appData = System.getenv("APPDATA");
            if (appData == null || appData.isBlank()) {
                appData = System.getProperty("user.home") + "\\AppData\\Roaming";
            }
            return Path.of(appData, "mcadb");
        }
        if (os.contains("mac")) {
            return Path.of(System.getProperty("user.home"), "Library", "Application Support", "mcadb");
        }
        String xdg = System.getenv("XDG_CONFIG_HOME");
        if (xdg != null && !xdg.isBlank()) {
            return Path.of(xdg, "mcadb");
        }
        return Path.of(System.getProperty("user.home"), ".config", "mcadb");
    }

    /** {@code instances.json} 的完整路径。 */
    public static Path registryFile() {
        return home().resolve(FILE_NAME);
    }

    // ------------------------------------------------------------------
    // id 规则（§12）
    // ------------------------------------------------------------------

    /**
     * 实例 id：玩家登录名 &gt; 世界名 &gt; {@code pid-<pid>}。
     * 客户端传玩家名（{@code Minecraft.getInstance().getUser().getName()}），
     * 专用服务器传世界名。
     */
    public static String idFor(String player, String world) {
        if (player != null && !player.isBlank()) {
            return player.trim();
        }
        if (world != null && !world.isBlank()) {
            return world.trim();
        }
        return "pid-" + ProcessHandle.current().pid();
    }

    // ------------------------------------------------------------------
    // 写
    // ------------------------------------------------------------------

    /**
     * 写入 / 更新本进程的条目。同一 id + 同一端口已存在则原地更新，避免重复。
     *
     * @return 最终写进去的 id（撞名时可能被加了 {@code -<pid>} 后缀）
     */
    public static String upsert(String id, int port, String side, String world, String player) {
        String effectiveId = id == null || id.isBlank() ? "pid-" + selfPid : id.trim();
        synchronized (MONITOR) {
            try {
                Files.createDirectories(home());
            } catch (IOException e) {
                LOGGER.warn("[mc-adb] 无法创建实例注册表目录 {}：{}", home(), e.getMessage());
                return effectiveId;
            }
            try (FileChannel lockChannel = openLockChannel()) {
                FileLock lock = lockChannel == null ? null : tryLock(lockChannel);
                try {
                    List<Entry> entries = readUnlocked();
                    long now = System.currentTimeMillis();

                    // 1) 清掉死进程 / 自己端口的旧记录
                    entries.removeIf(e -> e.pid != selfPid && !isAlive(e.pid));
                    entries.removeIf(e -> e.port == port || (e.pid == selfPid && !effectiveId.equals(e.id)));

                    // 2) id 撞名：别的活着的实例已经用了这个名字，就加 pid 后缀
                    String finalId = effectiveId;
                    boolean taken = entries.stream().anyMatch(e -> effectiveId.equals(e.id));
                    if (taken) {
                        finalId = effectiveId + "-" + selfPid;
                        LOGGER.warn("[mc-adb] 实例 id '{}' 已被占用（同名玩家/世界），改用 '{}' 区分。",
                                effectiveId, finalId);
                    }

                    entries.add(new Entry(finalId, port, side, world, player, now, selfPid));
                    writeUnlocked(entries);
                    selfId = finalId;
                    LOGGER.info("[mc-adb] 已登记实例 '{}'（port={}, side={}）→ {}", finalId, port, side, registryFile());
                    return finalId;
                } finally {
                    releaseQuietly(lock);
                }
            } catch (IOException e) {
                LOGGER.warn("[mc-adb] 写实例注册表失败：{}", e.getMessage());
                return effectiveId;
            }
        }
    }

    /**
     * 摘掉本进程的条目（退出时调用）。不存在也算成功。
     *
     * @return 是否有东西被删掉
     */
    public static boolean unregister() {
        synchronized (MONITOR) {
            Path file = registryFile();
            if (!Files.exists(file)) {
                return false;
            }
            try (FileChannel lockChannel = openLockChannel()) {
                FileLock lock = lockChannel == null ? null : tryLock(lockChannel);
                try {
                    List<Entry> entries = readUnlocked();
                    boolean removed = entries.removeIf(e -> e.pid == selfPid);
                    writeUnlocked(entries);
                    return removed;
                } finally {
                    releaseQuietly(lock);
                }
            } catch (IOException e) {
                LOGGER.warn("[mc-adb] 清理实例注册表失败：{}", e.getMessage());
                return false;
            }
        }
    }

    // ------------------------------------------------------------------
    // 读
    // ------------------------------------------------------------------

    /**
     * 读出全部活着的实例（顺手过滤掉 pid 已死的残留条目）。
     * 文件不存在 / 内容坏掉时返回空列表，绝不抛异常 —— 调用方是 HTTP 接口，不能崩。
     */
    public static List<Entry> readAll() {
        synchronized (MONITOR) {
            List<Entry> entries = readUnlocked();
            entries.removeIf(e -> !isAlive(e.pid));
            return entries;
        }
    }

    /** 原始快照（不过滤死进程），给排查问题用。 */
    public static List<Entry> readRaw() {
        synchronized (MONITOR) {
            return readUnlocked();
        }
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    private static List<Entry> readUnlocked() {
        Path file = registryFile();
        if (!Files.exists(file)) {
            return new ArrayList<>();
        }
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            if (text.isBlank()) {
                return new ArrayList<>();
            }
            JsonElement parsed = JsonParser.parseString(text);
            if (!parsed.isJsonArray()) {
                return new ArrayList<>();
            }
            JsonArray array = parsed.getAsJsonArray();
            List<Entry> entries = new ArrayList<>(array.size());
            for (JsonElement element : array) {
                if (!element.isJsonObject()) {
                    continue;
                }
                JsonObject object = element.getAsJsonObject();
                String id = getString(object, "id");
                if (id == null || id.isBlank()) {
                    continue;
                }
                entries.add(new Entry(
                        id,
                        getInt(object, "port", 0),
                        getString(object, "side"),
                        getString(object, "world"),
                        getString(object, "player"),
                        getLong(object, "startedAt", 0L),
                        getLong(object, "pid", -1L)));
            }
            return entries;
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[mc-adb] 读实例注册表失败（当成空的继续）：{}", e.getMessage());
            return new ArrayList<>();
        }
    }

    private static void writeUnlocked(List<Entry> entries) throws IOException {
        Path file = registryFile();
        Path tmp = home().resolve(TMP_NAME);
        JsonArray array = new JsonArray();
        for (Entry e : entries) {
            JsonObject object = new JsonObject();
            object.addProperty("id", e.id);
            object.addProperty("port", e.port);
            object.addProperty("side", e.side == null ? "unknown" : e.side);
            if (e.world != null) {
                object.addProperty("world", e.world);
            }
            if (e.player != null) {
                object.addProperty("player", e.player);
            }
            object.addProperty("startedAt", e.startedAt);
            object.addProperty("pid", e.pid);
            array.add(object);
        }
        String text = GSON.toJson(array) + System.lineSeparator();
        Files.writeString(tmp, text, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            // 极少数文件系统不支持原子 rename，退化成普通覆盖（内容依然完整，只是理论上可能被读到半截）
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static FileChannel openLockChannel() {
        try {
            return FileChannel.open(home().resolve(LOCK_NAME),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        } catch (IOException e) {
            LOGGER.warn("[mc-adb] 打不开锁文件（退化为单进程串行）：{}", e.getMessage());
            return null;
        }
    }

    private static FileLock tryLock(FileChannel channel) {
        try {
            return channel.lock();
        } catch (IOException e) {
            LOGGER.warn("[mc-adb] 抢实例注册表文件锁失败（继续写，可能和别人竞争）：{}", e.getMessage());
            return null;
        }
    }

    private static void releaseQuietly(FileLock lock) {
        if (lock == null) {
            return;
        }
        try {
            lock.release();
        } catch (IOException ignored) {
            // 释放失败无所谓，进程退出时 OS 会兜底
        }
    }

    private static boolean isAlive(long pid) {
        if (pid <= 0) {
            return false;
        }
        if (pid == selfPid) {
            return true;
        }
        return ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
    }

    private static String getString(JsonObject object, String key) {
        JsonElement e = object.get(key);
        return e == null || e.isJsonNull() ? null : e.getAsString();
    }

    private static int getInt(JsonObject object, String key, int fallback) {
        try {
            JsonElement e = object.get(key);
            return e == null || e.isJsonNull() ? fallback : e.getAsInt();
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    private static long getLong(JsonObject object, String key, long fallback) {
        try {
            JsonElement e = object.get(key);
            return e == null || e.isJsonNull() ? fallback : e.getAsLong();
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    /** 一条实例记录。 */
    public static final class Entry {
        public final String id;
        public final int port;
        public final String side;
        public final String world;
        public final String player;
        public final long startedAt;
        public final long pid;

        Entry(String id, int port, String side, String world, String player, long startedAt, long pid) {
            this.id = id;
            this.port = port;
            this.side = side;
            this.world = world;
            this.player = player;
            this.startedAt = startedAt;
            this.pid = pid;
        }

        /** 给 {@code /api/instances} 用。 */
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("id", id);
            map.put("port", port);
            map.put("side", side);
            map.put("world", world);
            map.put("player", player);
            map.put("startedAt", startedAt);
            map.put("pid", pid);
            map.put("alive", isAlive(pid));
            return map;
        }

        @Override
        public String toString() {
            return id + " (port=" + port + ", side=" + side + ", pid=" + pid + ")";
        }
    }
}
