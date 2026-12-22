package dev.kizuna.meridian.wildhouses.world;

import dev.kizuna.meridian.wildhouses.WildHousesMod;
import dev.kizuna.meridian.wildhouses.api.WildHouse;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.StructureMode;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.TemplateStructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockIgnoreProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;

/**
 * 一间屋（或整座驿站）的模板块。模板 y=0 是整层地面，压在地表最高实心方块那一层；放模板前先把占地下面的空洞、水和草木填成泥土，
 * 模板自带的空气再把占地里高出地基的土和树清掉，这就是「自由平整」。方块实体照模板原样放。
 */
public final class HousePiece extends TemplateStructurePiece {
    private final String house;
    private final Rotation rotation;

    public HousePiece(StructureTemplateManager templates, Identifier template, String house, BlockPos origin, Rotation rotation) {
        super(WildHousesMod.HOUSE_PIECE, 0, templates, template, template.toString(), settings(rotation), origin);
        this.house = house;
        this.rotation = rotation;
    }

    public HousePiece(StructureTemplateManager templates, CompoundTag tag) {
        super(WildHousesMod.HOUSE_PIECE, tag, templates, location -> settings(rotationOf(tag)));
        this.house = tag.getStringOr("House", "");
        this.rotation = rotationOf(tag);
    }

    private static Rotation rotationOf(CompoundTag tag) {
        int index = tag.getIntOr("Rot", 0);
        return Rotation.values()[Math.floorMod(index, Rotation.values().length)];
    }

    /**
     * 形状已知：模板内部本就自洽，只更新与外界相接的边。否则逐块按邻居重算形状，
     * 跨区块的墙上木牌、门的另一半在邻区块尚未落地时会被判作悬空拆掉（和原版拼图结构同一设定）。
     */
    static StructurePlaceSettings settings(Rotation rotation) {
        return new StructurePlaceSettings().setRotation(rotation).setMirror(Mirror.NONE).setKnownShape(true)
                .addProcessor(BlockIgnoreProcessor.STRUCTURE_BLOCK);
    }

    public String house() {
        return house;
    }

    public Rotation rotation() {
        return rotation;
    }

    public BlockPos origin() {
        return templatePosition;
    }

    /**
     * 模板里「数据」模式结构方块的标记（名字、世界坐标），按模板里的顺序。落块时这些结构方块被扔掉不放，
     * 标记只在这里查得到；只读模板，世界生成线程上也能调。
     */
    public List<WildHouse.Anchor> markers() {
        List<WildHouse.Anchor> found = new ArrayList<>();
        for (StructureTemplate.StructureBlockInfo info : template.filterBlocks(templatePosition, placeSettings, Blocks.STRUCTURE_BLOCK)) {
            CompoundTag tag = info.nbt();
            if (tag == null || tag.read("mode", StructureMode.LEGACY_CODEC).orElse(null) != StructureMode.DATA) {
                continue;
            }
            String name = tag.getStringOr("metadata", "").strip();
            if (!name.isEmpty()) {
                found.add(new WildHouse.Anchor(name, info.pos().immutable()));
            }
        }
        return found;
    }

    /** 模板内坐标换成世界坐标。 */
    public BlockPos toWorld(BlockPos local) {
        return StructureTemplate.transform(local, Mirror.NONE, rotation, BlockPos.ZERO).offset(templatePosition);
    }

