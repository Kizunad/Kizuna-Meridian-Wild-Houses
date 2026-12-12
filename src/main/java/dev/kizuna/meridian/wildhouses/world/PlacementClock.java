package dev.kizuna.meridian.wildhouses.world;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 区块生成里「落地」这一步的耗时账：每个落地部件（屋、驿站整座、土路）每个区块落一次，按部件类别累计耗时、区块数和最慢一块。
 * 世界生成在多个线程上跑，所以用原子数；只记数，不打日志，摸底和测试读 {@link #snapshot}。
 */
public final class PlacementClock {
    private static final Map<String, Entry> ENTRIES = new ConcurrentHashMap<>();

    private PlacementClock() {}

    /** 一类部件的累计：落了几个区块、总耗时、最慢一块（纳秒）。 */
    public static final class Entry {
        private final AtomicLong chunks = new AtomicLong();
        private final AtomicLong nanos = new AtomicLong();
        private final AtomicLong slowest = new AtomicLong();

        public long chunks() {
            return chunks.get();
        }

        public long nanos() {
            return nanos.get();
        }

        public long slowest() {
            return slowest.get();
        }
    }

    /** 记一块区块里 kind 这一步用了 nanos 纳秒。 */
    static void record(String kind, long nanos) {
        Entry entry = ENTRIES.computeIfAbsent(kind, key -> new Entry());
        entry.chunks.incrementAndGet();
        entry.nanos.addAndGet(nanos);
        entry.slowest.accumulateAndGet(nanos, Math::max);
    }

    public static Map<String, Entry> snapshot() {
        return Map.copyOf(ENTRIES);
    }

    public static void reset() {
        ENTRIES.clear();
    }
}
