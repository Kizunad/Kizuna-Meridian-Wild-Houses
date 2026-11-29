package dev.kizuna.meridian.wildhouses;

import com.mojang.serialization.Codec;
import dev.kizuna.meridian.wildhouses.api.WildHouse;
import dev.kizuna.meridian.wildhouses.api.WildSettlement;
import dev.kizuna.meridian.wildhouses.api.WildSettlements;
import dev.kizuna.meridian.wildhouses.world.ForeignLeaves;
import dev.kizuna.meridian.wildhouses.world.PathPiece;
import dev.kizuna.meridian.wildhouses.world.WildStructure;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.flat.FlatLayerInfo;
import net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorSettings;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;

/**
 * 在测试世界远处真放一座柴家村和一座饮马驿站：走原版结构生成（含邻居、路线、地形判断），落地后核对登记、门、土路和方块实体；
 * 另用一份满是水的平坦生成器证明同一区块因水不生成。
 */
public final class SettlementGameTest {
    static final Map<String, Integer> CHAIJIA_BLOCK_ENTITIES = Map.of("house1", 6, "house2", 8, "house3", 5, "house4", 6,
            "house5", 8, "house6", 5);
    static final List<String> STATION_HOUSES = List.of("post_house", "stable", "smithy", "inn", "tea_stall", "general_store",
            "stele_watch", "well");

    @GameTest(maxTicks = 400)
    public void chaijiaVillageGeneratesAndRegisters(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        Found found = find(test, WildSettlements.CHAIJIA_VILLAGE, far(test, 240, 0), 256);
        place(level, found.start());
        WildSettlement settlement = registered(test, found.start());
        test.assertTrue(settlement.kind().equals(WildSettlements.CHAIJIA_VILLAGE), "种类不对：" + settlement.kind());
        int count = settlement.houses().size();
        test.assertTrue(count >= 3 && count <= 6, "屋数 " + count);

        for (WildHouse house : settlement.houses()) {
            assertDoor(test, level, house);
            assertHouseAt(test, level, settlement, house);
            int entities = blockEntities(level, house.bounds()).size();
            test.assertTrue(entities == CHAIJIA_BLOCK_ENTITIES.get(house.id()),
                    house.id() + " 方块实体 " + entities + "，应为 " + CHAIJIA_BLOCK_ENTITIES.get(house.id()));
            for (WildHouse other : settlement.houses()) {
                test.assertTrue(other == house || !other.bounds().intersects(house.bounds()), house.id() + " 和 " + other.id() + " 重叠");
            }
            // 门顺着朝向走出院子，第一格就是土路。
            BlockPos step = house.entrance();
            while (house.bounds().isInside(step)) {
                step = step.relative(house.facing());
            }
            if (!isPath(level, surface(level, step))) {
                throw test.assertionException(house.id() + " 门前没接上土路：" + diagnose(level, found.start(), settlement, house, step));
            }
        }

        PathPiece path = pathOf(found.start());
        int paved = 0;
        for (int index = 0; index < path.cellCount(); index++) {
            BlockPos cell = new BlockPos(path.cellX(index), 0, path.cellZ(index));
            for (WildHouse house : settlement.houses()) {
                test.assertTrue(!house.bounds().isInside(cell.atY(house.bounds().minY())), "土路格进了 " + house.id());
            }
            if (isPath(level, surface(level, cell))) {
                paved++;
            }
        }
        test.assertTrue(paved == path.cellCount(), "平地上的土路格没铺全：" + paved + "/" + path.cellCount());
        test.assertTrue(WildSettlements.nearest(level, settlement.center(), WildSettlements.CHAIJIA_VILLAGE)
                .map(WildSettlement::id).orElse("").equals(settlement.id()), "最近查询找不到刚生成的荒村");
        test.assertTrue(roundTrips(settlement), "登记存档读写不一致");
        test.succeed();
    }

