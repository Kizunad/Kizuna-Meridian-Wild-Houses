package dev.kizuna.meridian.wildhouses.world;

import dev.kizuna.meridian.wildhouses.WildHousesMod;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;

/**
 * 大件脚下和四周的地，先于各块落：轮廓里从底往下垫到实地；轮廓外一圈，高的削、低的垫，越远越靠近原来的地面。
 * 每个区块只看、只改自己的列，生成的先后不影响结果。
 */
public final class GrandGround extends StructurePiece {
    /** 往外一格允许高出、低下这么多。 */
    private static final double SLOPE = 0.85;

    private final Identifier site;
    private final BlockPos origin;
    private final Rotation rotation;

    GrandGround(Identifier site, BoundingBox box, BlockPos origin, Rotation rotation) {
        super(WildHousesMod.GRAND_GROUND_PIECE, 0, box.inflatedBy(GrandSite.REACH, 0, GrandSite.REACH));
        this.site = site;
        this.origin = origin;
        this.rotation = rotation;
    }

    public GrandGround(CompoundTag tag) {
        super(WildHousesMod.GRAND_GROUND_PIECE, tag);
        this.site = tag.read("Site", Identifier.CODEC).orElseThrow();
        this.origin = tag.read("Origin", BlockPos.CODEC).orElseThrow();
        this.rotation = Rotation.values()[Math.floorMod(tag.getIntOr("Rot", 0), Rotation.values().length)];
    }

    @Override
    protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
        tag.store("Site", Identifier.CODEC, site);
        tag.store("Origin", BlockPos.CODEC, origin);
        tag.putInt("Rot", rotation.ordinal());
    }

    BlockPos origin() {
        return origin;
    }

    Rotation rotation() {
        return rotation;
    }

    /** 整座的占地，不含接坡那一圈。 */
    BoundingBox footprint() {
        return boundingBox.inflatedBy(-GrandSite.REACH, 0, -GrandSite.REACH);
    }

    @Override
    public void postProcess(WorldGenLevel level, StructureManager structureManager, ChunkGenerator generator, RandomSource random,
                            BoundingBox chunkBB, ChunkPos chunkPos, BlockPos referencePos) {
        // 数据包里撤掉了这一处：已经生成的不动，没生成的不再管。
        GrandStructure structure = GrandStructure.of(level.getLevel(), site).orElse(null);
        if (structure == null) {
            return;
        }
        long began = System.nanoTime();
        GrandSite shape = structure.site();
        int floor = origin.getY() + structure.ground();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = Math.max(boundingBox.minX(), chunkBB.minX()); x <= Math.min(boundingBox.maxX(), chunkBB.maxX()); x++) {
            for (int z = Math.max(boundingBox.minZ(), chunkBB.minZ()); z <= Math.min(boundingBox.maxZ(), chunkBB.maxZ()); z++) {
                BlockPos local = SiteHill.local(x, z, origin, rotation);
                double away = shape.away(local.getX(), local.getZ());
                if (away == 0) {
                    HousePiece.fillDown(level, pos, x, origin.getY() - 1, z);
                } else if (away <= GrandSite.REACH) {
                    int slack = (int) Math.floor(away * SLOPE + SiteHill.rough(x, z));
                    SiteHill.raise(level, pos, x, z, floor - slack);
                    cut(level, pos, x, z, floor + slack);
                }
            }
        }
        PlacementClock.record("grand.ground", System.nanoTime() - began);
    }

    /** 高过 top 的削掉，连上头的草木；露出来的土面照原来的地皮铺。 */
    private static void cut(WorldGenLevel level, BlockPos.MutableBlockPos pos, int x, int z, int top) {
        int surface = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
        int ground = surface;
        while (ground > top && SiteHill.loose(level.getBlockState(pos.set(x, ground, z)))) {
            ground--;
        }
        if (ground <= top) {
            return;
        }
        BlockState skin = level.getBlockState(pos.set(x, ground, z));
        for (int y = surface; y > top; y--) {
            if (!level.getBlockState(pos.set(x, y, z)).isAir()) {
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
            }
        }
        if (!HousePiece.fillable(level.getBlockState(pos.set(x, top, z)))) {
            level.setBlock(pos, skin, 2);
        }
    }
}
