package com.yumo233.mcadb.http;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;

import java.io.IOException;
import java.io.StringReader;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * JSON 工具：Gson 实例 + {@code JsonElement → 普通 Java 对象} 的转换。
 *
 * <p>转换是<b>递归</b>的，{@code JsonObject→LinkedHashMap}、{@code JsonArray→ArrayList}，
 * 数字统一走 {@code long/double} —— 因为 {@link Param#coerceRaw} 只认这几种容器。
 */
public final class JsonUtil {

    private static final Gson GSON = new GsonBuilder()
            .disableHtmlEscaping()
            // 序列化 null：/api/screen/ui 里没界面时要输出 "screen": null，
            // 默认的 Gson 会把 null 字段整个吞掉，AI 就分不清「没这个字段」和「当前没界面」。
            .serializeNulls()
            .create();

    private JsonUtil() {
    }

    /** 把任意可 JSON 化的对象写成字符串。 */
    public static String toJson(Object value) {
        return GSON.toJson(value);
    }

    /** 解析一段 JSON，非法输入抛 {@link JsonSyntaxException}。 */
    public static JsonElement parse(String text) {
        return JsonParser.parseReader(new StringReader(text));
    }

    /**
     * 把任意 Java 对象递归转成 Gson 能直接吃的 {@link JsonElement}。
     * 供 {@link #normalize} 用：把响应体转成可 JSON 化的普通容器。
     */
    public static JsonElement toJsonElement(Object value) {
        return GSON.toJsonTree(value);
    }

    /** {@link JsonElement} → 普通 Java 对象（Map/List/Double/Boolean/String/null）。 */
    public static Object toPlainJava(JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return null;
        }
        if (element.isJsonObject()) {
            Map<String, Object> map = new LinkedHashMap<>();
            element.getAsJsonObject().entrySet()
                    .forEach(e -> map.put(e.getKey(), toPlainJava(e.getValue())));
            return map;
        }
        if (element.isJsonArray()) {
            java.util.List<Object> list = new java.util.ArrayList<>();
            for (JsonElement e : element.getAsJsonArray()) {
                list.add(toPlainJava(e));
            }
            return list;
        }
        if (element.isJsonPrimitive()) {
            var primitive = element.getAsJsonPrimitive();
            if (primitive.isBoolean()) {
                return primitive.getAsBoolean();
            }
            if (primitive.isNumber()) {
                double d = primitive.getAsDouble();
                if (d == Math.rint(d) && !Double.isInfinite(d) && Math.abs(d) < 9.007199254740992E15) {
                    return (long) d;
                }
                return d;
            }
            return primitive.getAsString();
        }
        throw new IllegalArgumentException("unsupported JSON element: " + element);
    }

    /**
     * 解析请求体字符串，要求顶层是 JSON 对象，返回普通 Java Map。
     *
     * @throws JsonSyntaxException 非法 JSON
     * @throws IllegalArgumentException 顶层不是对象
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> readObject(String body) {
        if (body == null || body.isBlank()) {
            throw new IllegalArgumentException("request body is empty");
        }
        JsonElement element = parse(body);
        if (!element.isJsonObject()) {
            throw new IllegalArgumentException("request body must be a JSON object");
        }
        Object plain = toPlainJava(element);
        return (Map<String, Object>) plain;
    }

    /** 解析请求体，顶层允许对象 / 数组 / 标量。 */
    public static Object readValue(String body) {
        if (body == null || body.isBlank()) {
            throw new IllegalArgumentException("request body is empty");
        }
        return toPlainJava(parse(body));
    }

    /** 函数名在请求体里的候选键，按优先级排列（{@code function}/{@code fn} 优先，{@code name} 兜底）。 */
    private static final String[] FUNCTION_NAME_KEYS = {"function", "fn", "name"};

    /** 显式参数对象的候选键。 */
    private static final String[] ARGUMENT_KEYS = {"args", "arguments"};

    /**
     * 「调用语法」键：出现这些键的地方是函数名 / 参数容器，不是函数参数本身。
     * 只有<b>在顶层平铺时</b>才该排除；显式 {@code args} 子对象里的同名键必须原样保留
     * （{@code client.createWorld} 的参数就叫 {@code name}）。
     */
    private static final java.util.Set<String> CALL_SYNTAX_KEYS =
            java.util.Set.of("name", "function", "fn", "args", "arguments");

    /** 裸写法里 tail 顶层的这几个键属于调用语法，不当参数。{@code name} 不在此列：它常是真正的参数。 */
    private static final java.util.Set<String> BARE_STRUCTURAL_KEYS =
            java.util.Set.of("function", "fn", "args", "arguments");

    /** 该键是不是「调用语法」键（函数名 / 参数容器），不是函数参数。 */
    public static boolean isCallSyntaxKey(String key) {
        return key != null && CALL_SYNTAX_KEYS.contains(key);
    }

    /**
     * 从请求体里抽出函数名 + 参数对象。
     * 支持三种写法（AI 和人写起来都顺手）：
     *
     * <pre>{@code
     * {"name":"mc.getBlock","args":{"x":0,"y":64,"z":0}}   // 显式 args 子对象
     * {"function":"mc.getBlock","args":{...}}
     * {"name":"mc.getBlock","x":0,"y":64,"z":0}           // 参数平铺在顶层
     * {"function":"client.createWorld","name":"我的世界"}  // 平铺时 function 是函数名，name 是参数
     * mc.getBlock {"x":0,"y":64,"z":0}                    // 裸写法：第一个词是函数名，后面是参数
     * name client.createWorld {"name":"我的世界"}          // 裸写法也接受 `name <函数名> <json>`
     * }</pre>
     *
     * <p>参数提取的两条规则（缺陷 1 的修复点）：
     * <ol>
     *     <li>有显式 {@code args}/{@code arguments} 子对象时，参数就是它，<b>里面的键一个都不删</b>
     *     （{@code name} 是 {@code client.createWorld} 的正常参数）；顶层其余平铺的键一并并进来。</li>
     *     <li>没有显式子对象时，才把顶层平铺的键当参数，并排除「充当函数名」的那个键
     *     和 {@code args}/{@code arguments} 容器键。</li>
     * </ol>
     */
    public static CallRequest readCallRequest(String body) {
        if (body == null || body.isBlank()) {
            throw new IllegalArgumentException("request body is empty");
        }
        String trimmed = body.trim();
        // 裸写法：`<函数名> {json}`，也接受 `name <函数名> {json}` / `function <函数名> {json}`
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) {
            String[] parts = trimmed.split("\\s+", 3);
            if (parts.length >= 2) {
                String head = parts[0];
                String tail;
                if (isNameKey(head)) {
                    // `name client.createWorld {...}`：head 是键、第二个词才是函数名，
                    // 两者都不能混进参数里。
                    if (parts.length < 3) {
                        throw new IllegalArgumentException("request body is empty");
                    }
                    head = parts[1];
                    tail = parts[2].trim();
                } else {
                    tail = trimmed.substring(head.length()).trim();
                }
                Map<String, Object> map = readObject(tail);
                // head 已经是函数名了：tail 顶层只排除调用语法键，name/args 里的内容一律当参数
                return new CallRequest(head, bareArgs(map));
            }
        }
        Map<String, Object> map = readObject(trimmed);
        String nameKey = usedFunctionNameKey(map);
        String name = nameKey == null ? null : asString(map.get(nameKey));
        return new CallRequest(name, objectArgs(map, nameKey));
    }

    /** 顶层挑选函数名：{@code function} → {@code fn} → {@code name}，返回命中的键名。 */
    private static String usedFunctionNameKey(Map<String, Object> map) {
        for (String key : FUNCTION_NAME_KEYS) {
            String value = asString(map.get(key));
            if (value != null && !value.isBlank()) {
                return key;
            }
        }
        return null;
    }

    private static boolean isNameKey(String key) {
        for (String candidate : FUNCTION_NAME_KEYS) {
            if (candidate.equals(key)) {
                return true;
            }
        }
        return false;
    }

    /** 裸写法的参数：tail 顶层去掉调用语法键，剩下的都算参数；显式 args 子对象优先并合并。 */
    private static Map<String, Object> bareArgs(Map<String, Object> map) {
        Map<String, Object> flat = new LinkedHashMap<>();
        map.forEach((key, value) -> {
            if (!BARE_STRUCTURAL_KEYS.contains(key)) {
                flat.put(key, value);
            }
        });
        Map<String, Object> explicit = explicitArgs(map);
        if (explicit == null) {
            return flat;
        }
        explicit.putAll(flat);
        return explicit;
    }

    /**
     * 对象写法的参数：显式 {@code args}/{@code arguments} 子对象优先（键全部保留），
     * 否则把顶层平铺的键当参数，并排除真正充当函数名的那个键和参数容器键。
     *
     * <p>注意 {@code name} <b>不在</b>这里无条件排除：平铺写法
     * {@code {"function":"client.createWorld","name":"我的世界"}} 里的 {@code name}
     * 是货真价实的参数，只有当它自己就是函数名键（{@code usedFunctionNameKey}）时才排除。
     */
    private static Map<String, Object> objectArgs(Map<String, Object> map, String nameKey) {
        Map<String, Object> flat = new LinkedHashMap<>();
        map.forEach((key, value) -> {
            if (key.equals(nameKey) || BARE_STRUCTURAL_KEYS.contains(key)) {
                return;
            }
            flat.put(key, value);
        });
        Map<String, Object> explicit = explicitArgs(map);
        if (explicit == null) {
            return flat;
        }
        explicit.putAll(flat);
        return explicit;
    }

    /** 取出 {@code args}/{@code arguments} 子对象的副本；没有就是 null，类型不对直接报错。 */
    private static Map<String, Object> explicitArgs(Map<String, Object> map) {
        for (String key : ARGUMENT_KEYS) {
            if (!map.containsKey(key)) {
                continue;
            }
            Object value = map.get(key);
            if (value == null) {
                return null;
            }
            if (value instanceof Map<?, ?> raw) {
                Map<String, Object> out = new LinkedHashMap<>();
                raw.forEach((k, v) -> out.put(String.valueOf(k), v));
                return out;
            }
            throw new IllegalArgumentException("args must be a JSON object, got " + value.getClass().getSimpleName());
        }
        return null;
    }

    private static String asString(Object value) {
        return value instanceof String text ? text : null;
    }

    /** HTTP 调用请求的规范化形态。 */
    public record CallRequest(String name, Map<String, Object> args) {
    }

    /** 读 HTTP 请求体；空体返回空串而不是抛异常。 */
    public static String readBody(java.io.InputStream stream) throws IOException {
        if (stream == null) {
            return "";
        }
        return new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
    }
}
