package com.yumo233.mcadb.client;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 客户端调试状态。
 * <p>
 * {@code clientPingCount} 由内置客户端指令 {@code /mcadbclient ping} 累加，
 * 并挂在 {@code GET /api/screen/state} 的 {@code screen} 字段上（spec §4.4 G26）：
 * 用它验证「指令直通通道」是否可用，比解析聊天文本可靠。
 */
public final class ClientDebugState {

    private static final AtomicInteger CLIENT_PING_COUNT = new AtomicInteger();

    private ClientDebugState() {
    }

    /** 累加一次客户端指令心跳，返回最新计数。 */
    public static int incrementPing() {
        return CLIENT_PING_COUNT.incrementAndGet();
    }

    public static int pingCount() {
        return CLIENT_PING_COUNT.get();
    }
}
