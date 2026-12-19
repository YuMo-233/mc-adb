package com.yumo233.mcadb.core;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 能力网关步骤 1：幂等键的无头单测。
 *
 * <p>用一个自增计数器函数注册进 {@link FunctionRegistry}，直接调 {@code invoke}，
 * 验证带 {@code idempotencyKey} 时第二次调用不再执行函数，并把命中 / 未命中写进
 * 结果 {@code data.idempotency}。不启动 Minecraft，纯 JVM。
 */
class CapabilityGatewayIdempotencyTest {

    private static final String FUNCTION = "test.idempotency";

    private final AtomicInteger executions = new AtomicInteger();

    @BeforeEach
    void registerFunction() {
        executions.set(0);
        FunctionRegistry.instance().register(FUNCTION, "幂等单测用的计数器函数", List.of(),
                args -> {
                    int n = executions.incrementAndGet();
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("ok", true);
                    out.put("calls", n);
                    return out;
                }, true, "mcadb");
    }

    @AfterEach
    void unregisterFunction() {
        FunctionRegistry.instance().unregister(FUNCTION);
    }

    @Test
    @DisplayName("第一次调用：执行函数，data.idempotency 记 miss")
    void firstCallExecutesAndRecordsMiss() {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("idempotencyKey", "miss-key-1");

        Map<String, Object> result = asMap(FunctionRegistry.instance().invoke(FUNCTION, args));

        assertEquals(1, executions.get(), "首次调用必须执行一次");
        assertEquals("miss", data(result).get("idempotency"));
        assertEquals(1, result.get("calls"), "首次调用应返回函数实际计数");
    }

    @Test
    @DisplayName("第二次同键调用：返回缓存、不重复执行，data.idempotency 记 hit")
    void secondCallReturnsCachedAndRecordsHit() {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("idempotencyKey", "hit-key-2");

        FunctionRegistry.instance().invoke(FUNCTION, args);
        int afterFirst = executions.get();
        Map<String, Object> second = asMap(FunctionRegistry.instance().invoke(FUNCTION, args));

        assertEquals(afterFirst, executions.get(), "同键第二次调用不得重复执行函数");
        assertEquals("hit", data(second).get("idempotency"));
        assertEquals(afterFirst, second.get("calls"), "命中必须返回上次的结果值");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object envelope) {
        assertNotNull(envelope, "调用结果不能为空");
        return (Map<String, Object>) envelope;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> data(Map<String, Object> envelope) {
        Object data = envelope.get("data");
        assertNotNull(data, "结果必须带 data 子包络");
        return (Map<String, Object>) data;
    }
}