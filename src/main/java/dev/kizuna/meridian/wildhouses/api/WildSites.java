package dev.kizuna.meridian.wildhouses.api;

import dev.kizuna.meridian.wildhouses.world.SettlementGroundwork;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * 给别的仓往野外地点里放东西的两个时机。本仓只落建筑，箱子里装什么、摆什么、住什么人由内容仓登记进来。都在模组初始化时登记。
 * <ul>
 * <li>{@link #furnish}：建筑落进一个区块时，在世界生成线程上。放方块、方块实体、展示实体用它：每个区块只走一次，存进区块里，不用自己记账。</li>
 * <li>{@link #whenReady}：整座落定、四周整完地以后，在服务端主线程上。放人、放全世界只有一件的东西用它。</li>
 * </ul>
 */
public final class WildSites {
    private static final List<Furnisher> FURNISHERS = new CopyOnWriteArrayList<>();
    private static final List<Ready> READY = new CopyOnWriteArrayList<>();

    private WildSites() {}

    /** 建筑的方块落进一个区块以后接着往里放。 */
    @FunctionalInterface
    public interface Furnisher {
        /**
         * 世界生成线程上调，可能几个线程同时来，别碰服务端的存档数据。
         * @param frame  哪一处、怎么换坐标
         * @param chunk  这回只许写这个范围里的格子；一处跨几个区块就来几回，自己挑落在里头的放
         * @param random 按世界种子、地点和区块定的随机数，同一个世界重新生成还是一样
         */
        void furnish(WorldGenLevel level, SiteFrame frame, BoundingBox chunk, RandomSource random);
    }

    /** 整座落定以后。 */
    @FunctionalInterface
    public interface Ready {
        /**
         * 服务端主线程上调，一座聚落（柴家村、驿站、镇也算）一辈子一回。这时占地连外圈的区块都载入着；
         * 特别大的奇观不等整座，只保证有锚点的那几个区块载入着；
         * 镇是一块一块清完的，只保证最后清的那一块载入着，要读写别处先看那里载入了没有。
         */
        void ready(ServerLevel level, WildSettlement settlement);
    }

    public static void furnish(Furnisher furnisher) {
        FURNISHERS.add(furnisher);
    }

    public static void whenReady(Ready ready) {
        READY.add(ready);
    }

    /** 这座聚落落定了没有（{@link #whenReady} 已经来过）。服务端主线程上调。 */
    public static boolean isReady(ServerLevel level, String settlementId) {
        return SettlementGroundwork.done(level, settlementId);
    }

    /** 本仓的结构落块时调，别的仓不用管。 */
    public static void furnishing(WorldGenLevel level, SiteFrame frame, BoundingBox chunk) {
        for (Furnisher furnisher : FURNISHERS) {
            // 各家各用一份随机数：添一家不改变别家放出来的东西。
            long seed = level.getSeed() ^ frame.origin().asLong() * 341873128712L ^ new net.minecraft.core.BlockPos(chunk.minX(), 0, chunk.minZ()).asLong()
                    ^ frame.site().hashCode() * 132897987541L;
            furnisher.furnish(level, frame, chunk, RandomSource.create(seed));
        }
    }

    /** 本仓整完地时调，别的仓不用管。 */
    public static void settled(ServerLevel level, WildSettlement settlement) {
        READY.forEach(ready -> ready.ready(level, settlement));
    }
}
