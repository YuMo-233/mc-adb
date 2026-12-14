package com.yumo233.mcadb.builtin;

import com.yumo233.mcadb.api.Param;
import com.yumo233.mcadb.api.ScaffoldApi;
import com.yumo233.mcadb.api.Scope;
import com.yumo233.mcadb.core.FunctionRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.server.ServerLifecycleHooks;
import net.neoforged.neoforgespi.language.IModInfo;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * 发现层：这局到底装了什么（对齐 adb 的 {@code pm list packages} / {@code dumpsys -l}）。
 *
 * <p>两个纯只读函数：
 * <ul>
 *   <li>{@code mc.mods}：已加载模组清单 + 每个模组的脚手架函数 + 非原版注册表条目计数。</li>
 *   <li>{@code mc.registry}：按模组/类型查注册表条目（默认只给统计，{@code full=1} 才给全名）。</li>
 * </ul>
 *
 * <h3>线程与副作用</h3>
 * 不碰世界、不 tick、不改任何状态。{@link ModList} 与 {@link BuiltInRegistries} 都是
 * 只读静态数据，任何线程都能查；只有 {@link RegistryAccess} 那一支要看当前侧。
 *
 * <h3>为什么标题界面也能用</h3>
 * 这两个函数在客户端注册成 {@link Scope#CLIENT}、专用服务器注册成 {@link Scope#SERVER}，
 * 不要求世界加载。特别地：<b>绝不</b>去碰 {@code Minecraft.getSingleplayerServer()}
 * （标题界面上它是 null，v1 就是栽在这上面 NPE 的，见 docs/reports/v1-implementation.md 第七节）。
 */
public final class DiscoveryFunctions {

    /** 内置函数（{@code mc.*}）归到这条模组上，不冒充别人的前缀。 */
    private static final String BUILTIN_PREFIX = "mc";
    private static final String BUILTIN_OWNER = "mcadb";

    private DiscoveryFunctions() {
    }

    public static void registerAll(FunctionRegistry registry) {
        // 发现层不依赖世界，所以按当前侧注册即可：客户端走客户端流线程，专用服走服务端线程。
        Scope scope = FMLEnvironment.dist.isClient() ? Scope.CLIENT : Scope.SERVER;

        ScaffoldApi.registerBuiltin("mc.mods",
                "列出这局加载的全部模组（含 minecraft / mcadb），以及每个模组注册的脚手架函数和非原版注册表条目计数",
                List.of(),
                args -> mods(), scope);

        ScaffoldApi.registerBuiltin("mc.registry",
                "查某个模组在注册表里的条目：默认只给总数和若干样例，full=1 才返回全部名字；type 缺省时列出该模组所有非原版类型",
                List.of(
                        Param.stringParam("mod"),
                        Param.stringParam("type", ""),
                        Param.intParam("limit", 20),
                        Param.boolParam("full", false)),
                args -> registry(args), scope);
    }

    // ==================================================================
    // mc.mods
    // ==================================================================

    private static Map<String, Object> mods() {
        Map<String, List<String>> functionsByPrefix = functionsByPrefix();

        // 注册表条目按 namespace 预统计一次，所有模组共用
        Map<String, Map<String, Integer>> counts = countsByNamespace(new LinkedHashMap<>(registries()));

        ModList modList = ModList.get();
        List<IModInfo> infos = modList == null ? List.of() : modList.getMods();

        List<Map<String, Object>> mods = new ArrayList<>();
        for (IModInfo info : infos) {
            String id = info.getModId();
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("id", id);
            entry.put("displayName", info.getDisplayName());
            entry.put("version", String.valueOf(info.getVersion()));
            // 扫描数据里没有可靠的「这个模组跑在哪一侧」信息，拿不准就统一 both，
            // 免得给 AI 一个猜错的结论（spec 也允许这么做）。
            entry.put("side", "both");

            List<String> functions = new ArrayList<>(functionsByPrefix.getOrDefault(id, List.of()));
            if (BUILTIN_OWNER.equals(id)) {
                // mc.* 是脚手架内置的，不冒充某个业务的函数
                functions.addAll(functionsByPrefix.getOrDefault(BUILTIN_PREFIX, List.of()));
            }
            functions.sort(String::compareTo);
            entry.put("scaffoldFunctions", functions);

            // registry 只放这个模组自己的（namespace == modid）非原版条目计数
            Map<String, Integer> perType = new TreeMap<>(counts.getOrDefault(id, Map.of()));
            entry.put("registry", perType);
            mods.add(entry);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("count", mods.size());
        out.put("world", worldLoaded());
        out.put("mods", mods);
        return out;
    }

    /** 函数名前缀就是 modid（{@code FunctionRegistry} 的正则保证了这一点），不新增存储。 */
    private static Map<String, List<String>> functionsByPrefix() {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (FunctionRegistry.RegisteredFunction fn : ScaffoldApi.registry().list()) {
            String name = fn.name();
            int dot = name.indexOf('.');
            String prefix = dot < 0 ? name : name.substring(0, dot);
            out.computeIfAbsent(prefix, k -> new ArrayList<>()).add(name);
        }
        return out;
    }

    // ==================================================================
    // mc.registry
    // ==================================================================

    private static Map<String, Object> registry(Map<String, Object> args) {
        String mod = asString(args.get("mod"), "");
        String type = stripNamespace(asString(args.get("type"), ""));
        int limit = args.get("limit") instanceof Number n ? n.intValue() : 20;
        if (limit <= 0) {
            limit = 20;
        }
        boolean full = Boolean.TRUE.equals(args.get("full"));

        Map<String, Registry<?>> all = registries();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("mod", mod);

        if (!type.isEmpty()) {
            Registry<?> registry = all.get(type);
            if (registry == null) {
                return FunctionRegistry.error("no such registry type: " + type
                        + "（可用：block / item / entity_type / ... 见 mc.mods 的 registry 字段）");
            }
            List<String> names = entriesOf(registry, mod);
            out.put("type", type);
            out.put("total", names.size());
            if (full) {
                out.put("items", names);
            } else {
                out.put("sample", head(names, limit));
            }
            return out;
        }

        Map<String, Object> perType = new LinkedHashMap<>();
        for (Map.Entry<String, Registry<?>> e : new TreeMap<>(all).entrySet()) {
            List<String> names = entriesOf(e.getValue(), mod);
            if (names.isEmpty()) {
                continue;
            }
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("total", names.size());
            if (full) {
                one.put("items", names);
            } else {
                one.put("sample", head(names, limit));
            }
            perType.put(e.getKey(), one);
        }
        out.put("types", perType);
        return out;
    }

    /** 某个命名空间在某注册表里的所有条目名，形如 {@code namespace:path}，已排序。 */
    private static List<String> entriesOf(Registry<?> registry, String namespace) {
        List<String> names = new ArrayList<>();
        for (ResourceLocation id : registry.keySet()) {
            if (namespace.equals(id.getNamespace())) {
                names.add(id.toString());
            }
        }
        names.sort(String::compareTo);
        return names;
    }

    private static List<String> head(List<String> names, int limit) {
        return new ArrayList<>(names.subList(0, Math.min(limit, names.size())));
    }

    // ==================================================================
    // 注册表枚举
    // ==================================================================

    /**
     * 动态枚举所有子注册表，key 是子注册表自己的 path（{@code block} / {@code item} / ...）。
     *
     * <p>以 {@link BuiltInRegistries#REGISTRY}（{@code Registry<? extends Registry<?>>}）打底，
     * 拿到 {@link RegistryAccess} 时用它的条目覆盖 —— 这样世界内优先用 server 的数据源，
     * 标题界面自动回退到静态注册表，任何情况下都不会空手而归。
     */
    private static Map<String, Registry<?>> registries() {
        Map<String, Registry<?>> out = new LinkedHashMap<>();
        for (Registry<?> registry : BuiltInRegistries.REGISTRY) {
            out.put(typeName(registry.key().location()), registry);
        }
        RegistryAccess access = registryAccessOrNull();
        if (access != null) {
            access.registries().forEach(entry -> out.put(typeName(entry.key().location()), entry.value()));
        }
        return new TreeMap<>(out);
    }

    /**
     * 当前侧能拿到的注册表快照；拿不到返回 {@code null}（调用方静默回退）。
     *
     * <p>专用服务器：{@code MinecraftServer.registryAccess()}。
     * 物理客户端：只用 {@code mc.level.registryAccess()}（标题界面为 null），
     * <b>不碰</b> {@code getSingleplayerServer()}。
     */
    private static RegistryAccess registryAccessOrNull() {
        if (FMLEnvironment.dist.isClient()) {
            // 单独一个类，避免专用服务器加载 net.minecraft.client.Minecraft
            return com.yumo233.mcadb.client.ClientSideRegistries.currentAccess();
        }
        var server = ServerLifecycleHooks.getCurrentServer();
        return server == null ? null : server.registryAccess();
    }

    /** 子注册表 key 的 path，例如 {@code minecraft:block} → {@code block}。 */
    private static String typeName(ResourceLocation key) {
        return key == null ? "unknown" : key.getPath();
    }

    private static String stripNamespace(String type) {
        if (type == null) {
            return "";
        }
        String t = type.trim();
        int colon = t.indexOf(':');
        return colon >= 0 ? t.substring(colon + 1) : t;
    }

    private static String asString(Object value, String fallback) {
        if (value == null) {
            return fallback;
        }
        String s = String.valueOf(value);
        return s.isEmpty() ? fallback : s;
    }

    private static boolean worldLoaded() {
        // 客户端世界里也有集成服务端；标题界面两者都是 null
        return ServerLifecycleHooks.getCurrentServer() != null;
    }

    /** 每个 namespace 在每个注册表类型下的条目数。 */
    private static Map<String, Map<String, Integer>> countsByNamespace(Map<String, Registry<?>> regs) {
        Map<String, Map<String, Integer>> out = new LinkedHashMap<>();
        for (Map.Entry<String, Registry<?>> e : regs.entrySet()) {
            for (ResourceLocation id : e.getValue().keySet()) {
                String ns = id.getNamespace().toLowerCase(Locale.ROOT);
                if ("minecraft".equals(ns)) {
                    continue; // 原版内容不刷屏
                }
                out.computeIfAbsent(ns, k -> new TreeMap<>()).merge(e.getKey(), 1, Integer::sum);
            }
        }
        return out;
    }
}