package com.yumo233.mcadb.core;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 能力网关：把编辑类函数的横切能力（幂等 / 预算 / 回滚）集中在一处，
 * 函数本体只管干活。进程内单例，跟着 JVM 活。
 *
 * <p>当前实现：幂等（步骤 1）。同一函数名 + 同一 {@code idempotencyKey} 的第二次
 * 调用直接返回上次结果，不重复执行；命中 / 未命中写进结果 {@code data.idempotency}。
 * 不带该参数时零开销，行为与未接入网关前完全一致。
 */
public final class CapabilityGateway {

    private static final CapabilityGateway INSTANCE = new CapabilityGateway();

    /** idempotencyKey -> 上次归一化后的结果包络。 */
    private final Map<String, Object> idempotencyCache = new ConcurrentHashMap<>();

    private CapabilityGateway() {
    }

    /** 全局网关。 */
    public static CapabilityGateway instance() {
        return INSTANCE;
    }

    /** 幂等缓存键：函数名 + 键，用 NUL 分隔避免名字里带歧义。 */
    private static String cacheKey(String name, String idempotencyKey) {
        return name + '\u0000' + idempotencyKey;
    }

    /** 取出该键下缓存的结果包络，无则 null。 */
    public Object cachedResult(String name, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return null;
        }
        return idempotencyCache.get(cacheKey(name, idempotencyKey));
    }

    /** 记录该键的结果包络（不覆盖已有，避免并发下后写的把先写的盖掉）。 */
    public void storeResult(String name, String idempotencyKey, Object envelope) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return;
        }
        idempotencyCache.putIfAbsent(cacheKey(name, idempotencyKey), envelope);
    }
}