package dev.kizuna.meridian.wildhouses.world;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.kizuna.meridian.wildhouses.WildHousesMod;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;

/** 拼在主模板上的另一份模板（荒宅底下的密道）：跟着主模板一起转，后落，只写指定的几个盒子，盒子里的空气也写。 */
public final class SitePart extends StructurePiece {
    /**
     * 主模板坐标里怎么拼。
     * @param offset 这份模板的原点落在主模板的哪一格
     * @param boxes  只写这几个盒子（这份模板自己的坐标，含两头）
     */
    public record Joined(Identifier template, BlockPos offset, List<Box> boxes) {
        public static final Codec<Joined> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Identifier.CODEC.fieldOf("template").forGetter(Joined::template),
                BlockPos.CODEC.fieldOf("offset").forGetter(Joined::offset),
                Box.CODEC.listOf(1, 16).fieldOf("boxes").forGetter(Joined::boxes)
        ).apply(instance, Joined::new));

        /** 连主模板一起占多大（从主模板原点算）。 */
        Vec3i reach(Vec3i size) {
            int x = size.getX();
            int y = size.getY();
            int z = size.getZ();
            for (Box box : boxes) {
                x = Math.max(x, offset.getX() + box.to().getX() + 1);
                y = Math.max(y, offset.getY() + box.to().getY() + 1);
                z = Math.max(z, offset.getZ() + box.to().getZ() + 1);
            }
            return new Vec3i(x, y, z);
        }
    }

    public record Box(BlockPos from, BlockPos to) {
        static final Codec<Box> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                BlockPos.CODEC.fieldOf("from").forGetter(Box::from),
                BlockPos.CODEC.fieldOf("to").forGetter(Box::to)
        ).apply(instance, Box::new));
    }

    private final Joined joined;
    private final BlockPos origin;
    private final Rotation rotation;
    /** 地面层的世界高；主模板占的那片（它自己填过地基，不再填）。 */
    private final int floor;
    private final BoundingBox main;

    /** mainOrigin、main 是主模板的原点和占地。 */
    SitePart(Joined joined, BlockPos mainOrigin, Rotation rotation, int floor, BoundingBox main) {
        super(WildHousesMod.PART_PIECE, 0, around(joined, HousePiece.toWorld(joined.offset(), rotation, mainOrigin), rotation));
        this.joined = joined;
        this.origin = HousePiece.toWorld(joined.offset(), rotation, mainOrigin);
        this.rotation = rotation;
        this.floor = floor;
        this.main = main;
    }

    public SitePart(CompoundTag tag) {
        super(WildHousesMod.PART_PIECE, tag);
        this.joined = tag.read("Joined", Joined.CODEC).orElseThrow();
        this.origin = tag.read("Origin", BlockPos.CODEC).orElseThrow();
        this.rotation = Rotation.values()[Math.floorMod(tag.getIntOr("Rot", 0), Rotation.values().length)];
        this.floor = tag.getIntOr("Floor", 0);
        this.main = tag.read("Main", BoundingBox.CODEC).orElseThrow();
    }

    private static List<BoundingBox> world(Joined joined, BlockPos origin, Rotation rotation) {
        return joined.boxes().stream().map(box -> BoundingBox.fromCorners(HousePiece.toWorld(box.from(), rotation, origin),
                HousePiece.toWorld(box.to(), rotation, origin))).toList();
    }

    private static BoundingBox around(Joined joined, BlockPos origin, Rotation rotation) {
        return BoundingBox.encapsulatingBoxes(world(joined, origin, rotation)).orElseThrow();
    }

    /** 要写的几个盒子，世界坐标。 */
    List<BoundingBox> boxes() {
        return world(joined, origin, rotation);
    }

    Joined joined() {
        return joined;
    }

    BlockPos origin() {
        return origin;
    }

    Rotation rotation() {
        return rotation;
    }

    @Override
    protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
        tag.store("Joined", Joined.CODEC, joined);
        tag.store("Origin", BlockPos.CODEC, origin);
        tag.putInt("Rot", rotation.ordinal());
        tag.putInt("Floor", floor);
        tag.store("Main", BoundingBox.CODEC, main);
    }

    @Override
    public void postProcess(WorldGenLevel level, StructureManager structureManager, ChunkGenerator generator, RandomSource random,
                            BoundingBox chunkBB, ChunkPos chunkPos, BlockPos referencePos) {
        fill(level, chunkBB);
        var template = level.getLevel().getStructureManager().getOrCreate(joined.template());
        for (BoundingBox box : boxes()) {
            if (!box.intersects(chunkBB)) {
                continue;
            }
            BoundingBox here = new BoundingBox(Math.max(box.minX(), chunkBB.minX()), Math.max(box.minY(), chunkBB.minY()), Math.max(box.minZ(), chunkBB.minZ()),
                    Math.min(box.maxX(), chunkBB.maxX()), Math.min(box.maxY(), chunkBB.maxY()), Math.min(box.maxZ(), chunkBB.maxZ()));
            StructurePlaceSettings settings = HousePiece.settings(rotation).setBoundingBox(here);
            template.placeInWorld(level, origin, referencePos, settings, random, 2);
        }
    }

    /** 主模板占地以外、比地面层低的地先垫到地面层，洞顶不露出来。 */
    private void fill(WorldGenLevel level, BoundingBox chunkBB) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = Math.max(boundingBox.minX(), chunkBB.minX()); x <= Math.min(boundingBox.maxX(), chunkBB.maxX()); x++) {
            for (int z = Math.max(boundingBox.minZ(), chunkBB.minZ()); z <= Math.min(boundingBox.maxZ(), chunkBB.maxZ()); z++) {
                if (main.isInside(x, main.minY(), z)) {
                    continue;
                }
                if (HousePiece.fillable(level.getBlockState(pos.set(x, floor, z)))) {
                    level.setBlock(pos, Blocks.GRASS_BLOCK.defaultBlockState(), 2);
                }
                HousePiece.fillDown(level, pos, x, floor - 1, z);
            }
        }
    }
}
