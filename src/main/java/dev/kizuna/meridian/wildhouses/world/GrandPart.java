package dev.kizuna.meridian.wildhouses.world;

import dev.kizuna.meridian.wildhouses.WildHousesMod;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;

/** 大件的一块。整座的边压在区块边上，所以一个区块正好对着这块里的一柱，只写这一柱。 */
public final class GrandPart extends StructurePiece {
    private static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;

    private final Identifier file;
    /** 这块的 (0,0,0) 落在世界里哪一格。 */
    private final BlockPos origin;
    private final Rotation rotation;

    GrandPart(GrandSite.Part part, BlockPos siteOrigin, Rotation rotation) {
        this(part.file(), HousePiece.toWorld(part.offset(), rotation, siteOrigin), rotation, part.size());
    }

    private GrandPart(Identifier file, BlockPos origin, Rotation rotation, Vec3i size) {
        super(WildHousesMod.GRAND_PART_PIECE, 0, BoundingBox.fromCorners(origin,
                HousePiece.toWorld(new BlockPos(size.getX() - 1, size.getY() - 1, size.getZ() - 1), rotation, origin)));
        this.file = file;
        this.origin = origin;
        this.rotation = rotation;
    }

    public GrandPart(CompoundTag tag) {
        super(WildHousesMod.GRAND_PART_PIECE, tag);
        this.file = tag.read("File", Identifier.CODEC).orElseThrow();
        this.origin = tag.read("Origin", BlockPos.CODEC).orElseThrow();
        this.rotation = Rotation.values()[Math.floorMod(tag.getIntOr("Rot", 0), Rotation.values().length)];
    }

    @Override
    protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
        tag.store("File", Identifier.CODEC, file);
        tag.store("Origin", BlockPos.CODEC, origin);
        tag.putInt("Rot", rotation.ordinal());
    }

    @Override
    public void postProcess(WorldGenLevel level, StructureManager structureManager, ChunkGenerator generator, RandomSource random,
                            BoundingBox chunkBB, ChunkPos chunkPos, BlockPos referencePos) {
        long began = System.nanoTime();
        GrandCells cells = GrandCells.of(level.getLevel().getServer().getResourceManager(), file);
        BlockState[] kinds = cells.kinds().clone();
        for (int i = 0; i < kinds.length; i++) {
            kinds[i] = kinds[i].rotate(rotation);
        }
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        forEach(cells, chunkPos, (x, y, z, kind) -> {
            BlockState state = kinds[kind];
            if (level.getBlockState(pos.set(x, y, z)) != state) {
                level.setBlock(pos, state, FLAGS);
                if (!state.getFluidState().isEmpty()) {
                    level.scheduleTick(pos.immutable(), state.getFluidState().getType(), 0);
                }
            }
        });
        PlacementClock.record("grand.part", System.nanoTime() - began);
    }

    /** 关服、数据包重载时忘掉读过的模板。 */
    public static void forgetRead() {
        GrandCells.forget();
    }

    interface Cell {
        void at(int x, int y, int z, int kind);
    }

    /** 这块落在这个区块里的每一格：世界坐标、第几种方块（没转向的）。 */
    void forEach(GrandCells cells, ChunkPos chunk, Cell each) {
        BlockPos here = SiteHill.local(chunk.getMinBlockX(), chunk.getMinBlockZ(), origin, rotation);
        BlockPos there = SiteHill.local(chunk.getMaxBlockX(), chunk.getMaxBlockZ(), origin, rotation);
        int westX = Math.min(here.getX(), there.getX());
        int northZ = Math.min(here.getZ(), there.getZ());
        BlockPos corner = HousePiece.toWorld(new BlockPos(westX, 0, northZ), rotation, origin);
        // 模板里往东、往南一格，在世界里是往哪边一格。
        BlockPos east = new BlockPos(1, 0, 0).rotate(rotation);
        BlockPos south = new BlockPos(0, 0, 1).rotate(rotation);
        for (int cell : cells.column(westX >> 4, northZ >> 4)) {
            int x = GrandCells.x(cell);
            int z = GrandCells.z(cell);
            each.at(corner.getX() + x * east.getX() + z * south.getX(), corner.getY() + GrandCells.y(cell),
                    corner.getZ() + x * east.getZ() + z * south.getZ(), GrandCells.kind(cell));
        }
    }

    Identifier file() {
        return file;
    }

    Rotation rotation() {
        return rotation;
    }
}
