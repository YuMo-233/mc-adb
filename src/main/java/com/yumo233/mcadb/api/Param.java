package com.yumo233.mcadb.api;

import com.google.gson.JsonElement;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 一个函数参数的 schema：名字、类型、是否必填、默认值、给 AI 看的说明。
 *
 * <p>构造一律走静态工厂，例如：
 * <pre>{@code
 * Param.intParam("x")                       // 必填 int
 * Param.stringParam("faction", "neutral")   // 可选 string，默认 neutral
 * Param.jsonParam("options")                // 必填任意 JSON
 * }</pre>
 *
 * <p>带上默认值（{@code def != null}）的参数自动变成可选：不传就用默认值。
 * 校验失败的描述见 {@link #validate(String)}，格式与工单约定一致：
 * {@code missing required param: x} / {@code param x must be int, got string}。
 */
public final class Param {

    private final String name;
    private final ParamType type;
    private final boolean required;
    private final Object defaultValue;
    private final String description;

    private Param(String name, ParamType type, boolean required, Object defaultValue, String description) {
        this.name = Objects.requireNonNull(name, "name");
        this.type = Objects.requireNonNull(type, "type");
        this.required = required;
        this.defaultValue = defaultValue;
        this.description = description == null ? "" : description;
    }

    // ------------------------------------------------------------------
    // 工厂
    // ------------------------------------------------------------------

    public static Param intParam(String name) {
        return new Param(name, ParamType.INT, true, null, "");
    }

    public static Param intParam(String name, int def) {
        return new Param(name, ParamType.INT, false, def, "");
    }

    public static Param longParam(String name) {
        return new Param(name, ParamType.LONG, true, null, "");
    }

    public static Param longParam(String name, long def) {
        return new Param(name, ParamType.LONG, false, def, "");
    }

    public static Param doubleParam(String name) {
        return new Param(name, ParamType.DOUBLE, true, null, "");
    }

    public static Param doubleParam(String name, double def) {
        return new Param(name, ParamType.DOUBLE, false, def, "");
    }

    public static Param boolParam(String name) {
        return new Param(name, ParamType.BOOLEAN, true, null, "");
    }

    public static Param boolParam(String name, boolean def) {
        return new Param(name, ParamType.BOOLEAN, false, def, "");
    }

    public static Param stringParam(String name) {
        return new Param(name, ParamType.STRING, true, null, "");
    }

    /**
     * 可选字符串参数。{@code def == null} 时等价于「可以不传，传了就是字符串」，
     * 不传时 args 里该键为 null。
     */
    public static Param stringParam(String name, String def) {
        return new Param(name, ParamType.STRING, false, def, "");
    }

    public static Param jsonParam(String name) {
        return new Param(name, ParamType.JSON, true, null, "");
    }

    // ------------------------------------------------------------------
    // 查询
    // ------------------------------------------------------------------

    public String name() {
        return name;
    }

    public ParamType type() {
        return type;
    }

    public boolean required() {
        return required;
    }

    public Object defaultValue() {
        return defaultValue;
    }

    public String description() {
        return description;
    }

    /** 返回一个复制品，只是多了一句说明；原对象不变。 */
    public Param describe(String text) {
        return new Param(name, type, required, defaultValue, text);
    }

    // ------------------------------------------------------------------
    // 校验 & 序列化
    // ------------------------------------------------------------------

    /**
     * 校验并强制转换一个原始参数值。
     *
     * @param raw 已经从 JSON 解出的 Java 值；{@code null} 表示没传
     * @return 成功时返回 {@link Result#value()}（可能是默认值），失败时返回 {@link Result#error()}
     */
    public Result validate(Object raw) {
        if (raw == null) {
            if (required) {
                return Result.error("missing required param: " + name);
            }
            return Result.ok(defaultValue);
        }
        try {
            return Result.ok(type.coerceRaw(raw));
        } catch (IllegalArgumentException e) {
            if (type == ParamType.STRING) {
                return Result.error("param " + name + " must be string, got " + ParamType.describe(raw));
            }
            if (type == ParamType.JSON) {
                return Result.error("param " + name + " must be json, got " + ParamType.describe(raw));
            }
            return Result.error("param " + name + " must be " + type.wireName() + ", got " + ParamType.describe(raw));
        }
    }

    /**
     * 用 {@link JsonElement} 直接校验（HTTP 层的原始形态）。
     * 语义与 {@link #validate(Object)} 相同。
     */
    public Result validateJson(JsonElement el) {
        if (el == null || el.isJsonNull()) {
            return validate(null);
        }
        try {
            return Result.ok(type.coerce(el));
        } catch (IllegalArgumentException e) {
            return Result.error("param " + name + " must be " + type.wireName()
                    + ", got " + ParamType.wireNameOf(el));
        }
    }

    /** 给 {@code /api/functions} 用：{name, type, required, default, description}。 */
    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", name);
        map.put("type", type.wireName());
        map.put("required", required);
        if (defaultValue != null) {
            map.put("default", defaultValue);
        }
        if (!description.isEmpty()) {
            map.put("description", description);
        }
        return map;
    }

    @Override
    public String toString() {
        return type.wireName() + " " + name + (required ? "" : " = " + defaultValue);
    }

    /** 校验结果：要么是值，要么是错误描述，不会两个都有。 */
    public static final class Result {
        private final Object value;
        private final String error;

        private Result(Object value, String error) {
            this.value = value;
            this.error = error;
        }

        static Result ok(Object value) {
            return new Result(value, null);
        }

        static Result error(String error) {
            return new Result(null, error);
        }

        public boolean isOk() {
            return error == null;
        }

        public Object value() {
            return value;
        }

        public String error() {
            return error;
        }
    }
}
