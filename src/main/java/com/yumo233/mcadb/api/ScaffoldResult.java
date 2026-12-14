package com.yumo233.mcadb.api;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 函数返回值的小封装。函数里也可以直接 return Map，两者都支持。
 *
 * <ul>
 *   <li>{@code ScaffoldResult.ok(data)} → {@code {"ok":true,"data":...}}；
 *       如果 {@code data} 本身是 Map，则把它平铺到顶层：{@code {"ok":true, ...data}}。</li>
 *   <li>{@code ScaffoldResult.fail("boom")} → {@code {"ok":false,"error":"boom"}}</li>
 *   <li>{@code ScaffoldResult.binary("image/png", bytes)} → HTTP 层直接回二进制，
 *       不套 JSON（{@code /api/screen/shot} 用）。</li>
 * </ul>
 */
public final class ScaffoldResult {

    private final boolean ok;
    private final Object data;
    private final String error;
    private final Binary binary;

    private ScaffoldResult(boolean ok, Object data, String error, Binary binary) {
        this.ok = ok;
        this.data = data;
        this.error = error;
        this.binary = binary;
    }

    /** 成功，带上数据。 */
    public static ScaffoldResult ok(Object data) {
        return new ScaffoldResult(true, data, null, null);
    }

    /** 成功，不带数据。 */
    public static ScaffoldResult ok() {
        return new ScaffoldResult(true, null, null, null);
    }

    /** 失败，带上错误描述。 */
    public static ScaffoldResult fail(String error) {
        return new ScaffoldResult(false, null, error == null ? "unknown error" : error, null);
    }

    /**
     * 二进制结果（截图用）。HTTP 层不回 JSON，直接把 {@code data} 原样写出去。
     *
     * @param mime 例如 {@code image/png}
     * @param data 原始字节
     */
    public static ScaffoldResult binary(String mime, byte[] data) {
        if (data == null) {
            return fail("binary result is null");
        }
        return new ScaffoldResult(true, null, null,
                new Binary(mime == null || mime.isBlank() ? "application/octet-stream" : mime, data));
    }

    public boolean isOk() {
        return ok;
    }

    public Object data() {
        return data;
    }

    public String error() {
        return error;
    }

    /** 二进制结果，非二进制返回 null。 */
    public Binary binary() {
        return binary;
    }

    public boolean isBinary() {
        return binary != null;
    }

    /** 转成最终给 HTTP / 指令看的 Map。二进制结果只给个占位说明。 */
    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("ok", ok);
        if (ok) {
            if (binary != null) {
                map.put("binary", true);
                map.put("contentType", binary.mime());
                map.put("bytes", binary.data().length);
                return map;
            }
            if (data instanceof Map<?, ?> m) {
                // 平铺，避免 {ok:true, data:{ok:true, ...}} 这种套娃
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    map.put(String.valueOf(e.getKey()), e.getValue());
                }
                return map;
            }
            if (data != null) {
                map.put("data", data);
            }
        } else {
            map.put("error", error);
        }
        return map;
    }

    /** 二进制载荷：MIME + 原始字节。 */
    public record Binary(String mime, byte[] data) {

        public int length() {
            return data.length;
        }
    }
}
