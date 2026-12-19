package com.yumo233.mcadb.core;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 能力网关步骤 2：预算上限与 BUDGET_EXCEEDED 的无头单测。
 *
 * <p>只验证常量与超限包络形状，不启动 Minecraft。
 */
class CapabilityGatewayBudgetTest {

    @Test
    @DisplayName("setBlocks 恰好到上限放行，超一格返回 BUDGET_EXCEEDED")
    void setBlocksBudgetBoundary() {
        assertNull(CapabilityGateway.checkBudget("mc.setBlocks", 32768), "32768 应放行");
        Map<String, Object> over = CapabilityGateway.checkBudget("mc.setBlocks", 32769);
        assertNotNull(over, "32769 应被拒");
        assertEquals(Boolean.FALSE, over.get("ok"));
        assertBudgetCode(over);
    }

    @Test
    @DisplayName("clone 上限 32768，replace 上限 65536，spawnEntity 上限 64")
    void eachFunctionUsesTicketCap() {
        assertEquals(32768L, CapabilityGateway.budgetCap("mc.clone"));
        assertEquals(65536L, CapabilityGateway.budgetCap("mc.replace"));
        assertEquals(64L, CapabilityGateway.budgetCap("mc.spawnEntity"));
        assertNull(CapabilityGateway.checkBudget("mc.clone", 32768));
        assertNull(CapabilityGateway.checkBudget("mc.replace", 65536));
        assertNull(CapabilityGateway.checkBudget("mc.spawnEntity", 64));
    }

    @Test
    @DisplayName("spawnEntity 超过 64 被拒，未配置上限的函数一律放行")
    void spawnEntityOverCapAndUnknownFunction() {
        Map<String, Object> over = CapabilityGateway.checkBudget("mc.spawnEntity", 65);
        assertNotNull(over);
        assertBudgetCode(over);
        assertNull(CapabilityGateway.checkBudget("mc.getBlock", 1_000_000), "未配上限的函数不应被拦");
    }

    @SuppressWarnings("unchecked")
    private static void assertBudgetCode(Map<String, Object> envelope) {
        Object error = envelope.get("error");
        assertNotNull(error, "错误包络必须带 error 子对象");
        Map<String, Object> err = (Map<String, Object>) error;
        assertEquals("BUDGET_EXCEEDED", err.get("code"));
        Object hint = err.get("hint");
        assertNotNull(hint);
        assertTrue(hint.toString().contains("BUDGET_EXCEEDED") || !hint.toString().isBlank(),
                "hint 必须有内容");
    }
}