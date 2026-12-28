package dev.kizuna.meridian.wildhouses.world;

import com.mojang.datafixers.util.Either;
import com.mojang.logging.LogUtils;
import dev.kizuna.meridian.wildhouses.mixin.ChunkMapAccess;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.visitors.CollectFields;
import net.minecraft.nbt.visitors.FieldSelector;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePiecesBuilder;
import org.slf4j.Logger;

/**
 * 占地里有区块已经生成过的，这座不落：那几个区块不会再长出它的方块，整地却会动到它们的边，落下来是切半的一座。
 * <p>
 * 原版生成一个区块之前，先把它四周 {@link ChunkStatus#MAX_STRUCTURE_DISTANCE} 个区块的结构起点都定好、一起存盘，以后读回来
 * 不重定。所以新世界里正在定起点的区块，这个范围内不会有已经往下生成的区块，这里从不拦；老存档的交界上，起点多半也早由旧版本
 * 定过了。只有那一圈起点没存下来的存档（没存完就断电、用工具删过区块）才会走到被切半的那一步，由这里拦住。
 * <p>
 * 起点已经定过的区块不再翻：铺路推算会在聚落生成以后再问一遍同一个起点，那时占地当然全生成过了。
 * 镇按 {@link SiteLedger} 整片候选定，不走这里。
 */
public final class OldGround {
    private static final Logger LOGGER = LogUtils.getLogger();
    /** 占地外再看几圈区块：清树、接坡会伸到那里。 */
    private static final int MARGIN = 1;
    private static final List<ServerLevel> LEVELS = new CopyOnWriteArrayList<>();

    private OldGround() {}

    /** 维度载入时记下，世界生成线程按种子和生成器认是哪个维度。 */
    public static void opened(ServerLevel level) {
        LEVELS.add(level);
    }

    /** 关服时清掉。 */
    public static void forget() {
        LEVELS.clear();
    }

    /**
     * 结构判定放得下以后再过这一道，放不下的原样返回。只查真存档：推算用的虚拟种子没有存档，不查。
     * 世界生成线程、推算线程上可调。
     */
    public static Optional<Structure.GenerationStub> keepOff(Structure.GenerationContext context, Structure structure,
                                                             Optional<Structure.GenerationStub> stub) {
        if (stub.isEmpty()) {
            return stub;
        }
        Optional<ServerLevel> level = LEVELS.stream().filter(one -> one.getSeed() == context.seed()
                && one.getChunkSource().getGenerator() == context.chunkGenerator()).findFirst();
        if (level.isEmpty()) {
            return stub;
        }
        StructurePiecesBuilder pieces = stub.get().getPiecesBuilder();
        if (pieces.isEmpty()) {
            return stub;
        }
        Optional<ChunkPos> old = under(level.get(), context.chunkPos(), pieces.getBoundingBox());
        if (old.isPresent()) {
            LOGGER.info("野外聚落：{} 不落在区块 {}，占地里的区块 {} 在本存档已经生成过",
                    context.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.STRUCTURE).getKey(structure),
                    context.chunkPos(), old.get());
            return Optional.empty();
        }
        // 结构块已经拼好了，直接交出去，不再拼第二遍。
        return Optional.of(new Structure.GenerationStub(stub.get().position(), Either.right(pieces)));
    }

    /** 起点还没定过的一座，占地（连外圈）里第一个已经往下生成的区块。 */
    static Optional<ChunkPos> under(ServerLevel level, ChunkPos start, BoundingBox box) {
        if (status(level, start).isOrAfter(ChunkStatus.STRUCTURE_STARTS)) {
            return Optional.empty();
        }
        // 再远的区块不受原版「先定起点」的保证，新世界里也可能先生成好了，不能拿来拦。
        int far = ChunkStatus.MAX_STRUCTURE_DISTANCE;
        int maxX = Math.min((box.maxX() >> 4) + MARGIN, start.x() + far);
        int maxZ = Math.min((box.maxZ() >> 4) + MARGIN, start.z() + far);
        for (int x = Math.max((box.minX() >> 4) - MARGIN, start.x() - far); x <= maxX; x++) {
            for (int z = Math.max((box.minZ() >> 4) - MARGIN, start.z() - far); z <= maxZ; z++) {
                ChunkPos pos = new ChunkPos(x, z);
                if (status(level, pos).isAfter(ChunkStatus.STRUCTURE_STARTS)) {
                    return Optional.of(pos);
                }
            }
        }
        return Optional.empty();
    }

    /** 这个区块生成到哪一步：在内存里的看内存，不在的只读存档里那一个字段，不载入区块；哪儿都没有是 EMPTY。 */
    private static ChunkStatus status(ServerLevel level, ChunkPos pos) {
        var chunks = level.getChunkSource().chunkMap;
        ChunkHolder holder = ((ChunkMapAccess) chunks).meridian_wild_houses$visible(pos.pack());
        ChunkStatus loaded = holder == null ? null : holder.getPersistedStatus();
        if (loaded != null) {
            return loaded;
        }
        CollectFields fields = new CollectFields(new FieldSelector(StringTag.TYPE, "Status"));
        chunks.chunkScanner().scanChunk(pos, fields).join();
        return fields.getResult() instanceof CompoundTag tag
                ? tag.getString("Status").map(ChunkStatus::byName).orElse(ChunkStatus.EMPTY) : ChunkStatus.EMPTY;
    }
}
