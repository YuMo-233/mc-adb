package com.yumo233.mcadb.api;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 参数类型：v1 只支持这 6 种。
 *
 * <p>每种类型负责两件事：
 * <ol>
 *   <li>{@link #coerce(JsonElement)} —— 把 JSON 里解出来的原始值强制成本类型的 Java 值；</li>
 *   <li>{@link #wireName()} —— 在 {@code /api/functions} 里给 AI 看的名字。</li>
 * </ol>
 *
 * <p>{@code JSON} 类型不做任何强制，原样透传任意 JSON object / array / 标量。
 */
public enum ParamType {

    /** 32 位有符号整数。 */
    INT("int") {
        @Override
        public Object coerce(JsonElement el) {
            BigDecimal bd = asDecimal(el);
            if (bd == null) throw bad(el);
            try {
                return bd.intValueExact();
            } catch (ArithmeticException e) {
                throw new IllegalArgumentException("value " + bd.toPlainString() + " is not an int");
            }
        }
    },

    /** 64 位有符号整数。 */
    LONG("long") {
        @Override
        public Object coerce(JsonElement el) {
            BigDecimal bd = asDecimal(el);
            if (bd == null) throw bad(el);
            try {
                return bd.longValueExact();
            } catch (ArithmeticException e) {
                throw new IllegalArgumentException("value " + bd.toPlainString() + " is not a long");
            }
        }
    },

    /** 双精度浮点数。 */
    DOUBLE("double") {
        @Override
        public Object coerce(JsonElement el) {
            BigDecimal bd = asDecimal(el);
            if (bd == null) throw bad(el);
            return bd.doubleValue();
        }
    },

    /** 布尔值。 */
    BOOLEAN("boolean") {
        @Override
        public Object coerce(JsonElement el) {
            // 允许 true/false、1/0、以及字符串 "true"/"false" —— AI 写 JSON 时
            // 很常把开关写成一个数字，拒绝它只会平白多一轮往返。
            if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isBoolean()) {
                return el.getAsBoolean();
            }
            BigDecimal bd = asDecimal(el);
            if (bd != null && (bd.signum() == 0 || bd.compareTo(BigDecimal.ONE) == 0)) {
                return bd.signum() != 0;
            }
            if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
                String s = el.getAsJsonPrimitive().getAsString().trim();
                if ("true".equalsIgnoreCase(s) || "1".equals(s)) return Boolean.TRUE;
                if ("false".equalsIgnoreCase(s) || "0".equals(s)) return Boolean.FALSE;
            }
            throw bad(el);
        }
    },

    /** 字符串。数字 / 布尔也会被接受并转成字符串，方便 AI 少写一层。 */
    STRING("string") {
        @Override
        public Object coerce(JsonElement el) {
            if (el.isJsonNull()) throw bad(el);
            if (el.isJsonPrimitive()) return el.getAsString();
            if (el.isJsonObject() || el.isJsonArray()) {
                throw new IllegalArgumentException("expected string, got " + (el.isJsonObject() ? "object" : "array"));
            }
            throw bad(el);
        }
    },

    /** 任意 JSON 值，不做类型强制（原样保留 Map / List / String / Number / Boolean）。 */
    JSON("json") {
        @Override
        public Object coerce(JsonElement el) {
            return toPlainJava(el);
        }
    };

    private final String wireName;

    ParamType(String wireName) {
        this.wireName = wireName;
    }

    /** 给 AI / 人看的名字，比如 {@code int}、{@code json}。 */
    public String wireName() {
        return wireName;
    }

    /**
     * 把 JSON 原始值强制成本类型的 Java 值。
     *
     * @return 非 null 的 Java 值（{@code JSON} 类型下可能是 null，表示 JSON null）
     * @throws IllegalArgumentException 类型对不上时，消息形如 {@code value 3.5 is not an int}
     */
    public abstract Object coerce(JsonElement el);

    /**
     * 把已解出的原始 Java 值（HTTP 层 / 指令层传进来的都是这种）强制成本类型。
     *
     * <p>HTTP 层统一用 {@link JsonUtil#toJava(JsonElement)} 把 JSON 转成 Java：
     * 数字一律是 {@link BigDecimal}，布尔是 {@link Boolean}，字符串是 {@link String}，
     * object 是 {@link Map}，array 是 {@link List}。指令层也走同一条转换路径，
     * 所以两种入口的类型校验行为完全一致。
     *
     * @throws IllegalArgumentException 类型对不上时
     */
    public Object coerceRaw(Object raw) {
        return coerce(toJson(raw));
    }

    /** 已解出的 Java 值反回 JSON 元素，交给 {@link #coerce(JsonElement)} 做真正的强制。 */
    private JsonElement toJson(Object raw) {
        if (raw instanceof JsonElement je) return je;
        if (raw == null || raw instanceof com.google.gson.JsonNull) return com.google.gson.JsonNull.INSTANCE;
        if (raw instanceof BigDecimal bd) {
            if (bd.stripTrailingZeros().scale() <= 0) return new JsonPrimitive(bd.toBigInteger());
            return new JsonPrimitive(bd.toString());
        }
        if (raw instanceof Number n) return new JsonPrimitive(n.toString());
        if (raw instanceof Boolean b) return new JsonPrimitive(b);
        if (raw instanceof String s) return new JsonPrimitive(s);
        if (raw instanceof Map<?, ?> map) {
            JsonObject obj = new JsonObject();
            for (Map.Entry<?, ?> e : map.entrySet()) {
                obj.add(String.valueOf(e.getKey()), toJson(e.getValue()));
            }
            return obj;
        }
        if (raw instanceof Iterable<?> it) {
            com.google.gson.JsonArray arr = new com.google.gson.JsonArray();
            for (Object o : it) arr.add(toJson(o));
            return arr;
        }
        if (raw instanceof Object[] arr) {
            com.google.gson.JsonArray jarr = new com.google.gson.JsonArray();
            for (Object o : arr) jarr.add(toJson(o));
            return jarr;
        }
        return new JsonPrimitive(String.valueOf(raw));
    }

    /** 把 JSON 元素转成普通 Java 值：object → {@link Map}，array → {@link List}，数字 → {@link BigDecimal}。 */
    public static Object toPlainJava(JsonElement el) {
        if (el == null || el.isJsonNull()) return null;
        if (el.isJsonPrimitive()) {
            JsonPrimitive p = el.getAsJsonPrimitive();
            if (p.isBoolean()) return p.getAsBoolean();
            if (p.isNumber()) return new BigDecimal(p.getAsString());
            return p.getAsString();
        }
        if (el.isJsonObject()) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
                map.put(e.getKey(), toPlainJava(e.getValue()));
            }
            return map;
        }
        List<Object> list = new ArrayList<>();
        for (JsonElement child : el.getAsJsonArray()) {
            list.add(toPlainJava(child));
        }
        return list;
    }

    /** 从 JSON 元素里取出数值，非数值返回 null。 */
    static BigDecimal asDecimal(JsonElement el) {
        if (el == null || el.isJsonNull()) return null;
        if (!el.isJsonPrimitive()) return null;
        JsonPrimitive p = el.getAsJsonPrimitive();
        if (!p.isNumber() && !p.isString()) return null;
        String s = p.getAsString();
        if (s.isEmpty()) return null;
        try {
            return new BigDecimal(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static IllegalArgumentException bad(JsonElement el) {
        return new IllegalArgumentException("wrong type, got " + wireNameOf(el));
    }

    /** 用 JSON 的类型名（string / number / boolean / object / array / null）描述一个元素。 */
    static String wireNameOf(JsonElement el) {
        if (el == null || el.isJsonNull()) return "null";
        if (!el.isJsonPrimitive()) return el.isJsonObject() ? "object" : "array";
        JsonPrimitive p = el.getAsJsonPrimitive();
        if (p.isBoolean()) return "boolean";
        if (p.isNumber()) return "number";
        return "string";
    }

    /** 把一组 {@link JsonElement} 强制成 Java 值，类型不对就抛第一个错误。 */
    static List<Object> coerceAll(List<JsonElement> elements, ParamType type) {
        List<Object> out = new ArrayList<>(elements.size());
        for (JsonElement el : elements) {
            out.add(type.coerce(el));
        }
        return out;
    }

    /** 描述一段任意对象，给日志 / 错误信息用。 */
    static String describe(Object value) {
        if (value == null) return "null";
        if (value instanceof JsonElement je) return wireNameOf(je);
        if (value instanceof Map<?, ?>) return "object";
        if (value instanceof Iterable<?>) return "array";
        if (value instanceof Number) return "number";
        if (value instanceof Boolean) return "boolean";
        return "string";
    }

    /** 给 {@link LinkedHashMap} 用的类型安全小工具。 */
    static <K, V> Map<K, V> linked() {
        return new LinkedHashMap<>();
    }
}
