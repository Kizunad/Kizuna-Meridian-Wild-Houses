package dev.kizuna.meridian.wildhouses.world;

import dev.kizuna.meridian.wildhouses.api.WildHouse;
import dev.kizuna.meridian.wildhouses.api.WildSettlement;
import dev.kizuna.meridian.wildhouses.api.WildSettlements;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * 清掉长进聚落里的野树叶。区块按各自的进度装饰：聚落在本区块落地以后，邻区块后装饰的树仍会把树冠伸过界，
 * 盖住屋檐、门廊（原版针叶林村庄也有这毛病）。区块载入成完整区块时，四邻都已装饰完，这时清最稳。
 * 只清不持久的树叶，也就是自然长的。模板里的树叶都是持久的（导入时核过），玩家放的树叶也是持久的，都不动。
 * 驿站清整座范围，荒村只清各屋占地（屋间空地上的野树留着）。
 * <p>
 * 不能在区块载入事件里当场改方块：那时区块还没交出去，{@code setBlock} 回头取这个区块会把主线程卡死。
 * 所以载入时只记下区块，到本刻世界跑完再清；清时也不通知邻格，免得牵出邻区块。
 */
public final class ForeignLeaves {
    private static final Map<ServerLevel, Set<ChunkPos>> PENDING = new WeakHashMap<>();

    private ForeignLeaves() {}

    /** 记下要清的区块，本刻世界跑完时清。只在服务端主线程调。 */
    public static void queue(ServerLevel level, ChunkPos pos) {
        PENDING.computeIfAbsent(level, key -> new LinkedHashSet<>()).add(pos);
    }

    /** 每刻世界跑完时调：清掉记下的、仍载入着的区块。 */
    public static void drain(ServerLevel level) {
        Set<ChunkPos> pending = PENDING.remove(level);
        if (pending == null) {
            return;
        }
        for (ChunkPos pos : pending) {
            LevelChunk chunk = level.getChunkSource().getChunkNow(pos.x(), pos.z());
            if (chunk != null) {
                clear(level, chunk);
            }
        }
    }

    /** 清一个已载入完的区块里和已登记聚落重叠的部分。 */
    public static int clear(ServerLevel level, LevelChunk chunk) {
        ChunkPos pos = chunk.getPos();
        BoundingBox column = new BoundingBox(pos.getMinBlockX(), level.getMinY(), pos.getMinBlockZ(), pos.getMaxBlockX(),
                level.getMaxY(), pos.getMaxBlockZ());
        int cleared = 0;
        for (WildSettlement settlement : WildSettlements.all(level)) {
            // 大件的轮廓外还是野地，那里的树留着；伸进轮廓的树叶没了树干，自己会枯。
            if (settlement.bounds().intersects(column) && GrandStructure.of(level, settlement.kind()).isEmpty()) {
                for (BoundingBox area : areas(settlement)) {
                    cleared += clear(level, chunk, area, column);
                }
            }
        }
        return cleared;
    }

    /** 新登记一座聚落时调用：它范围里的区块都记下，到时已载入的清一遍（区块可能比登记先到）。 */
    static void queueSettlement(ServerLevel level, WildSettlement settlement) {
        BoundingBox box = settlement.bounds();
        for (int x = box.minX() >> 4; x <= box.maxX() >> 4; x++) {
            for (int z = box.minZ() >> 4; z <= box.maxZ() >> 4; z++) {
                queue(level, new ChunkPos(x, z));
            }
        }
    }

    static List<BoundingBox> areas(WildSettlement settlement) {
        List<BoundingBox> areas = new ArrayList<>();
        if (settlement.kind().equals(WildSettlements.YINMA_POST)) {
            areas.add(settlement.bounds());
        } else {
            for (WildHouse house : settlement.houses()) {
                areas.add(house.bounds());
            }
        }
        return areas;
    }

    private static int clear(ServerLevel level, LevelChunk chunk, BoundingBox area, BoundingBox column) {
        if (!area.intersects(column)) {
            return 0;
        }
        int cleared = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = Math.max(area.minX(), column.minX()); x <= Math.min(area.maxX(), column.maxX()); x++) {
            for (int z = Math.max(area.minZ(), column.minZ()); z <= Math.min(area.maxZ(), column.maxZ()); z++) {
                for (int y = area.minY(); y <= area.maxY(); y++) {
                    pos.set(x, y, z);
                    BlockState state = chunk.getBlockState(pos);
                    if (state.is(BlockTags.LEAVES) && state.hasProperty(LeavesBlock.PERSISTENT) && !state.getValue(LeavesBlock.PERSISTENT)) {
                        level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                        // 树叶上的雪不会自己掉，一并清掉。
                        if (chunk.getBlockState(pos.move(0, 1, 0)).is(Blocks.SNOW)) {
                            level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                        }
                        cleared++;
                    }
                }
            }
        }
        return cleared;
    }
}
