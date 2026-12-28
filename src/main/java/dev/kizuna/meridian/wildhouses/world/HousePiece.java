package dev.kizuna.meridian.wildhouses.world;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.kizuna.meridian.wildhouses.WildHousesMod;
import dev.kizuna.meridian.wildhouses.api.WildHouse;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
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
    private final Optional<Water> water;
    /** 地面层在模板里的 y；屋子都是 0，有地下部分的才往上。 */
    private final int ground;
    /** 悬在崖上的：底下不填土，最底一格的藤往下接到能踩的地方。 */
    private final boolean hanging;
    /** 模板沿边几圈自带的土石掺成当地的地皮，不留一块方方正正的异色。 */
    private final boolean mixed;
    /** 露天的前庭往外要削成缓坡：只有埋在平地底下的才削，嵌进山坡的洞顶上本来就该是山。 */
    private final boolean sloped;
    /** 沿边掺几圈。 */
    static final int MIXED = 3;

    /** 水边的模板：水面在模板里的高（两角的 y）和水的范围，未转向的模板坐标。这一片不填土，水面层的原木桩接到河底。 */
    public record Water(BlockPos from, BlockPos to, List<BlockPos> piles, List<Integer> bank) {
        public static final Codec<Water> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                BlockPos.CODEC.fieldOf("from").forGetter(Water::from),
                BlockPos.CODEC.fieldOf("to").forGetter(Water::to),
                BlockPos.CODEC.listOf().optionalFieldOf("piles", List.of()).forGetter(Water::piles),
                Codec.INT.listOf(2, 2).optionalFieldOf("bank", List.of(0, 1)).forGetter(Water::bank)
        ).apply(instance, Water::new));
    }

    public HousePiece(StructureTemplateManager templates, Identifier template, String house, BlockPos origin, Rotation rotation) {
        this(templates, template, house, origin, rotation, Optional.empty(), 0, false, false, false);
    }

    public HousePiece(StructureTemplateManager templates, Identifier template, String house, BlockPos origin, Rotation rotation,
                      Optional<Water> water, int ground, boolean hanging, boolean mixed, boolean sloped) {
        super(WildHousesMod.HOUSE_PIECE, 0, templates, template, template.toString(), settings(rotation), origin);
        this.house = house;
        this.rotation = rotation;
        this.water = water;
        this.ground = ground;
        this.hanging = hanging;
        this.mixed = mixed;
        this.sloped = sloped;
    }

    public HousePiece(StructureTemplateManager templates, CompoundTag tag) {
        super(WildHousesMod.HOUSE_PIECE, tag, templates, location -> settings(rotationOf(tag)));
        this.house = tag.getStringOr("House", "");
        this.rotation = rotationOf(tag);
        this.water = tag.read("Water", Water.CODEC);
        this.ground = tag.getIntOr("Ground", 0);
        this.hanging = tag.getBooleanOr("Hanging", false);
        this.mixed = tag.getBooleanOr("Mixed", false);
        this.sloped = tag.getBooleanOr("Sloped", false);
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
        return toWorld(local, rotation, templatePosition);
    }

    static BlockPos toWorld(BlockPos local, Rotation rotation, BlockPos origin) {
        return StructureTemplate.transform(local, Mirror.NONE, rotation, BlockPos.ZERO).offset(origin);
    }

    @Override
    protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
        super.addAdditionalSaveData(context, tag);
        tag.putString("House", house);
        tag.putInt("Rot", rotation.ordinal());
        water.ifPresent(range -> tag.store("Water", Water.CODEC, range));
        if (ground != 0) {
            tag.putInt("Ground", ground);
        }
        if (hanging) {
            tag.putBoolean("Hanging", true);
        }
        if (mixed) {
            tag.putBoolean("Mixed", true);
        }
        if (sloped) {
            tag.putBoolean("Sloped", true);
        }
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
        boolean alone = SiteStructure.PIECE.equals(house) && !hanging;
        java.util.Map<BlockPos, BlockState> skins = alone ? skins(level, chunkBB) : java.util.Map.of();
        if (!hanging) {
            fillFoundation(level, chunkBB, skins);
        }
        if (ground > 0 || hanging) {
            fell(level, chunkBB);
        }
        if (sloped) {
            grade(level, chunkBB);
        }
        long filled = System.nanoTime();
        super.postProcess(level, structureManager, generator, random, chunkBB, chunkPos, referencePos);
        clingVines(level, chunkBB);
        long placed = System.nanoTime();
        if (hanging) {
            hangVines(level, chunkBB);
        } else if (ground == 0) {
            // 有地下部分的不补：地面层空着的是下去的口子，填了就堵死了。
            underpin(level, chunkBB);
        }
        if (alone) {
            reskin(level, skins);
        }
        water.ifPresent(range -> drivePiles(level, chunkBB, range.piles()));
        PlacementClock.record(clockKind() + ".foundation", filled - began + System.nanoTime() - placed);
        PlacementClock.record(clockKind() + ".template", placed - filled);
    }

    /**
     * 有地下部分的、悬着的模板，地面以上有大片不写的格子，落模板削不掉那里的树；整地又把占地里的格子都当成模板自己的，
     * 只清树叶，会留下一片光树干。所以落模板前先把占地里的野树砍干净。种树在落模板前一步，本区块里的树干这时都长齐了。
     */
    private void fell(WorldGenLevel level, BoundingBox chunkBB) {
        int bottom = boundingBox.minY() + (hanging ? 0 : ground + 1);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = Math.max(boundingBox.minX(), chunkBB.minX()); x <= Math.min(boundingBox.maxX(), chunkBB.maxX()); x++) {
            for (int z = Math.max(boundingBox.minZ(), chunkBB.minZ()); z <= Math.min(boundingBox.maxZ(), chunkBB.maxZ()); z++) {
                for (int y = boundingBox.maxY(); y > level.getMinY(); y--) {
                    BlockState state = level.getBlockState(pos.set(x, y, z));
                    if (SettlementGroundwork.trunk(state) || SettlementGroundwork.natural(state) || state.is(Blocks.VINE) && !state.canSurvive(level, pos)) {
                        level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
                    } else if (y <= bottom) {
                        // 树干从占地底下长上来的一路砍到根，碰到别的就停。
                        break;
                    }
                }
            }
        }
    }

    /**
     * 贴着隔壁区块那面墙的藤：落这个区块时墙还没来，原版收尾看邻格把它摘了。照模板补回去；墙随后就到。
     */
    private void clingVines(WorldGenLevel level, BoundingBox chunkBB) {
        for (StructureTemplate.StructureBlockInfo info : template.filterBlocks(templatePosition, placeSettings, Blocks.VINE)) {
            if (chunkBB.isInside(info.pos()) && level.getBlockState(info.pos()).isAir()) {
                level.setBlock(info.pos(), info.state(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS
                        | net.minecraft.world.level.block.Block.UPDATE_KNOWN_SHAPE);
            }
        }
    }

    /** 耗时账里的类别：驿站整座，或荒村的一间屋。 */
    private String clockKind() {
        return StationStructure.PIECE.equals(house) ? "station" : SiteStructure.PIECE.equals(house) ? "site" : "house";
    }

    /** 水的范围（世界坐标，只有一层）；不是水边的模板为 null。 */
    private BoundingBox waterBox() {
        return water.map(range -> BoundingBox.fromCorners(toWorld(range.from()), toWorld(range.to()))).orElse(null);
    }

    /** 桩子往下接到河底，用桩子那一格自己的方块。水面层别的木头（水车轮圈、船身）不接。 */
    private void drivePiles(WorldGenLevel level, BoundingBox chunkBB, List<BlockPos> piles) {
        for (BlockPos pile : piles) {
            BlockPos top = toWorld(pile);
            if (!chunkBB.isInside(top)) {
                continue;
            }
            BlockState state = level.getBlockState(top);
            BlockPos.MutableBlockPos pos = top.mutable().move(Direction.DOWN);
            int bottom = Math.max(level.getMinY(), top.getY() - GroundSettings.current().maxFill());
            while (pos.getY() > bottom && fillable(level.getBlockState(pos))) {
                level.setBlock(pos, state, 2);
                pos.move(Direction.DOWN);
            }
        }
    }

    /** 藤长过这么多格，旁边的崖面留一格能站的凸石歇脚。 */
    private static final int REST = 6;

    /** 模板最底一格的藤往下接，直到碰着实地；接得长的隔几格在旁边留一格凸石，不会轻功的人也爬得上来。 */
    private void hangVines(WorldGenLevel level, BoundingBox chunkBB) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int from = templatePosition.getY();
        for (int x = Math.max(boundingBox.minX(), chunkBB.minX()); x <= Math.min(boundingBox.maxX(), chunkBB.maxX()); x++) {
            for (int z = Math.max(boundingBox.minZ(), chunkBB.minZ()); z <= Math.min(boundingBox.maxZ(), chunkBB.maxZ()); z++) {
                BlockState vine = level.getBlockState(pos.set(x, from, z));
                if (!vine.is(Blocks.VINE)) {
                    continue;
                }
                for (int y = from - 1; y > from - GroundSettings.current().maxFill() && level.getBlockState(pos.set(x, y, z)).isAir(); y--) {
                    level.setBlock(pos, vine, 2);
                    if ((from - y) % REST == 0) {
                        BlockPos rest = pos.relative(rotation.rotate(Direction.EAST));
                        BlockState rock = level.getBlockState(rest.relative(rotation.rotate(Direction.SOUTH)));
                        // 崖面得在藤的正后方，凸石才有处长。
                        if (level.getBlockState(rest).isAir() && !fillable(rock)) {
                            level.setBlock(rest, soil(rock).is(Blocks.DIRT) ? Blocks.STONE.defaultBlockState() : soil(rock), 2);
                        }
                    }
                }
            }
        }
    }

    /** 占地每一列原来的地皮，记在地面层那一格上；底下是水、看不出来的按草皮。 */
    private java.util.Map<BlockPos, BlockState> skins(WorldGenLevel level, BoundingBox chunkBB) {
        java.util.Map<BlockPos, BlockState> skins = new java.util.HashMap<>();
        int baseY = templatePosition.getY() + ground;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = Math.max(boundingBox.minX(), chunkBB.minX()); x <= Math.min(boundingBox.maxX(), chunkBB.maxX()); x++) {
            for (int z = Math.max(boundingBox.minZ(), chunkBB.minZ()); z <= Math.min(boundingBox.maxZ(), chunkBB.maxZ()); z++) {
                int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, x, z) - 1;
                while (y > level.getMinY() && SiteHill.loose(level.getBlockState(pos.set(x, y, z)))) {
                    y--;
                }
                BlockState top = level.getBlockState(pos.set(x, y, z));
                boolean bare = !earth(top) || top.is(BlockTags.DIRT) || top.is(BlockTags.MUD);
                skins.put(new BlockPos(x, baseY, z), bare ? Blocks.GRASS_BLOCK.defaultBlockState() : top.getBlock().defaultBlockState());
            }
        }
        return skins;
    }

    /** 天然的土石地面，不含房子用的砖瓦木头。 */
    static boolean earth(BlockState state) {
        return state.is(BlockTags.SUBSTRATE_OVERWORLD) || state.is(BlockTags.SAND) || state.is(BlockTags.TERRACOTTA)
                || state.is(BlockTags.BASE_STONE_OVERWORLD) || state.is(Blocks.GRAVEL);
    }

    /**
     * 有地下部分的，占地里模板不写的列留着原来的高土，和露天的前庭当中会立着一道几格高的直壁：从前庭往外一格最多升一格，高出来的削掉。
     * 只削到地面层以上，底下的洞顶不动。
     */
    private void grade(WorldGenLevel level, BoundingBox chunkBB) {
        int baseY = templatePosition.getY() + ground;
        int width = boundingBox.getXSpan();
        int depth = boundingBox.getZSpan();
        int[][] away = new int[width][depth];
        for (int[] row : away) {
            java.util.Arrays.fill(row, width + depth);
        }
        boolean court = false;
        // placeSettings 这时还框着上一个区块，拿它问只问得到那一块里的；整座的前庭都要，另起一份不设框的。
        for (StructureTemplate.StructureBlockInfo info : template.filterBlocks(templatePosition, settings(rotation), Blocks.AIR)) {
            if (info.pos().getY() == baseY + 1) {
                away[info.pos().getX() - boundingBox.minX()][info.pos().getZ() - boundingBox.minZ()] = 0;
                court = true;
            }
        }
        if (!court) {
            return;
        }
        for (int x = 0; x < width; x++) {
            for (int z = 0; z < depth; z++) {
                away[x][z] = Math.min(away[x][z], 1 + Math.min(z > 0 ? away[x][z - 1] : width + depth, x == 0 ? width + depth
                        : Math.min(away[x - 1][z], Math.min(z > 0 ? away[x - 1][z - 1] : width + depth, z < depth - 1 ? away[x - 1][z + 1] : width + depth))));
            }
        }
        for (int x = width - 1; x >= 0; x--) {
            for (int z = depth - 1; z >= 0; z--) {
                away[x][z] = Math.min(away[x][z], 1 + Math.min(z < depth - 1 ? away[x][z + 1] : width + depth, x == width - 1 ? width + depth
                        : Math.min(away[x + 1][z], Math.min(z > 0 ? away[x + 1][z - 1] : width + depth, z < depth - 1 ? away[x + 1][z + 1] : width + depth))));
            }
        }
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = Math.max(boundingBox.minX(), chunkBB.minX()); x <= Math.min(boundingBox.maxX(), chunkBB.maxX()); x++) {
            for (int z = Math.max(boundingBox.minZ(), chunkBB.minZ()); z <= Math.min(boundingBox.maxZ(), chunkBB.maxZ()); z++) {
                int far = away[x - boundingBox.minX()][z - boundingBox.minZ()];
                int top = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, x, z) - 1;
                int y = top;
                while (y > level.getMinY() && fillable(level.getBlockState(pos.set(x, y, z)))) {
                    y--;
                }
                if (far == 0 || y <= baseY + far) {
                    continue;
                }
                BlockState skin = level.getBlockState(pos.set(x, y, z));
                for (int up = top; up > baseY + far; up--) {
                    level.setBlock(pos.set(x, up, z), Blocks.AIR.defaultBlockState(), 2);
                }
                level.setBlock(pos.set(x, baseY + far, z), skin, 2);
            }
        }
    }

    /**
     * 占地里模板没写的地面，上头的高土被模板的空气削掉以后露着生土，铺回当地的地皮；
     * 要掺边的，模板沿边几圈自带的土石也按离边远近换一部分：最外一圈全换，往里越来越少。
     */
    private void reskin(WorldGenLevel level, java.util.Map<BlockPos, BlockState> skins) {
        java.util.Map<net.minecraft.world.level.block.Block, java.util.Set<BlockPos>> written = new java.util.HashMap<>();
        BoundingBox wet = waterBox();
        skins.forEach((at, skin) -> {
            BlockState have = level.getBlockState(at);
            boolean mud = mixed && have.is(Blocks.PACKED_MUD);
            if (!mud && !earth(have) || have.is(skin.getBlock()) || wet != null && wet.isInside(at.getX(), wet.minY(), at.getZ())) {
                return;
            }
            BlockState above = level.getBlockState(at.above());
            if (!above.getCollisionShape(level, at.above()).isEmpty() || !above.getFluidState().isEmpty()) {
                return;
            }
            boolean own = written.computeIfAbsent(have.getBlock(), block -> {
                java.util.Set<BlockPos> cells = new java.util.HashSet<>();
                template.filterBlocks(templatePosition, placeSettings, block).forEach(info -> cells.add(info.pos().immutable()));
                return cells;
            }).contains(at);
            if (own && !(mixed && blended(boundingBox, at))) {
                return;
            }
            level.setBlock(at, skin, 2);
            if (!above.isAir() && !above.canSurvive(level, at.above())) {
                level.setBlock(at, have, 2);
            }
        });
    }

    /** 沿边第几圈换不换成当地的地皮，按坐标定：第一圈全换，第二圈六成，第三圈三成。 */
    static boolean blended(BoundingBox box, BlockPos at) {
        int ring = Math.min(Math.min(at.getX() - box.minX(), box.maxX() - at.getX()), Math.min(at.getZ() - box.minZ(), box.maxZ() - at.getZ()));
        return ring < MIXED && Math.floorMod(net.minecraft.util.Mth.getSeed(at.getX(), 0, at.getZ()) >> 16, 10) < 10 - ring * 4 + (ring == 2 ? 1 : 0);
    }

    /** 占地每一列：地基那层若是空的先铺草皮（模板在那格有方块会盖掉），往下把空洞填成和底下实地一样的土石。 */
    private void fillFoundation(WorldGenLevel level, BoundingBox chunkBB, java.util.Map<BlockPos, BlockState> skins) {
        int baseY = templatePosition.getY() + ground;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int fromX = Math.max(boundingBox.minX(), chunkBB.minX());
        int toX = Math.min(boundingBox.maxX(), chunkBB.maxX());
        int fromZ = Math.max(boundingBox.minZ(), chunkBB.minZ());
        int toZ = Math.min(boundingBox.maxZ(), chunkBB.maxZ());
        BoundingBox wet = waterBox();
        for (int x = fromX; x <= toX; x++) {
            for (int z = fromZ; z <= toZ; z++) {
                if (wet != null && wet.isInside(x, wet.minY(), z)) {
                    continue;
                }
                pos.set(x, baseY, z);
                if (fillable(level.getBlockState(pos))) {
                    level.setBlock(pos, skins.getOrDefault(pos.immutable(), Blocks.GRASS_BLOCK.defaultBlockState()), 2);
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
        BoundingBox wet = waterBox();
        for (int x = fromX; x <= toX; x++) {
            for (int z = fromZ; z <= toZ; z++) {
                if (wet != null && wet.isInside(x, wet.minY(), z)) {
                    continue;
                }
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
    static void fillDown(WorldGenLevel level, BlockPos.MutableBlockPos pos, int x, int top, int z) {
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