    @Override
    protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
        super.addAdditionalSaveData(context, tag);
        tag.putString("House", house);
        tag.putInt("Rot", rotation.ordinal());
    }

    @Override
    protected void handleDataMarker(String marker, BlockPos pos, net.minecraft.world.level.ServerLevelAccessor level,
                                    RandomSource random, BoundingBox chunkBB) {
        // 标记在登记时由 markers() 从模板里读，落块时不做事。
    }

    @Override
    public void postProcess(WorldGenLevel level, StructureManager structureManager, ChunkGenerator generator, RandomSource random,
                            BoundingBox chunkBB, ChunkPos chunkPos, BlockPos referencePos) {
        long began = System.nanoTime();
        fillFoundation(level, chunkBB);
        long filled = System.nanoTime();
        super.postProcess(level, structureManager, generator, random, chunkBB, chunkPos, referencePos);
        long placed = System.nanoTime();
        underpin(level, chunkBB);
        PlacementClock.record(clockKind() + ".foundation", filled - began + System.nanoTime() - placed);
        PlacementClock.record(clockKind() + ".template", placed - filled);
    }

    /** 耗时账里的类别：驿站整座，或荒村的一间屋。 */
    private String clockKind() {
        return StationStructure.PIECE.equals(house) ? "station" : "house";
    }

    /** 占地每一列：地基那层若是空的先铺草皮（模板在那格有方块会盖掉），往下把空洞填成和底下实地一样的土石。 */
    private void fillFoundation(WorldGenLevel level, BoundingBox chunkBB) {
        int baseY = templatePosition.getY();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int fromX = Math.max(boundingBox.minX(), chunkBB.minX());
        int toX = Math.min(boundingBox.maxX(), chunkBB.maxX());
        int fromZ = Math.max(boundingBox.minZ(), chunkBB.minZ());
        int toZ = Math.min(boundingBox.maxZ(), chunkBB.maxZ());
        for (int x = fromX; x <= toX; x++) {
            for (int z = fromZ; z <= toZ; z++) {
                pos.set(x, baseY, z);
                if (fillable(level.getBlockState(pos))) {
                    level.setBlock(pos, Blocks.GRASS_BLOCK.defaultBlockState(), 2);
                }
                fillDown(level, pos, x, baseY - 1, z);
            }
        }
    }

    /**
     * 模板落下以后再补一遍：模板地面层那一格是空气（模板自带的空气盖掉了先铺的草皮），上面一格却有实心方块（台阶、门槛、地板），
     * 这一列从地面层往下填到实地，不让屋子踩在空里。
     */
    private void underpin(WorldGenLevel level, BoundingBox chunkBB) {
        int baseY = templatePosition.getY();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos above = new BlockPos.MutableBlockPos();
        int fromX = Math.max(boundingBox.minX(), chunkBB.minX());
        int toX = Math.min(boundingBox.maxX(), chunkBB.maxX());
        int fromZ = Math.max(boundingBox.minZ(), chunkBB.minZ());
        int toZ = Math.min(boundingBox.maxZ(), chunkBB.maxZ());
        for (int x = fromX; x <= toX; x++) {
            for (int z = fromZ; z <= toZ; z++) {
                BlockState floor = level.getBlockState(pos.set(x, baseY, z));
                // 这时地面层里的水只会是模板自己的（原来的水在落模板前已铺成草皮）：荷叶有碰撞，别把底下的池水填成土石。
                if (!fillable(floor) || floor.liquid()) {
                    continue;
                }
                above.set(x, baseY + 1, z);
                if (level.getBlockState(above).getCollisionShape(level, above).isEmpty()) {
                    continue;
                }
                fillDown(level, pos, x, baseY, z);
            }
        }
    }

    /**
     * 从 top 往下把可替换的格子填实，最多 {@link GroundSettings#maxFill} 格。先往下找到实地，用实地同类的土石填
     * （露石头的填石头、沙地填沙，草皮、菌丝底下一律填泥土），找不到实地就填泥土。
     */
    private static void fillDown(WorldGenLevel level, BlockPos.MutableBlockPos pos, int x, int top, int z) {
        int maxFill = GroundSettings.current().maxFill();
        int bottom = top;
        while (top - bottom < maxFill && bottom > level.getMinY() && fillable(level.getBlockState(pos.set(x, bottom, z)))) {
            bottom--;
        }
        if (bottom == top && !fillable(level.getBlockState(pos.set(x, top, z)))) {
            return;
        }
        BlockState soil = soil(level.getBlockState(pos.set(x, bottom, z)));
        for (int y = top; y > bottom; y--) {
            level.setBlock(pos.set(x, y, z), soil, 2);
        }
    }

    /** 填地基用的土石：和底下的实地一样；草皮、菌丝、灰化土这类地皮、看不出来的都用泥土。 */
    static BlockState soil(BlockState below) {
        if (below.is(BlockTags.BASE_STONE_OVERWORLD) || below.is(BlockTags.SAND) || below.is(Blocks.GRAVEL)
                || below.is(BlockTags.TERRACOTTA) || below.is(Blocks.DIRT) || below.is(Blocks.COARSE_DIRT)) {
            return below.getBlock().defaultBlockState();
        }
        return Blocks.DIRT.defaultBlockState();
    }

    /** 空气、液体、草花雪层这类可直接替换的方块，以及树叶。 */
    static boolean fillable(BlockState state) {
        return state.isAir() || state.liquid() || state.canBeReplaced() || state.is(BlockTags.LEAVES);
    }
}
