package com.yumo233.mcadb.core;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 步骤 6：失败信封的统一形状 {@code {ok:false,error:{code,message,hint}}}。
 *
 * <p>只验证 {@link FunctionRegistry#error} 与预算超限信封，不启动 Minecraft。
 */
class FunctionRegistryErrorEnvelopeTest {

    @Test
    @DisplayName("error(code,message,hint) 透传 code/message/hint，hint 永不为空")
    void errorCarriesCodeMessageHint() {
        Map<String, Object> out = FunctionRegistry.error("PATH_ESCAPE", "path traversal is not allowed", "必须用相对路径");
        assertEquals(Boolean.FALSE, out.get("ok"));
        Map<?, ?> error = (Map<?, ?>) out.get("error");
        assertEquals("PATH_ESCAPE", error.get("code"));
        assertEquals("path traversal is not allowed", error.get("message"));
        assertEquals("必须用相对路径", error.get("hint"));
    }

    @Test
    @DisplayName("老入口 error(message) 也能推出稳定 code 并补非空 hint")
    void errorMessageDerivesCodeAndHint() {
        Map<String, Object> out = FunctionRegistry.error("no such function: mc.getBlock");
        Map<?, ?> error = (Map<?, ?>) out.get("error");
        assertEquals("UNKNOWN_FUNCTION", error.get("code"));
        assertEquals("no such function: mc.getBlock", error.get("message"));
        assertNotNull(error.get("hint"));
        assertFalse(error.get("hint").toString().isBlank(), "hint 必须有内容");
    }

    @Test
    @DisplayName("预算超限信封也带 code/message/hint 三件套")
    void budgetEnvelopeIsComplete() {
        Map<String, Object> out = CapabilityGateway.budgetExceeded("mc.setBlocks", 1, 32768);
        assertEquals(Boolean.FALSE, out.get("ok"));
        Map<?, ?> error = (Map<?, ?>) out.get("error");
        assertEquals("BUDGET_EXCEEDED", error.get("code"));
        assertTrue(error.get("message").toString().contains("32768"), "message 要写清上限");
        assertTrue(error.get("hint").toString().contains("32768"), "hint 要写清上限");
    }
}