package dev.kizuna.meridian.wildhouses.world;

import dev.kizuna.meridian.wildhouses.WildHousesMod;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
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
 * 嵌在崖里、贴在崖上的模板外头那层山：先于模板落地。门前露天的一片清到见天；山体盖不住洞壳的地方，
 * 用当地的土石盖过洞顶，往外按坡度抹到原来的地面。贴崖的只往后、往两边补，台子前头和底下空着；
 * 峰顶的、跨涧的（山从第 0 排起）垫在模板底下，四面往下抹成山坡。只加高、不削低门前以外的地。
 */
public final class SiteHill extends StructurePiece {
    /** 洞顶高低按这么大一格记。 */
    static final int CELL = 4;
    /** 盖的山往外最多抹这么远。 */
    static final int REACH = 9;
    /** 往外一格低这么多；门脸两侧朝前的陡得多。 */
    private static final double SLOPE = 1.3;
    private static final double FACE = 3;
    /** 草皮底下的泥。 */
    private static final int SOIL = 3;

    private final BlockPos origin;
    private final Rotation rotation;
    private final Vec3i size;
    private final int ground;
    private final Shape shape;

    /**
     * 模板坐标里的形状。
     * @param front 山从这一排（z）起，往前是门前
     * @param openX 门前露天那片从哪列到哪列（两个数）；没有露天的为空；front 是 0 时是涧从哪列到哪列，两头朝涧里是陡崖
     * @param roof  每 {@link #CELL}×{@link #CELL} 一格里壳子最高的 y，先 x 后 z；没有壳子的 -1
     */
    record Shape(int front, List<Integer> openX, List<Integer> roof) {}

    SiteHill(BlockPos origin, Rotation rotation, Vec3i size, int ground, Shape shape) {
        super(WildHousesMod.HILL_PIECE, 0, box(origin, rotation, size));
        this.origin = origin;
        this.rotation = rotation;
        this.size = size;
        this.ground = ground;
        this.shape = shape;
    }

    public SiteHill(CompoundTag tag) {
        super(WildHousesMod.HILL_PIECE, tag);
        this.origin = tag.read("Origin", BlockPos.CODEC).orElse(BlockPos.ZERO);
        this.rotation = Rotation.values()[Math.floorMod(tag.getIntOr("Rot", 0), Rotation.values().length)];
        this.size = tag.read("Size", Vec3i.CODEC).orElse(Vec3i.ZERO);
        this.ground = tag.getIntOr("Ground", 0);
        this.shape = new Shape(tag.getIntOr("Front", 0), ints(tag, "OpenX"), ints(tag, "Roof"));
    }

    private static List<Integer> ints(CompoundTag tag, String key) {
        return java.util.Arrays.stream(tag.getIntArray(key).orElse(new int[0])).boxed().toList();
    }

    private static BoundingBox box(BlockPos origin, Rotation rotation, Vec3i size) {
        return BoundingBox.fromCorners(origin, HousePiece.toWorld(new BlockPos(size.getX() - 1, size.getY() + 2, size.getZ() - 1), rotation, origin))
                .inflatedBy(REACH, 0, REACH);
    }

