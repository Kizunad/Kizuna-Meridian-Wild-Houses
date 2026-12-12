package dev.kizuna.meridian.wildhouses.world;

import dev.kizuna.meridian.wildhouses.WildHousesMod;
import dev.kizuna.meridian.wildhouses.layout.HamletLayout;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;

/**
 * 荒村的土路和村心晒场。落地时贴着当时的地表铺：找每格最上面的土、沙、砾，铺成土路（夹几格砂土），清掉上面的草花；
 * 地表是水或找不到土的格子跳过。也记着村心，登记聚落时用。
 */
public final class PathPiece extends StructurePiece {
    /** 从高度图往下找土的最大深度：跨过树干、雪层和草。 */
    private static final int SEARCH = 6;
    private final BlockPos center;
    private final int[] cells;

    public PathPiece(BlockPos center, List<HamletLayout.Cell> cells, int minY, int maxY) {
        super(WildHousesMod.PATH_PIECE, 0, bounds(center, cells, minY, maxY));
        this.center = center;
        this.cells = new int[cells.size() * 2];
        for (int index = 0; index < cells.size(); index++) {
            this.cells[index * 2] = cells.get(index).x();
            this.cells[index * 2 + 1] = cells.get(index).z();
        }
    }

    public PathPiece(CompoundTag tag) {
        super(WildHousesMod.PATH_PIECE, tag);
        this.center = tag.read("Center", BlockPos.CODEC).orElse(BlockPos.ZERO);
        this.cells = tag.getIntArray("Cells").orElse(new int[0]);
    }

    private static BoundingBox bounds(BlockPos center, List<HamletLayout.Cell> cells, int minY, int maxY) {
        int minX = center.getX();
        int maxX = center.getX();
        int minZ = center.getZ();
        int maxZ = center.getZ();
        for (HamletLayout.Cell cell : cells) {
            minX = Math.min(minX, cell.x());
            maxX = Math.max(maxX, cell.x());
            minZ = Math.min(minZ, cell.z());
            maxZ = Math.max(maxZ, cell.z());
        }
        return new BoundingBox(minX, minY - SEARCH, minZ, maxX, maxY + SEARCH, maxZ);
    }

    public BlockPos center() {
        return center;
    }

    public int cellCount() {
        return cells.length / 2;
    }

    public int cellX(int index) {
        return cells[index * 2];
    }

    public int cellZ(int index) {
        return cells[index * 2 + 1];
    }

    @Override
    protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
        tag.store("Center", BlockPos.CODEC, center);
        tag.putIntArray("Cells", cells);
    }

    @Override
    public void postProcess(WorldGenLevel level, StructureManager structureManager, ChunkGenerator generator, RandomSource random,
                            BoundingBox chunkBB, ChunkPos chunkPos, BlockPos referencePos) {
        long began = System.nanoTime();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int index = 0; index < cellCount(); index++) {
            int x = cellX(index);
            int z = cellZ(index);
            if (x < chunkBB.minX() || x > chunkBB.maxX() || z < chunkBB.minZ() || z > chunkBB.maxZ()) {
                continue;
            }
            int top = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) - 1;
            for (int y = top; y > top - SEARCH && y > level.getMinY(); y--) {
                pos.set(x, y, z);
                BlockState ground = level.getBlockState(pos);
                if (ground.liquid()) {
                    break;
                }
                if (!soil(ground)) {
                    continue;
                }
                clearPlant(level, pos.above());
                boolean open = level.getBlockState(pos.above()).isAir();
                // 土路格夹一些砂土，像走得不勤的野路；头上被东西压着的格子只能是砂土（土路头上不能有实心方块）。
                BlockState surface = open && random.nextInt(5) != 0 ? Blocks.DIRT_PATH.defaultBlockState()
                        : Blocks.COARSE_DIRT.defaultBlockState();
                level.setBlock(pos, surface, 2);
                break;
            }
        }
        PlacementClock.record("path", System.nanoTime() - began);
    }

    /** 26.2 的 {@code #dirt} 只剩泥土、砂土、缠根泥土，草方块等归 {@code #grass_blocks}；两者连同苔藓、泥巴都在地表基质标签里。 */
    private static boolean soil(BlockState state) {
        return state.is(BlockTags.SUBSTRATE_OVERWORLD) || state.is(BlockTags.SAND) || state.is(Blocks.GRAVEL)
                || state.is(Blocks.DIRT_PATH);
    }

    private static void clearPlant(WorldGenLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (state.isAir() || !state.canBeReplaced() || state.liquid()) {
            return;
        }
        if (state.getBlock() instanceof DoublePlantBlock) {
            BlockPos upper = pos.above();
            if (level.getBlockState(upper).is(state.getBlock())) {
                level.setBlock(upper, Blocks.AIR.defaultBlockState(), 2);
            }
        }
        level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
    }
}