    @GameTest(maxTicks = 400)
    public void yinmaPostGeneratesAndRegisters(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        Found found = find(test, WildSettlements.YINMA_POST, far(test, 0, 240), 1024);
        place(level, found.start());
        WildSettlement settlement = registered(test, found.start());
        List<String> ids = settlement.houses().stream().map(WildHouse::id).toList();
        test.assertTrue(ids.equals(STATION_HOUSES), "驿站各屋：" + ids);
        for (WildHouse house : settlement.houses()) {
            test.assertTrue(settlement.bounds().isInside(house.entrance()), house.id() + " 入口在驿站外");
            if (house.door()) {
                assertDoor(test, level, house);
            } else {
                test.assertTrue(level.getBlockState(house.entrance()).getCollisionShape(level, house.entrance()).isEmpty()
                        && !level.getBlockState(house.entrance().below()).isAir(), house.id() + " 入口站不了人");
            }
            assertHouseAt(test, level, settlement, house);
        }

        List<BlockEntity> entities = blockEntities(level, settlement.bounds());
        test.assertTrue(entities.size() == 75, "驿站方块实体 " + entities.size() + "，应为 75");
        boolean signpost = false;
        for (BlockEntity entity : entities) {
            if (entity instanceof SignBlockEntity sign) {
                StringBuilder text = new StringBuilder();
                for (int line = 0; line < 4; line++) {
                    text.append(sign.getFrontText().getMessage(line, false).getString());
                }
                test.assertTrue(!text.toString().contains("牛家"), "路牌还写着旧名：" + text);
                signpost |= text.toString().contains("东通柴家村");
            }
        }
        test.assertTrue(signpost, "没找到写着东通柴家村的路牌");
        WildHouse watch = settlement.house("stele_watch").orElseThrow();
        test.assertTrue(BlockPos.betweenClosedStream(watch.bounds()).anyMatch(pos -> level.getBlockState(pos).getBlock() instanceof BellBlock),
                "更夫哨棚里没有钟");
        test.assertTrue(roundTrips(settlement), "登记存档读写不一致");

        // 邻区块的树伸进来的野树叶（不持久）区块载入时清掉；模板自带和玩家放的（持久）留着。
        int templateLeaves = persistentLeaves(level, settlement.bounds());
        test.assertTrue(templateLeaves == 97, "驿站模板自带的树叶 " + templateLeaves + "，应为 97");
        List<BlockPos> air = BlockPos.betweenClosedStream(settlement.bounds())
                .filter(pos -> pos.getY() == settlement.center().getY() + 3 && level.getBlockState(pos).isAir())
                .map(BlockPos::immutable).limit(2).toList();
        test.assertTrue(air.size() == 2, "驿站里找不到两格空地放树叶");
        BlockPos wild = air.get(0);
        BlockPos placed = air.get(1);
        level.setBlock(wild, Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, false), 2);
        level.setBlock(placed, Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true), 2);
        // 走和区块载入同一条路：先记下，本刻世界跑完再清。
        ForeignLeaves.queue(level, ChunkPos.containing(wild));
        ForeignLeaves.queue(level, ChunkPos.containing(placed));
        test.runAfterDelay(2, () -> {
            test.assertTrue(level.getBlockState(wild).isAir(), "伸进驿站的野树叶没清掉");
            test.assertTrue(level.getBlockState(placed).is(Blocks.OAK_LEAVES), "持久的树叶被清掉了");
            test.assertTrue(persistentLeaves(level, settlement.bounds()) == templateLeaves + 1, "模板自带的树叶少了");
            test.succeed();
        });
    }

    static int persistentLeaves(ServerLevel level, BoundingBox box) {
        return (int) BlockPos.betweenClosedStream(box).map(level::getBlockState)
                .filter(state -> state.is(BlockTags.LEAVES) && state.getValue(LeavesBlock.PERSISTENT)).count();
    }

    @GameTest
    public void waterKeepsBothSettlementsAway(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        Registry<Biome> biomes = level.registryAccess().lookupOrThrow(Registries.BIOME);
        FlatLevelGeneratorSettings base = FlatLevelGeneratorSettings.getDefault(biomes,
                level.registryAccess().lookupOrThrow(Registries.STRUCTURE_SET), level.registryAccess().lookupOrThrow(Registries.PLACED_FEATURE));
        Holder<Biome> plains = biomes.getOrThrow(Biomes.PLAINS);
        FlatLevelSource dry = new FlatLevelSource(base.withBiomeAndLayers(List.of(new FlatLayerInfo(1, Blocks.BEDROCK),
                new FlatLayerInfo(60, Blocks.STONE), new FlatLayerInfo(1, Blocks.GRASS_BLOCK)), Optional.empty(), plains));
        FlatLevelSource wet = new FlatLevelSource(base.withBiomeAndLayers(List.of(new FlatLayerInfo(1, Blocks.BEDROCK),
                new FlatLayerInfo(60, Blocks.STONE), new FlatLayerInfo(4, Blocks.WATER)), Optional.empty(), plains));
        for (Identifier kind : List.of(WildSettlements.CHAIJIA_VILLAGE, WildSettlements.YINMA_POST)) {
            Holder.Reference<Structure> structure = structure(level, kind);
            // 先在干地上找一个能生成的区块作对照，再换成水面：同一区块只因有水而不生成。
            ChunkPos from = far(test, 480, 480);
            ChunkPos chosen = null;
            for (int attempt = 0; attempt < 1024 && chosen == null; attempt++) {
                ChunkPos chunk = new ChunkPos(from.x() + (attempt % 32) * 3, from.z() + (attempt / 32) * 3);
                if (structure.value().findValidGenerationPoint(context(level, dry, chunk)).isPresent()) {
                    chosen = chunk;
                }
            }
            test.assertTrue(chosen != null, kind + " 在干平地上也找不到能生成的区块");
            test.assertTrue(structure.value().findValidGenerationPoint(context(level, wet, chosen)).isEmpty(), kind + " 生成在了水上");
        }
        test.succeed();
    }

    record Found(StructureStart start) {}

    /** 离测试场地 dx、dz 个区块之外的地方：生成的聚落不压到同批别的用例。 */
    static ChunkPos far(GameTestHelper test, int dx, int dz) {
        ChunkPos here = ChunkPos.containing(test.absolutePos(BlockPos.ZERO));
        return new ChunkPos(here.x() + dx, here.z() + dz);
    }

    static Holder.Reference<Structure> structure(ServerLevel level, Identifier id) {
        return level.registryAccess().lookupOrThrow(Registries.STRUCTURE).get(id).orElseThrow();
    }

    static Structure.GenerationContext context(ServerLevel level, ChunkGenerator generator, ChunkPos chunk) {
        return new Structure.GenerationContext(level.registryAccess(), generator, generator.getBiomeSource(),
                level.getChunkSource().randomState(), level.getStructureManager(), level.getSeed(), chunk, level, biome -> true);
    }

    /** 像 /place structure 那样逐区块试，直到原版生成认可一个起点。 */
    static Found find(GameTestHelper test, Identifier id, ChunkPos from, int attempts) {
        ServerLevel level = test.getLevel();
        Holder.Reference<Structure> structure = structure(level, id);
        ChunkGenerator generator = level.getChunkSource().getGenerator();
        for (int attempt = 0; attempt < attempts; attempt++) {
            ChunkPos chunk = new ChunkPos(from.x() + (attempt % 32) * 3, from.z() + (attempt / 32) * 3);
            StructureStart start = structure.value().generate(structure, level.dimension(), level.registryAccess(), generator,
                    generator.getBiomeSource(), level.getChunkSource().randomState(), level.getStructureManager(), level.getSeed(),
                    chunk, 0, level, biome -> true);
            if (start.isValid()) {
                return new Found(start);
            }
        }
        throw test.assertionException(id + " 试了 " + attempts + " 个区块都没生成");
    }

    /**
     * 逐区块落地，和 /place structure 同法：先把范围内区块同步载全（/place 也要求全已载入）。
     * 只加票是异步载入，土路按高度图找地面，没载入的区块高度图取到世界底，那一格就铺不上。
     */
    static void place(ServerLevel level, StructureStart start) {
        BoundingBox box = start.getBoundingBox();
        ChunkPos min = ChunkPos.containing(new BlockPos(box.minX(), 0, box.minZ()));
        ChunkPos max = ChunkPos.containing(new BlockPos(box.maxX(), 0, box.maxZ()));
        ChunkGenerator generator = level.getChunkSource().getGenerator();
        ChunkPos.rangeClosed(min, max).forEach(chunk -> {
            level.setChunkForced(chunk.x(), chunk.z(), true);
            level.getChunk(chunk.x(), chunk.z());
        });
        ChunkPos.rangeClosed(min, max).forEach(chunk -> start.placeInChunk(level, level.structureManager(), generator, level.getRandom(),
                new BoundingBox(chunk.getMinBlockX(), level.getMinY(), chunk.getMinBlockZ(), chunk.getMaxBlockX(), level.getMaxY() + 1,
                        chunk.getMaxBlockZ()), chunk));
    }

    static WildSettlement registered(GameTestHelper test, StructureStart start) {
        WildSettlement expected = ((WildStructure) start.getStructure()).describe(start.getPieces()).orElseThrow();
        Optional<WildSettlement> stored = WildSettlements.byId(test.getLevel(), expected.id());
        test.assertTrue(stored.isPresent(), "落地后没登记：" + expected.id());
        test.assertTrue(stored.get().equals(expected), "登记内容和结构块对不上");
        return stored.get();
    }

    static void assertDoor(GameTestHelper test, ServerLevel level, WildHouse house) {
        BlockState state = level.getBlockState(house.entrance());
        test.assertTrue(state.getBlock() instanceof DoorBlock, house.id() + " 入口不是门：" + state + " @" + house.entrance());
        test.assertTrue(state.getValue(DoorBlock.HALF) == DoubleBlockHalf.LOWER, house.id() + " 入口不是门的下半");
        test.assertTrue(state.getValue(DoorBlock.FACING) == house.facing(), house.id() + " 门朝 " + state.getValue(DoorBlock.FACING)
                + "，登记朝 " + house.facing());
        test.assertTrue(level.getBlockState(house.outside()).getCollisionShape(level, house.outside()).isEmpty(), house.id() + " 门外被堵");
    }

    static void assertHouseAt(GameTestHelper test, ServerLevel level, WildSettlement settlement, WildHouse house) {
        Optional<WildSettlements.Located> located = WildSettlements.houseAt(level, house.entrance());
        test.assertTrue(located.isPresent() && located.get().settlement().id().equals(settlement.id())
                && located.get().house().id().equals(house.id()), house.id() + " 按门位查不回这间屋");
    }

    static List<BlockEntity> blockEntities(ServerLevel level, BoundingBox box) {
        List<BlockEntity> result = new ArrayList<>();
        BlockPos.betweenClosedStream(box).forEach(pos -> {
            BlockEntity entity = level.getBlockEntity(pos);
            if (entity != null) {
                result.add(entity);
            }
        });
        return result;
    }

    static BlockPos surface(ServerLevel level, BlockPos column) {
        return new BlockPos(column.getX(), level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, column.getX(), column.getZ()) - 1,
                column.getZ());
    }

    static boolean isPath(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.is(Blocks.DIRT_PATH) || state.is(Blocks.COARSE_DIRT);
    }

    static PathPiece pathOf(StructureStart start) {
        return start.getPieces().stream().filter(PathPiece.class::isInstance).map(PathPiece.class::cast).findFirst().orElseThrow();
    }

    /** 失败时把这一列从地基下三格到上六格的方块、这一格在不在土路表里、各屋范围都打出来。 */
    static String diagnose(ServerLevel level, StructureStart start, WildSettlement settlement, WildHouse house, BlockPos step) {
        StringBuilder text = new StringBuilder("门 " + house.entrance().toShortString() + " 朝" + house.facing() + "，门前 "
                + step.toShortString() + "\n列：");
        for (int y = house.bounds().minY() - 3; y <= house.bounds().minY() + 6; y++) {
            text.append(y).append('=').append(level.getBlockState(step.atY(y)).getBlock().getDescriptionId()).append(' ');
        }
        PathPiece path = pathOf(start);
        boolean listed = false;
        for (int index = 0; index < path.cellCount(); index++) {
            listed |= path.cellX(index) == step.getX() && path.cellZ(index) == step.getZ();
        }
        text.append("\n在土路表里：").append(listed).append("，土路块范围 ").append(path.getBoundingBox());
        for (WildHouse other : settlement.houses()) {
            text.append("\n").append(other.id()).append(' ').append(other.bounds());
        }
        for (StructurePiece piece : start.getPieces()) {
            text.append("\n块 ").append(piece.getClass().getSimpleName()).append(' ').append(piece.getBoundingBox());
        }
        return text.toString();
    }

    static boolean roundTrips(WildSettlement settlement) {
        Codec<WildSettlement> codec = WildSettlement.CODEC;
        Tag tag = codec.encodeStart(NbtOps.INSTANCE, settlement).getOrThrow();
        return codec.parse(NbtOps.INSTANCE, tag).getOrThrow().equals(settlement);
    }
}