    @Override
    protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
        tag.store("Origin", BlockPos.CODEC, origin);
        tag.putInt("Rot", rotation.ordinal());
        tag.store("Size", Vec3i.CODEC, size);
        tag.putInt("Ground", ground);
        tag.putInt("Front", shape.front());
        tag.putIntArray("OpenX", shape.openX().stream().mapToInt(Integer::intValue).toArray());
        tag.putIntArray("Roof", shape.roof().stream().mapToInt(Integer::intValue).toArray());
    }

    @Override
    public void postProcess(WorldGenLevel level, StructureManager structureManager, ChunkGenerator generator, RandomSource random,
                            BoundingBox chunkBB, ChunkPos chunkPos, BlockPos referencePos) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = Math.max(boundingBox.minX(), chunkBB.minX()); x <= Math.min(boundingBox.maxX(), chunkBB.maxX()); x++) {
            for (int z = Math.max(boundingBox.minZ(), chunkBB.minZ()); z <= Math.min(boundingBox.maxZ(), chunkBB.maxZ()); z++) {
                BlockPos local = local(x, z, origin, rotation);
                if (open(local.getX(), local.getZ())) {
                    clear(level, pos, x, z);
                } else {
                    int top = cover(shape, size, local.getX(), local.getZ(), rough(x, z));
                    if (top > (shape.front() == 0 ? Integer.MIN_VALUE : ground)) {
                        raise(level, pos, x, z, origin.getY() + top);
                    }
                }
            }
        }
    }

    /** 世界里的一列在模板坐标里是哪一列。 */
    static BlockPos local(int x, int z, BlockPos origin, Rotation rotation) {
        Rotation back = switch (rotation) {
            case CLOCKWISE_90 -> Rotation.COUNTERCLOCKWISE_90;
            case COUNTERCLOCKWISE_90 -> Rotation.CLOCKWISE_90;
            default -> rotation;
        };
        return new BlockPos(x - origin.getX(), 0, z - origin.getZ()).rotate(back);
    }

    private boolean open(int x, int z) {
        return !shape.openX().isEmpty() && x >= shape.openX().getFirst() && x <= shape.openX().getLast() && z >= 0 && z < shape.front();
    }

    /** 盖过洞顶的山在这一列该有多高（模板的 y）；用不着盖的是最小整数。uneven 是 0 到 1 的高低不平。 */
    static int cover(Shape shape, Vec3i size, int x, int z, double uneven) {
        int across = Mth.positiveCeilDiv(size.getX(), CELL);
        // 贴崖的：台子前头不补。
        if (shape.openX().isEmpty() && shape.front() > 0 && z < shape.front()) {
            return Integer.MIN_VALUE;
        }
        double best = Double.NEGATIVE_INFINITY;
        for (int cell = 0; cell < shape.roof().size(); cell++) {
            int roof = shape.roof().get(cell);
            int minZ = Math.max(cell / across * CELL, shape.front());
            int maxZ = Math.min(cell / across * CELL + CELL, size.getZ()) - 1;
            if (roof < 0 || maxZ < minZ) {
                continue;
            }
            int minX = cell % across * CELL;
            int maxX = Math.min(minX + CELL, size.getX()) - 1;
            double dx = Math.max(0, Math.max(minX - x, x - maxX));
            double dz = Math.max(0, Math.max(minZ - z, z - maxZ));
            // 门脸那一面朝前的是陡崖，不往门前铺开。
            boolean chasm = shape.front() == 0 && !shape.openX().isEmpty() && x >= shape.openX().getFirst() && x <= shape.openX().getLast();
            double fall = shape.front() > 0 && z < shape.front() ? FACE * dz + SLOPE * dx : chasm ? FACE * dx + SLOPE * dz : SLOPE * Math.sqrt(dx * dx + dz * dz);
            best = Math.max(best, roof + 1 - fall + (dx + dz > 0 ? uneven : 0));
        }
        return best == Double.NEGATIVE_INFINITY ? Integer.MIN_VALUE : (int) Math.floor(best);
    }

    /** 按坐标定的 0 到 1：三格左右一起伏，跨区块接得上。 */
    static double rough(int x, int z) {
        return 0.5 + 0.25 * Math.sin(x * 0.9 + z * 0.4) + 0.25 * Math.sin(z * 1.1 - x * 0.3 + 1.7);
    }

    /** 门前：地面以上清空到天。 */
    private void clear(WorldGenLevel level, BlockPos.MutableBlockPos pos, int x, int z) {
        for (int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z); y > origin.getY() + ground; y--) {
            if (!level.getBlockState(pos.set(x, y, z)).isAir()) {
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
            }
        }
    }

    /** 从这一列的实地盖到 top：露土的地方里头是石头、面上是泥和草皮，露石头、沙子的照原样往上堆。立着的树干留着。 */
    static void raise(WorldGenLevel level, BlockPos.MutableBlockPos pos, int x, int z, int top) {
        int base = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        while (base > level.getMinY() && loose(level.getBlockState(pos.set(x, base, z)))) {
            base--;
        }
        if (base >= top) {
            return;
        }
        BlockState skin = level.getBlockState(pos.set(x, base, z));
        BlockState soil = HousePiece.soil(skin);
        boolean earthy = soil.is(Blocks.DIRT) || soil.is(Blocks.COARSE_DIRT);
        if (earthy) {
            level.setBlock(pos, soil, 2);
        }
        for (int y = base + 1; y <= top; y++) {
            if (level.getBlockState(pos.set(x, y, z)).is(BlockTags.LOGS)) {
                continue;
            }
            BlockState fill = !earthy ? soil : y == top ? Blocks.GRASS_BLOCK.defaultBlockState() : y > top - SOIL ? soil : Blocks.STONE.defaultBlockState();
            level.setBlock(pos, fill, 2);
        }
    }

    static boolean loose(BlockState state) {
        return HousePiece.fillable(state) || state.is(BlockTags.LOGS);
    }
}
