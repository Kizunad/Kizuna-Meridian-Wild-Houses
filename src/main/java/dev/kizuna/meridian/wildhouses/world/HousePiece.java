package dev.kizuna.meridian.wildhouses.world;

import dev.kizuna.meridian.wildhouses.WildHousesMod;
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
    /** 地基往下最多填这么深，再深的悬空处（崖边、深坑）不硬填。 */
    static final int MAX_FILL = 24;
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
        // 模板里没有数据结构方块；留空即可。
    }

    @Override
    public void postProcess(WorldGenLevel level, StructureManager structureManager, ChunkGenerator generator, RandomSource random,
                            BoundingBox chunkBB, ChunkPos chunkPos, BlockPos referencePos) {
        fillFoundation(level, chunkBB);
        super.postProcess(level, structureManager, generator, random, chunkBB, chunkPos, referencePos);
    }

    /** 占地每一列：地基那层若是空的先铺草皮（模板在那格有方块会盖掉），往下把空洞填成泥土。 */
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
                for (int depth = 1; depth <= MAX_FILL; depth++) {
                    pos.set(x, baseY - depth, z);
                    if (pos.getY() <= level.getMinY() || !fillable(level.getBlockState(pos))) {
                        break;
                    }
                    level.setBlock(pos, Blocks.DIRT.defaultBlockState(), 2);
                }
            }
        }
    }

    /** 空气、液体、草花雪层这类可直接替换的方块，以及树叶。 */
    static boolean fillable(BlockState state) {
        return state.isAir() || state.liquid() || state.canBeReplaced() || state.is(BlockTags.LEAVES);
    }
}
