package dev.kizuna.meridian.wildhouses.world;

import dev.kizuna.meridian.wildhouses.WildHousesMod;
import dev.kizuna.meridian.wildhouses.api.WildSettlements;
import java.util.List;
import java.util.Optional;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;

/**
 * 新旧区块交界：占地里有生成过的区块，柴家村、驿站、野外地点都不落。旧区块用只有生成进度的存档条目冒充，
 * 走的是原版定结构起点的入口。
 */
public final class OldGroundGameTest {
    private static final List<Identifier> KINDS = List.of(WildSettlements.CHAIJIA_VILLAGE, WildSettlements.YINMA_POST,
            WildHousesMod.id("tea_shed"));

    @GameTest(maxTicks = 1200)
    public void nothingStandsAcrossOldGround(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        // 每次跑换一片远处没人去过的地，不和上一遍写下的旧区块撞。
        int far = 6_000 + (int) Math.floorMod(System.nanoTime(), 500L) * 200;
        for (int kind = 0; kind < KINDS.size(); kind++) {
            Identifier id = KINDS.get(kind);
            StructureStart start = null;
            for (int attempt = 0; attempt < 1024 && start == null; attempt++) {
                StructureStart tried = generate(level, id, new ChunkPos(far + attempt % 32 * 3, -far - kind * 200 - attempt / 32 * 3));
                start = tried.isValid() ? tried : null;
            }
            test.assertTrue(start != null, id + " 在没生成过的平地上放不下");
            ChunkPos at = start.getChunkPos();
            BoundingBox box = start.getBoundingBox();
            // 占地按构件自己的范围算：带地形接坡的结构，整座的范围外面多放了 12 格，拿它取角会取到外圈以外去。
            BoundingBox land = BoundingBox.encapsulatingBoxes(start.getPieces().stream().map(StructurePiece::getBoundingBox).toList())
                    .orElseThrow();
            // 转向不同，占地可能在起点的任一边。取离起点远的那一角，起点自己定过没定过另有规矩，不能混进来。
            int outX = (land.maxX() >> 4) - at.x() >= at.x() - (land.minX() >> 4) ? 1 : -1;
            int outZ = (land.maxZ() >> 4) - at.z() >= at.z() - (land.minZ() >> 4) ? 1 : -1;
            ChunkPos corner = new ChunkPos((outX > 0 ? land.maxX() : land.minX()) >> 4, (outZ > 0 ? land.maxZ() : land.minZ()) >> 4);
            ChunkPos beside = new ChunkPos(corner.x() + outX, corner.z() + outZ);
            ChunkPos beyond = new ChunkPos(corner.x() + 2 * outX, corner.z() + 2 * outZ);

            saved(level, beyond, "minecraft:full");
            test.assertTrue(generate(level, id, at).isValid(), id + " 让开了占地和外圈都挨不着的旧区块");
            // 整座都在起点那个区块里的，没有「占地压着旧区块」这一说，只核外圈。
            if (!corner.equals(at)) {
                // 新世界里四邻也都定过起点了，这一步不算生成过。
                saved(level, corner, "minecraft:structure_starts");
                test.assertTrue(generate(level, id, at).isValid(), id + " 把只定过结构起点的区块当成了生成过的");
                saved(level, corner, "minecraft:full");
                test.assertFalse(generate(level, id, at).isValid(), id + " 压在旧区块上还是落了");
                saved(level, corner, "minecraft:structure_starts");
            }
            saved(level, beside, "minecraft:carvers");
            test.assertFalse(generate(level, id, at).isValid(), id + " 清树、接坡会动到的外圈是旧区块，还是落了");
            // 起点早定过的不翻：铺路推算在聚落生成以后再问，要得到同一个答案。
            saved(level, at, "minecraft:full");
            StructureStart again = generate(level, id, at);
            test.assertTrue(again.isValid() && again.getBoundingBox().equals(box), id + " 生成以后再推算，结论变了");
        }

        // 最宽的大件：伸到第八个区块的占地管得着，原版保证不到的第九个区块不管。
        ChunkPos middle = new ChunkPos(-far, far);
        BoundingBox wide = new BoundingBox(middle.getMinBlockX() - 128, 0, middle.getMinBlockZ() - 128,
                middle.getMaxBlockX() + 128, 64, middle.getMaxBlockZ() + 128);
        saved(level, new ChunkPos(middle.x() + 9, middle.z()), "minecraft:full");
        test.assertTrue(OldGround.under(level, middle, wide).isEmpty(), "第九个区块也拿来拦了");
        ChunkPos edge = new ChunkPos(middle.x() - 8, middle.z() + 8);
        saved(level, edge, "minecraft:full");
        test.assertTrue(OldGround.under(level, middle, wide).equals(Optional.of(edge)), "大件最外一角的旧区块没看见");
        test.succeed();
    }

    private static StructureStart generate(ServerLevel level, Identifier id, ChunkPos chunk) {
        Holder<Structure> structure = level.registryAccess().lookupOrThrow(Registries.STRUCTURE).get(id).orElseThrow();
        var chunks = level.getChunkSource();
        return structure.value().generate(structure, level.dimension(), level.registryAccess(), chunks.getGenerator(),
                chunks.getGenerator().getBiomeSource(), chunks.randomState(), level.getStructureManager(), level.getSeed(),
                chunk, 0, level, biome -> true);
    }

    /** 往存档里写一个只有生成进度的区块。 */
    private static void saved(ServerLevel level, ChunkPos pos, String status) {
        CompoundTag tag = new CompoundTag();
        tag.putString("Status", status);
        level.getChunkSource().chunkMap.write(pos, () -> tag).join();
    }
}
