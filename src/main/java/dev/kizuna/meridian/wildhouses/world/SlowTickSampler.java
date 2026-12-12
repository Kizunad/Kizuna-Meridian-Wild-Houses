package dev.kizuna.meridian.wildhouses.world;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.LockSupport;

/**
 * 查慢刻用（只在开发环境开）：一刻里整地超过门槛还没收，就每毫秒抓一次主线程的调用栈，收账时报出最常见的几条。
 * 分段打点只能说哪一段慢；这里直接说慢在哪一个调用上。
 */
final class SlowTickSampler {
    private static final boolean ENABLED = net.fabricmc.loader.api.FabricLoader.getInstance().isDevelopmentEnvironment()
            || Boolean.getBoolean("meridian.slowTickSampler");
    private static final int MAX_SAMPLES = 400;
    private static final int DEPTH = 40;
    private static volatile Thread target;
    private static volatile long openedAt;
    private static volatile long thresholdNanos;
    private static volatile int generation;
    private static final List<StackTraceElement[]> SAMPLES = new ArrayList<>();
    private static Thread sampler;

    private SlowTickSampler() { }

    /** 一刻开工时调：超过 threshold 纳秒还没 close 就开始采。 */
    static void open(long threshold) {
        if (!ENABLED) {
            return;
        }
        if (sampler == null) {
            sampler = new Thread(SlowTickSampler::run, "meridian-slow-tick-sampler");
            sampler.setDaemon(true);
            sampler.start();
        }
        synchronized (SAMPLES) {
            SAMPLES.clear();
        }
        target = Thread.currentThread();
        thresholdNanos = threshold;
        generation++;
        openedAt = System.nanoTime();
        LockSupport.unpark(sampler);
    }

    /** 这一刻收工时调：没采到返回空串，采到了返回按调用栈归并后的前几条。 */
    static String close() {
        if (!ENABLED) {
            return "";
        }
        openedAt = 0;
        List<StackTraceElement[]> taken;
        synchronized (SAMPLES) {
            taken = new ArrayList<>(SAMPLES);
            SAMPLES.clear();
        }
        if (taken.isEmpty()) {
            return "";
        }
        Map<String, Integer> counts = new HashMap<>();
        Map<String, StackTraceElement[]> whole = new HashMap<>();
        for (var stack : taken) {
            var key = new StringBuilder();
            for (int i = 0; i < Math.min(stack.length, 6); i++) {
                key.append(stack[i]).append('|');
            }
            counts.merge(key.toString(), 1, Integer::sum);
            whole.putIfAbsent(key.toString(), stack);
        }
        var out = new StringBuilder("采样 ").append(taken.size()).append(" 次");
        counts.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(3)
                .forEach(entry -> {
                    out.append("\n  —— ").append(entry.getValue()).append(" 次：");
                    for (var frame : whole.get(entry.getKey())) {
                        out.append("\n      at ").append(frame);
                    }
                });
        return out.toString();
    }

    private static void run() {
        while (true) {
            long opened = openedAt;
            if (opened == 0) {
                LockSupport.park();
                continue;
            }
            int gen = generation;
            long wait = opened + thresholdNanos - System.nanoTime();
            if (wait > 0) {
                LockSupport.parkNanos(wait);
                continue;
            }
            var thread = target;
            while (openedAt != 0 && generation == gen && thread != null) {
                var stack = thread.getStackTrace();
                if (openedAt == 0 || generation != gen) {
                    break;
                }
                var cut = java.util.Arrays.copyOf(stack, Math.min(stack.length, DEPTH));
                synchronized (SAMPLES) {
                    if (SAMPLES.size() < MAX_SAMPLES) {
                        SAMPLES.add(cut);
                    }
                }
                LockSupport.parkNanos(1_000_000L);
            }
            while (openedAt != 0 && generation == gen) {
                LockSupport.parkNanos(1_000_000L);
            }
        }
    }
}
