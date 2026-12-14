package com.yumo233.mcadb.core;

import com.yumo233.mcadb.api.Param;
import com.yumo233.mcadb.api.ParamType;
import com.yumo233.mcadb.api.ScaffoldExpose;
import com.yumo233.mcadb.api.ScaffoldApi;
import com.yumo233.mcadb.api.ScaffoldFunction;
import com.yumo233.mcadb.api.Scope;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforgespi.language.IModFileInfo;
import net.neoforged.neoforgespi.language.IModInfo;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * 扫描 {@code @ScaffoldExpose} 注解，自动把模组方法挂成 {@code <modid>.<方法名>} 函数（#50）。
 *
 * <h3>为什么不自己遍历 jar / 开 ClassLoader</h3>
 * NeoForge 在扫描阶段就把所有注解记进了 {@link ModFileScanData}：
 * {@code ModList.get().getAllScanData()} → {@code getAnnotations()} →
 * {@code AnnotationData(Type annotationType, ElementType targetType, Type clazz,
 * String memberName, Map<String,Object> annotationData)}。
 * 注解只按<b>全限定名字符串</b>比对（{@code Type.getClassName()}），
 * 所以别的模组 {@code compileOnly} 依赖、甚至自己复制一份同名注解，都能被认出来。
 *
 * <h3>线程</h3>
 * 触发点 {@code FMLLoadCompleteEvent} 在客户端与专用服务器各发一次，
 * 类加载与反射都在那一刻完成，之后只是查表。函数被调用时由
 * {@code FunctionRegistry} 按 {@link Scope} 路由到正确的线程上执行，
 * 所以这里返回的函数体本身不做任何线程跳转。
 *
 * <h3>超时</h3>
 * 调用用 {@link #CALL_TIMEOUT_SECONDS} 秒硬超时（HTTP 侧返回
 * {@code {"ok":false,"error":"timeout"}}）。因为碰世界的操作<b>必须</b>在服务端线程上跑，
 * 不可能丢到线程池里执行再等结果，所以实现是：
 * 当前不在服务端线程且有世界时，走 {@link ScaffoldServer#callOnServerThread}（真正的硬超时）；
 * 已经在正确的线程上（调度器 tick / 指令执行 / 客户端流线程）时直接调用，
 * 只记录耗时用于诊断。
 */
public final class ExposeScanner {

    private static final Logger LOGGER = LoggerFactory.getLogger("mc-adb");

    /** 注解全限定名。用字符串比对，避免 {@code Class.forName} 造成类加载耦合。 */
    private static final String ANNOTATION_FQN = ScaffoldExpose.class.getName();

    /** 和 {@code FunctionRegistry.NAME_PATTERN} 同一套规则。 */
    private static final Pattern NAME_PATTERN = Pattern.compile("^[a-z0-9_]+\\.[a-zA-Z0-9_]+$");

    /** 注解方法的调用超时（秒）。 */
    public static final int CALL_TIMEOUT_SECONDS = 5;

    /** 整个进程只扫一次：客户端与专用服务器都会发 {@code FMLLoadCompleteEvent}。 */
    private static final AtomicBoolean DONE = new AtomicBoolean(false);

    private ExposeScanner() {
    }

    /** 扫描并挂载。重复调用直接返回。 */
    public static void scan() {
        if (!DONE.compareAndSet(false, true)) {
            return;
        }
        long start = System.nanoTime();
        int mounted = 0;
        int skipped = 0;

        ModList modList = ModList.get();
        if (modList == null) {
            // runData 之类的早期阶段可能还没有 ModList，那就当无事发生（下次启动再扫）
            LOGGER.warn("[mc-adb] ModList 还没就绪，跳过 @ScaffoldExpose 扫描");
            return;
        }

        List<ModFileScanData> scanData = modList.getAllScanData();
        for (ModFileScanData sd : scanData) {
            for (ModFileScanData.AnnotationData ad : sd.getAnnotations()) {
                if (ad.targetType() != java.lang.annotation.ElementType.METHOD) {
                    continue;
                }
                if (!ANNOTATION_FQN.equals(ad.annotationType().getClassName())) {
                    continue;
                }
                try {
                    if (mountOne(ad, modList)) {
                        mounted++;
                    } else {
                        skipped++;
                    }
                } catch (Throwable t) {
                    // 一个注解出问题不能影响其它注解 / 不能让游戏崩
                    skipped++;
                    LOGGER.warn("[mc-adb] 处理 @ScaffoldExpose 失败（{}#{}）：{}",
                            ad.clazz().getClassName(), ad.memberName(), t.toString());
                }
            }
        }

        long ms = (System.nanoTime() - start) / 1_000_000;
        LOGGER.info("[mc-adb] @ScaffoldExpose 扫描完成：挂载 {} 个，跳过 {} 个，用时 {} ms",
                mounted, skipped, ms);
    }

    // ------------------------------------------------------------------
    // 单个注解
    // ------------------------------------------------------------------

    private static boolean mountOne(ModFileScanData.AnnotationData ad, ModList modList) {
        String className = ad.clazz().getClassName();
        String rawMember = ad.memberName();
        // 扫描数据里方法成员名是「描述符」形态，例如
        // annotatedInstanceProbe(Ljava/lang/String;)Ljava/util/Map; —— 名字在括号前，括号里是参数个数依据
        String memberName = rawMember;
        if (memberName != null) {
            int paren = memberName.indexOf('(');
            if (paren > 0) {
                memberName = memberName.substring(0, paren);
            }
        }
        if (memberName == null || memberName.isBlank()) {
            // 类级 / 字段级注解（扫描里会出现 targetType=CLASS 或 memberName=null 的项）
            LOGGER.warn("[mc-adb] @ScaffoldExpose 出现在 {}.<无方法>，只支持标在 static 方法上，已忽略", className);
            return false;
        }

        Owner owner = locate(className, modList);
        if (owner == null) {
            LOGGER.warn("[mc-adb] 无法确定 {} 的归属模组或加载失败，跳过 {}",
                    className, memberName);
            return false;
        }

        Method method = findMethod(owner.type(), memberName, rawMember);
        if (method == null) {
            LOGGER.warn("[mc-adb] {}.{} 不存在（可能编译产物过期），跳过", className, memberName);
            return false;
        }
        // 绝不 new 实例：非静态直接跳过（G44）
        if (!Modifier.isStatic(method.getModifiers())) {
            LOGGER.warn("[mc-adb] {}.{} 不是 static，@ScaffoldExpose 拒绝非静态方法（不替你构造实例），已跳过",
                    className, memberName);
            return false;
        }
        method.setAccessible(true);

        String suffix = annotationString(ad, "name");
        if (suffix == null || suffix.isBlank()) {
            suffix = memberName;
        }
        String functionName = qualify(owner.modId(), suffix);
        if (functionName == null) {
            LOGGER.warn("[mc-adb] 函数名 {}.{} 不合法，转换后仍不过 {}，跳过",
                    owner.modId(), suffix, NAME_PATTERN.pattern());
            return false;
        }

        List<Param> params = buildParams(method, className, memberName);
        if (params == null) {
            return false;
        }

        String description = annotationString(ad, "description");
        if (description == null || description.isBlank()) {
            description = "exposed from " + className + "#" + memberName;
        }

        ScaffoldExpose.Side side = annotationSide(ad);
        Scope scope = resolveScope(side);
        if (scope == null) {
            LOGGER.warn("[mc-adb] {}.{} 的作用域 {} 在当前物理侧不可用，跳过",
                    owner.modId(), memberName, side);
            return false;
        }

        MethodHandle handle;
        try {
            MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(owner.type(), MethodHandles.lookup());
            handle = lookup.unreflect(method);
        } catch (Throwable t) {
            // 极端情况下（模块封装）拿不到 handle，退回反射 invoke
            handle = null;
        }

        ScaffoldFunction function = new ExposedFunction(functionName, method, handle, params, scope);

        ScaffoldApi.registry().registerExposed(functionName, description, params, function, owner.modId(), scope);
        LOGGER.info("[mc-adb] 已挂载注解函数 {}（来自 {}.{}，scope={}，{} 个参数）",
                functionName, className, memberName, scope.name().toLowerCase(), params.size());
        return true;
    }

    /**
     * 按名字找方法。{@code getDeclaredMethod(name)} 只能找「零参数」的重载，
     * 所以这里用 {@code getDeclaredMethods()} 自己筛：同名只有一个就用它；
     * 有重载时用描述符里的参数个数挑（扫描数据里 memberName 形如
     * {@code exposeProbe(Ljava/lang/String;)Ljava/util/Map;}）。
     */
    private static Method findMethod(Class<?> type, String name, String descriptor) {
        List<Method> named = new ArrayList<>(2);
        for (Method candidate : type.getDeclaredMethods()) {
            if (candidate.getName().equals(name)) {
                named.add(candidate);
            }
        }
        if (named.isEmpty()) {
            return null;
        }
        if (named.size() == 1) {
            return named.get(0);
        }
        int wanted = paramCount(descriptor);
        for (Method candidate : named) {
            if (candidate.getParameterCount() == wanted) {
                return candidate;
            }
        }
        return named.get(0);
    }

    /** 从 JVM 方法描述符里数参数个数；解析不了返回 -1。 */
    private static int paramCount(String descriptor) {
        if (descriptor == null) {
            return -1;
        }
        int open = descriptor.indexOf('(');
        int close = descriptor.indexOf(')');
        if (open < 0 || close <= open) {
            return -1;
        }
        int count = 0;
        int i = open + 1;
        while (i < close) {
            char c = descriptor.charAt(i);
            if (c == '[') {
                i++;
                continue;
            }
            if (c == 'L') {
                i = descriptor.indexOf(';', i);
                if (i < 0) {
                    return -1;
                }
                i++;
                count++;
                continue;
            }
            i++;
            count++;
        }
        return count;
    }

    // ------------------------------------------------------------------
    // 归属模组 + 类加载
    // ------------------------------------------------------------------

    /** 类名 → (modid, Class)。找不到返回 {@code null}。 */
    private record Owner(String modId, Class<?> type) {
    }

    /**
     * 找出类归属哪个模组，并把类加载出来。
     *
     * <p>两步：<b>归属</b>用 {@link IModFile#findResource} 逐个模组问「这个 .class 是不是你的」，
     * 不依赖任何 ClassLoader 的可见性；<b>加载</b>用本类自己的 ClassLoader ——
     * NeoForge 把所有模组放在同一个 TransformingClassLoader 里，
     * 所以这里能看见别的模组的类，不需要（也拿不到）每个模组单独的 loader
     * （{@code SecureJar} 在 21.x 已经没有 {@code getClassLoader()} 了）。
     */
    private static Owner locate(String className, ModList modList) {
        String resource = className.replace('.', '/') + ".class";
        String ownerModId = null;
        for (IModInfo mod : modList.getMods()) {
            IModFile file = fileOf(mod);
            if (file == null) {
                continue;
            }
            try {
                Path path = file.findResource(resource);
                if (path != null && Files.exists(path)) {
                    ownerModId = mod.getModId();
                    break;
                }
            } catch (Throwable ignored) {
                // findResource 对某些 jar 结构会抛异常，跳过这个模组继续问下一个
            }
        }
        if (ownerModId == null) {
            // 开发环境（modDevGradle 把 mod 做成目录）或我们自己 jar 里的类
            if (className.startsWith("com.yumo233.mcadb")) {
                ownerModId = "mcadb";
            } else {
                LOGGER.warn("[mc-adb] 能确定 {} 的包名，但没有任何模组的 jar 认领它，跳过", className);
                return null;
            }
        }
        try {
            Class<?> type = Class.forName(className, false, ExposeScanner.class.getClassLoader());
            return new Owner(ownerModId, type);
        } catch (Throwable t) {
            LOGGER.warn("[mc-adb] 加载类 {} 失败：{}", className, t.toString());
            return null;
        }
    }

    private static IModFile fileOf(IModInfo mod) {
        if (mod == null) {
            return null;
        }
        try {
            IModFileInfo info = mod.getOwningFile();
            return info == null ? null : info.getFile();
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // 名字 / 参数
    // ------------------------------------------------------------------

    /**
     * {@code <modid>.<name>}，不合法时先按小写下划线规则转一次再校验。
     *
     * @return 合法名字；怎么转都不合法返回 {@code null}
     */
    private static String qualify(String modId, String rawName) {
        String mod = modId == null ? "" : modId.trim().toLowerCase(java.util.Locale.ROOT);
        if (mod.isEmpty() || !mod.matches("[a-z0-9_]+")) {
            return null;
        }
        String candidate = mod + "." + rawName.trim();
        if (NAME_PATTERN.matcher(candidate).matches()) {
            return candidate;
        }
        String normalized = normalizeSuffix(rawName.trim());
        candidate = mod + "." + normalized;
        return NAME_PATTERN.matcher(candidate).matches() ? candidate : null;
    }

    /** 驼峰 → 小写下划线，并把非法字符换成下划线（{@code SpawnCitizen} → {@code spawn_citizen}）。 */
    private static String normalizeSuffix(String name) {
        StringBuilder sb = new StringBuilder(name.length() + 4);
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (Character.isUpperCase(c) && i > 0 && Character.isLowerCase(name.charAt(i - 1))) {
                sb.append('_');
            }
            sb.append(Character.toLowerCase(c));
        }
        return sb.toString().replaceAll("[^a-z0-9_]", "_").replaceAll("^_+|_+$", "");
    }

    /**
     * 参数白名单：只认这几种，其它一律跳过 + WARN（不猜语义）。
     *
     * @return 参数表；有不支持的参数返回 {@code null}
     */
    private static List<Param> buildParams(Method method, String className, String memberName) {
        Class<?>[] types = method.getParameterTypes();
        java.lang.reflect.Parameter[] parameters = method.getParameters();
        List<Param> out = new ArrayList<>(types.length);
        for (int i = 0; i < types.length; i++) {
            Class<?> type = types[i];
            String pName = parameters.length == types.length && parameters[i].isNamePresent()
                    ? parameters[i].getName()
                    : "arg" + i;   // 没开 -parameters 编译时拿不到名字，用位置占位
            ParamType ptype = paramType(type);
            if (ptype == null) {
                LOGGER.warn("[mc-adb] {}.{} 的第 {} 个参数类型 {} 不在白名单（int/long/double/float/boolean/String/List/Map）内，跳过",
                        className, memberName, pName, type.getSimpleName());
                return null;
            }
            out.add(toParam(ptype, pName));
        }
        return List.copyOf(out);
    }

    /**
     * Java 参数类型 → 脚手架参数类型。{@code float} 归到 {@code DOUBLE}
     * （调用前由 {@link ExposedFunction#adapt} 窄化回 float）。
     */
    private static Param toParam(ParamType type, String name) {
        return switch (type) {
            case INT -> Param.intParam(name);
            case LONG -> Param.longParam(name);
            case DOUBLE -> Param.doubleParam(name);
            case BOOLEAN -> Param.boolParam(name);
            case STRING -> Param.stringParam(name);
            case JSON -> Param.jsonParam(name);
        };
    }

    private static ParamType paramType(Class<?> type) {
        if (type == int.class || type == Integer.class) return ParamType.INT;
        if (type == long.class || type == Long.class) return ParamType.LONG;
        if (type == double.class || type == Double.class) return ParamType.DOUBLE;
        if (type == float.class || type == Float.class) return ParamType.DOUBLE;
        if (type == boolean.class || type == Boolean.class) return ParamType.BOOLEAN;
        if (type == String.class) return ParamType.STRING;
        if (type == List.class) return ParamType.JSON;
        if (type == Map.class) return ParamType.JSON;
        return null;
    }

    // ------------------------------------------------------------------
    // 注解里的值
    // ------------------------------------------------------------------

    private static String annotationString(ModFileScanData.AnnotationData ad, String key) {
        Object value = ad.annotationData().get(key);
        if (value instanceof String s && !s.isBlank()) {
            return s;
        }
        return null;
    }

    /** 注解里的枚举值：FML 存成字符串（可能带 {@code $} 的内部类名形式）。 */
    private static ScaffoldExpose.Side annotationSide(ModFileScanData.AnnotationData ad) {
        Object value = ad.annotationData().get("side");
        if (value instanceof String s && !s.isBlank()) {
            String v = s.contains("$") ? s.substring(s.lastIndexOf('$') + 1) : s;
            try {
                return ScaffoldExpose.Side.valueOf(v.trim().toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                // 注解值不合法 → 用缺省
            }
        }
        return ScaffoldExpose.Side.BOTH;
    }

    /**
     * {@code BOTH} 按当前物理侧决定（专用服务器 → SERVER，客户端 → CLIENT），
     * 和内置函数的注册方式一致；{@code SERVER}/{@code CLIENT} 只在对应侧可用。
     *
     * @return 当前侧可用的 scope；当前侧不匹配返回 {@code null}
     */
    private static Scope resolveScope(ScaffoldExpose.Side side) {
        boolean clientSide = FMLEnvironment.dist.isClient();
        return switch (side) {
            case BOTH -> clientSide ? Scope.CLIENT : Scope.SERVER;
            case SERVER -> clientSide ? null : Scope.SERVER;
            case CLIENT -> clientSide ? Scope.CLIENT : null;
        };
    }

    // ------------------------------------------------------------------
    // 调用
    // ------------------------------------------------------------------

    /**
     * 注解函数的实际调用体：参数已按 schema 强制过，异常一律翻成 {@code {"ok":false,...}}。
     */
    private static final class ExposedFunction implements ScaffoldFunction {

        private final String functionName;
        private final Method method;
        private final MethodHandle handle;
        private final Class<?>[] paramTypes;
        /** schema 里的参数名，顺序和 {@link #paramTypes} 一一对应（取值要按名字取，不能按下标）。 */
        private final List<Param> params;
        private final Scope scope;

        ExposedFunction(String functionName, Method method, MethodHandle handle,
                        List<Param> params, Scope scope) {
            this.functionName = functionName;
            this.method = method;
            this.handle = handle;
            this.paramTypes = method.getParameterTypes();
            this.params = params;
            this.scope = scope;
        }

        @Override
        public Scope scope() {
            return scope;
        }

        @Override
        public Object call(Map<String, Object> args) throws Exception {
            Object[] values = new Object[paramTypes.length];
            for (int i = 0; i < paramTypes.length; i++) {
                values[i] = adapt(args.get(params.get(i).name()), paramTypes[i]);
            }
            long start = System.nanoTime();
            try {
                Object result = invoke(values);
                long ms = (System.nanoTime() - start) / 1_000_000;
                if (ms > CALL_TIMEOUT_SECONDS * 1000L) {
                    LOGGER.warn("[mc-adb] {} 调用耗时 {} ms，超过 {} s 上限",
                            functionName, ms, CALL_TIMEOUT_SECONDS);
                }
                return jsonize(result);
            } catch (InvocationTargetException e) {
                Throwable cause = e.getCause() == null ? e : e.getCause();
                // 不把栈打给 AI / HTTP 响应，只给类名 + 消息
                return FunctionRegistry.error(cause.getClass().getName() + ": " + cause.getMessage());
            } catch (Throwable t) {
                return FunctionRegistry.error(t.getClass().getName() + ": " + t.getMessage());
            }
        }

        /**
         * 超时策略：不在服务端线程且世界已加载时，交给 {@code ScaffoldServer.callOnServerThread}
         * 做真正的硬超时（同时保证碰世界的操作仍在服务端线程上跑）。
         * 已经在正确线程上就直接调 —— 调度器 tick / 指令 / 客户端流线程都属于这种。
         */
        private Object invoke(Object[] values) throws Throwable {
            if (scope == Scope.SERVER && ScaffoldServer.hasWorld() && !ScaffoldServer.isServerThread()) {
                // Callable.call() 只能抛 Exception，而 MethodHandle 会抛 Throwable，
                // 所以先把异常接住、任务正常返回，回到本线程再原样抛出，保持错误语义不变
                java.util.concurrent.atomic.AtomicReference<Throwable> thrown =
                        new java.util.concurrent.atomic.AtomicReference<>();
                try {
                    Object result = ScaffoldServer.callOnServerThread(() -> {
                        try {
                            return invokeDirect(values);
                        } catch (Throwable t) {
                            thrown.set(t);
                            return null;
                        }
                    }, CALL_TIMEOUT_SECONDS);
                    Throwable failure = thrown.get();
                    if (failure != null) {
                        throw failure;
                    }
                    return result;
                } catch (ScaffoldServer.ServerCallTimeoutException e) {
                    return FunctionRegistry.error("timeout");
                }
            }
            return invokeDirect(values);
        }

        private Object invokeDirect(Object[] values) throws Throwable {
            if (handle != null) {
                return handle.invokeWithArguments(values);
            }
            return method.invoke(null, values);
        }

        /** 把强制后的值窄化成方法声明的类型（float / 装箱 等）。 */
        private static Object adapt(Object value, Class<?> type) {
            if (value instanceof Number n) {
                if (type == float.class || type == Float.class) return n.floatValue();
                if (type == double.class || type == Double.class) return n.doubleValue();
                if (type == int.class || type == Integer.class) return n.intValue();
                if (type == long.class || type == Long.class) return n.longValue();
            }
            return value;
        }
    }

    // ------------------------------------------------------------------
    // 返回值 JSON 化
    // ------------------------------------------------------------------

    /** 能 JSON 化的原样返回（基本类型 / String / Map / List / 数组），其余 {@code toString()}。 */
    private static Object jsonize(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String || value instanceof Number || value instanceof Boolean) {
            return value;
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>(map.size());
            for (Map.Entry<?, ?> e : map.entrySet()) {
                out.put(String.valueOf(e.getKey()), jsonize(e.getValue()));
            }
            return out;
        }
        if (value instanceof Iterable<?> iterable) {
            List<Object> out = new ArrayList<>();
            for (Object o : iterable) {
                out.add(jsonize(o));
            }
            return out;
        }
        if (value.getClass().isArray()) {
            int len = java.lang.reflect.Array.getLength(value);
            List<Object> out = new ArrayList<>(len);
            for (int i = 0; i < len; i++) {
                out.add(jsonize(java.lang.reflect.Array.get(value, i)));
            }
            return out;
        }
        return String.valueOf(value);
    }

}
