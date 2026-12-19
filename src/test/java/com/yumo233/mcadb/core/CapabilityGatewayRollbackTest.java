package com.yumo233.mcadb.core;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 能力网关步骤 3：回滚机制的无头单测。
 *
 * <p>只验证 undoKey 的登记、逆序回放与清空语义，不启动 Minecraft。
 */
class CapabilityGatewayRollbackTest {

    @Test
    @DisplayName("rollback 按相反顺序回放并清空该键，返回回放数量")
    void rollbackReplaysInReverseAndClears() {
        String key = "test-rollback-reverse";
        List<String> order = new ArrayList<>();
        CapabilityGateway gateway = CapabilityGateway.instance();
        gateway.recordUndo(key, () -> order.add("first"));
        gateway.recordUndo(key, () -> order.add("second"));
        gateway.recordUndo(key, () -> order.add("third"));

        int restored = gateway.rollback(key);
        assertEquals(3, restored, "应回放全部 3 个恢复动作");
        assertEquals(List.of("third", "second", "first"), order, "必须按相反顺序回放");
        assertEquals(0, gateway.rollback(key), "回滚后键应清空");
    }

    @Test
    @DisplayName("undoKey 为空不登记，未知键回滚返回 0")
    void blankOrUnknownKeyRollsBackNothing() {
        CapabilityGateway gateway = CapabilityGateway.instance();
        List<String> order = new ArrayList<>();
        gateway.recordUndo(null, () -> order.add("null"));
        gateway.recordUndo("   ", () -> order.add("blank"));

        assertEquals(0, gateway.rollback(null));
        assertEquals(0, gateway.rollback("   "));
        assertEquals(0, gateway.rollback("never-registered"));
        assertTrue(order.isEmpty(), "空 undoKey 不应登记任何恢复动作");
    }

    @Test
    @DisplayName("不同 undoKey 的回滚互不干扰")
    void differentKeysAreIsolated() {
        CapabilityGateway gateway = CapabilityGateway.instance();
        List<String> first = new ArrayList<>();
        List<String> second = new ArrayList<>();
        gateway.recordUndo("key-one-iso", () -> first.add("a"));
        gateway.recordUndo("key-two-iso", () -> second.add("b"));

        assertEquals(1, gateway.rollback("key-one-iso"));
        assertEquals(List.of("a"), first);
        assertTrue(second.isEmpty(), "回滚其它键不应动当前键的恢复动作");
        assertEquals(1, gateway.rollback("key-two-iso"));
    }
}