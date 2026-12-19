package com.yumo233.mcadb.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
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

    // ------------------------------------------------------------------
    // 预算上限（步骤 2）
    // ------------------------------------------------------------------

    /** 编辑函数的单次操作上限：函数名 -> 允许的最大格子数 / 实体数。 */
    private static final Map<String, Long> BUDGET_CAPS = Map.of(
            "mc.setBlocks", 32768L,
            "mc.clone", 32768L,
            "mc.replace", 65536L,
            "mc.spawnEntity", 64L);

    /** 返回该函数的预算上限，未配置返回 null。 */
    public static Long budgetCap(String function) {
        return BUDGET_CAPS.get(function);
    }

    /**
     * 预算校验：超过上限返回 {@code {ok:false,error:{code:BUDGET_EXCEEDED,hint:...}}}，
     * 未超或该函数未配上限则返回 null（调用方直接继续执行）。
     */
    public static Map<String, Object> checkBudget(String function, long actual) {
        Long cap = budgetCap(function);
        if (cap == null || actual <= cap) {
            return null;
        }
        return budgetExceeded(function, actual, cap);
    }

    /** 构造超限错误包络，hint 说清楚函数名、实际值与上限。 */
    public static Map<String, Object> budgetExceeded(String function, long actual, long limit) {
        String hint = "function " + function + " tried to touch " + actual
                + " cells/entities but the per-call budget is " + limit;
        Map<String, Object> code = new LinkedHashMap<>();
        code.put("code", "BUDGET_EXCEEDED");
        code.put("message", hint);
        code.put("hint", hint);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", false);
        out.put("error", code);
        return out;
    }

    // ------------------------------------------------------------------
    // 回滚（步骤 3）：按 undoKey 存执行前的恢复动作，rollback 逆序回放
    // ------------------------------------------------------------------

    /** undoKey -> 按记录顺序排列的恢复动作。 */
    private final Map<String, List<Runnable>> undoStore = new ConcurrentHashMap<>();

    /**
     * 登记一个恢复动作：编辑函数在改动世界之前调用，把「怎么改回去」塞进来。
     * undoKey 为空时什么都不做（不带 undoKey = 零开销）。
     */
    public void recordUndo(String undoKey, Runnable restore) {
        if (undoKey == null || undoKey.isBlank() || restore == null) {
            return;
        }
        undoStore.computeIfAbsent(undoKey, k -> Collections.synchronizedList(new ArrayList<>()))
                .add(restore);
    }

    /**
     * 回滚：把该 undoKey 下登记的恢复动作按「相反顺序」全部执行并清空该键。
     *
     * @return 实际回放的恢复动作数量；键不存在或为空时返回 0
     */
    public int rollback(String undoKey) {
        if (undoKey == null || undoKey.isBlank()) {
            return 0;
        }
        List<Runnable> list = undoStore.remove(undoKey);
        if (list == null || list.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (int i = list.size() - 1; i >= 0; i--) {
            list.get(i).run();
            count++;
        }
        return count;
    }
}
