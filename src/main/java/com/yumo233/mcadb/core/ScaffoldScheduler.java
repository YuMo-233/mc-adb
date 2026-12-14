package com.yumo233.mcadb.core;

import com.yumo233.mcadb.api.ScaffoldApi;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.bus.api.SubscribeEvent;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 基于服务端 tick 的调度器。
 *
 * <p>用法：
 * <ul>
 *   <li>{@code schedule(name, args, 100)} —— 100 tick 后执行一次；</li>
 *   <li>{@code schedule(name, args, 100, 20)} —— 首延 100 tick，之后每 20 tick 重复执行，直到取消；</li>
 *   <li>{@code cancel(id)} —— 取消。</li>
 * </ul>
 *
 * <p>tick 回调挂在 {@link ServerTickEvent.Post}，也就是<b>服务端线程</b>里，
 * 所以任务函数可以直接碰世界，不需要再 {@code server.execute}。
 *
 * <p>健壮性约定：
 * <ul>
 *   <li>单个任务抛异常 → 打 {@code LOGGER.error}，重复任务继续跑；</li>
 *   <li>同一个任务累计失败 {@value #MAX_FAILURES} 次 → 自动取消；</li>
 *   <li>任务总数超过 {@code maxTasks} → 直接拒绝入队，返回错误（不会静默丢）；</li>
 *   <li>{@code /api/schedule} 入队前就会校验参数，坏参数根本进不了队列。</li>
 * </ul>
 */
public final class ScaffoldScheduler {

    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("mc-adb");

    /** 单个任务累计失败这么多次就自动取消。 */
    public static final int MAX_FAILURES = 10;

    private final FunctionRegistry registry = ScaffoldApi.registry();
    private final Map<String, Task> tasks = new ConcurrentHashMap<>();
    private final AtomicLong sequence = new AtomicLong();

    private volatile int maxTasks = 1000;

    // ------------------------------------------------------------------
    // 入队 / 取消
    // ------------------------------------------------------------------

    /** 一次性任务的结果。 */
    public record ScheduleResult(boolean ok, String id, String error) {
        static ScheduleResult ok(String id) {
            return new ScheduleResult(true, id, null);
        }

        static ScheduleResult fail(String error) {
            return new ScheduleResult(false, null, error);
        }
    }

    /**
     * 排一个一次性任务。
     *
     * @return 错误描述（入队前就校验，坏参数不进队列）
     */
    public ScheduleResult schedule(String name, Map<String, Object> args, int delayTicks) {
        return enqueue(name, args, delayTicks, 0);
    }

    /** 排一个重复任务。{@code intervalTicks <= 0} 时按一次性处理。 */
    public ScheduleResult schedule(String name, Map<String, Object> args,
                                   int delayTicks, int intervalTicks) {
        return enqueue(name, args, delayTicks, intervalTicks);
    }

    private ScheduleResult enqueue(String name, Map<String, Object> args, int delayTicks, int intervalTicks) {
        if (intervalTicks > 0 && delayTicks <= 0) {
            // 重复任务首延至少 1 tick，否则这一 tick 就跑了，容易让人以为是立即执行
            delayTicks = 1;
        }
        String validationError = registry.validate(name, args);
        if (validationError != null) {
            return ScheduleResult.fail(validationError);
        }
        if (tasks.size() >= maxTasks) {
            return ScheduleResult.fail("scheduler is full: maxTasks=" + maxTasks
                    + " (cancel a task first, e.g. DELETE /api/schedule/{id})");
        }
        Task task = new Task(UUID.randomUUID().toString(), name,
                args == null ? Map.of() : args, Math.max(0, delayTicks), intervalTicks);
        tasks.put(task.id, task);
        return ScheduleResult.ok(task.id);
    }

    /** 取消一个任务。 */
    public boolean cancel(String id) {
        return id != null && tasks.remove(id) != null;
    }

    /** 清空所有任务（服务端关闭时调用）。 */
    public void clear() {
        tasks.clear();
    }

    /** 当前任务数。 */
    public int size() {
        return tasks.size();
    }

    /** 上限，{@code /api/schedules} 里带出来方便 AI 判断。 */
    public int maxTasks() {
        return maxTasks;
    }

    public void maxTasks(int value) {
        if (value > 0) {
            this.maxTasks = value;
        }
    }

    /** 当前所有任务的只读视图，按入队顺序排。 */
    public List<TaskInfo> list() {
        List<Task> all = new ArrayList<>(tasks.values());
        all.sort(Comparator.comparingLong(t -> t.createdAt));
        List<TaskInfo> out = new ArrayList<>(all.size());
        for (Task t : all) {
            out.add(new TaskInfo(t));
        }
        return out;
    }

    // ------------------------------------------------------------------
    // tick
    // ------------------------------------------------------------------

    /**
     * 由 {@code ServerTickEvent.Post} 驱动。每 tick 把所有任务的剩余时间减 1，
     * 减到 0 就执行；重复任务执行后重置为 intervalTicks。
     */
    @SubscribeEvent
    public void onServerTick(ServerTickEvent.Post event) {
        if (tasks.isEmpty()) {
            return;
        }
        List<String> expired = null;
        for (Task task : tasks.values()) {
            task.remainingTicks--;
            if (task.remainingTicks > 0) {
                continue;
            }
            boolean failed = !run(task);
            if (failed) {
                task.failures++;
                if (task.failures >= MAX_FAILURES) {
                    (expired == null ? expired = new ArrayList<>() : expired).add(task.id);
                    continue;
                }
            } else {
                task.runs++;
            }
            if (task.intervalTicks > 0) {
                task.remainingTicks = task.intervalTicks;
            } else {
                (expired == null ? expired = new ArrayList<>() : expired).add(task.id);
            }
        }
        if (expired != null) {
            tasks.keySet().removeAll(expired);
        }
    }

    /**
     * 跑一次任务。返回 false 表示执行失败（返回体里 {@code ok:false} 或抛异常）。
     */
    private boolean run(Task task) {
        try {
            Object result = registry.invoke(task.name, task.args);
            if (result instanceof Map<?, ?> map && map.containsKey("ok")) {
                Object ok = map.get("ok");
                if (ok instanceof Boolean b) {
                    return b;
                }
                return !Boolean.FALSE.equals(ok);
            }
            return true;
        } catch (Throwable t) {
            // registry.invoke 理论上已经把所有异常吞掉了，这里是双保险
            LOGGER.error("[mc-adb] scheduled task {} ({}) threw", task.id, task.name, t);
            return false;
        }
    }

    // ------------------------------------------------------------------
    // 数据结构
    // ------------------------------------------------------------------

    /** 内部可变任务。 */
    public static final class Task {
        final String id;
        final String name;
        final Map<String, Object> args;
        final int delayTicks;
        final int intervalTicks;
        final long createdAt;
        long remainingTicks;
        long runs;
        int failures;

        Task(String id, String name, Map<String, Object> args, long remainingTicks, int intervalTicks) {
            this.id = id;
            this.name = name;
            this.args = args;
            this.delayTicks = (int) remainingTicks;
            this.intervalTicks = intervalTicks;
            this.createdAt = System.nanoTime();
            this.remainingTicks = remainingTicks;
        }
    }

    /** 给 {@code /api/schedules} 用的只读快照。 */
    public record TaskInfo(
            String id,
            String name,
            Map<String, Object> args,
            int delayTicks,
            int intervalTicks,
            long remainingTicks,
            long runs,
            int failures
    ) {
        TaskInfo(Task t) {
            this(t.id, t.name, t.args, t.delayTicks, t.intervalTicks, t.remainingTicks, t.runs, t.failures);
        }

        public Map<String, Object> toMap() {
            java.util.LinkedHashMap<String, Object> map = new java.util.LinkedHashMap<>();
            map.put("id", id);
            map.put("name", name);
            map.put("args", args);
            map.put("delayTicks", delayTicks);
            map.put("intervalTicks", intervalTicks);
            map.put("remainingTicks", remainingTicks);
            map.put("runs", runs);
            map.put("failures", failures);
            return map;
        }
    }
}
