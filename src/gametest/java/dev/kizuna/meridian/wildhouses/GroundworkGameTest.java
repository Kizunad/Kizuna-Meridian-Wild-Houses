package dev.kizuna.meridian.wildhouses;

import dev.kizuna.meridian.wildhouses.api.WildHouse;
import dev.kizuna.meridian.wildhouses.api.WildSettlement;
import dev.kizuna.meridian.wildhouses.api.WildSettlements;
import dev.kizuna.meridian.wildhouses.world.GroundSettings;
import dev.kizuna.meridian.wildhouses.world.HousePiece;
import dev.kizuna.meridian.wildhouses.world.SettlementGroundwork;
import dev.kizuna.meridian.wildhouses.world.SettlementRegistry;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntBinaryOperator;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.features.TreeFeatures;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * 落地质量（用户 12-03）：坡地、崖边、林子、门前高低不平四种自造地形上真放一间柴家村的屋，再跑一遍整地，核对
 * 地基不悬空、出口外能走、周围没有半截树和浮着的树叶、整地每刻不超时限、整完重进不再整。
 * 地形在离测试场地很远的地方自己垒，不靠原版生成碰运气。
 */
public final class GroundworkGameTest {
    private static final Identifier HOUSE = Identifier.fromNamespaceAndPath(WildHousesMod.MOD_ID, "chaijia_village/house1");
    /** 地基那层（模板 y=0）的高度。 */
    private static final int FLOOR = 120;
    /** 地形垒到地面以下这么深（崖底以下也是实地）。 */
    private static final int BEDROCK = 24;
    /** 地形和整地范围留的边。 */
    private static final int PAD = 20;
    private static final int TIMEOUT = 1200;
    /** 整地计时量几遍。 */
    private static final int ROUNDS = 5;
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("meridian_wild_houses_gametest");

    private record Site(ServerLevel level, HousePiece piece, BoundingBox box, WildSettlement settlement) {}

    /** 在离测试场地 (dx, dz) 个区块处垒一片地形，地面高由 height(x, z) 给出（相对 FLOOR），放一间屋并登记。 */
    private static Site build(GameTestHelper test, String name, int dx, int dz, IntBinaryOperator height) {
        ServerLevel level = test.getLevel();
        ChunkPos chunk = SettlementGameTest.far(test, dx, dz);
        BlockPos origin = new BlockPos(chunk.getMinBlockX() + PAD, FLOOR, chunk.getMinBlockZ() + PAD);
        HousePiece piece = new HousePiece(level.getStructureManager(), HOUSE, "house1", origin, Rotation.NONE);
        BoundingBox box = piece.getBoundingBox();
        BoundingBox land = box.inflatedBy(PAD, 0, PAD);
        load(level, land.inflatedBy(16, 0, 16));
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
        for (int x = land.minX(); x <= land.maxX(); x++) {
            for (int z = land.minZ(); z <= land.maxZ(); z++) {
                int top = FLOOR + height.applyAsInt(x - box.minX(), z - box.minZ());
                for (int y = FLOOR - BEDROCK; y <= FLOOR + 40; y++) {
                    BlockState state = y < top ? Blocks.STONE.defaultBlockState()
                            : y == top ? Blocks.GRASS_BLOCK.defaultBlockState() : Blocks.AIR.defaultBlockState();
                    level.setBlock(pos.set(x, y, z), state, flags);
                }
                if (top > FLOOR - BEDROCK + 3) {
                    for (int y = top - 3; y < top; y++) {
                        level.setBlock(pos.set(x, y, z), Blocks.DIRT.defaultBlockState(), flags);
                    }
                }
            }
        }
        return new Site(level, piece, box, settlement(name, box));
    }

    private static WildSettlement settlement(String name, BoundingBox box) {
        BlockPos center = box.getCenter();
        WildHouse house = new WildHouse("house1", box, center, Direction.NORTH, true);
        return new WildSettlement("groundwork_test/" + name + "/" + center.asLong(), WildSettlements.CHAIJIA_VILLAGE, center, box,
                List.of(house));
    }

    private static void load(ServerLevel level, BoundingBox box) {
        for (int x = box.minX() >> 4; x <= box.maxX() >> 4; x++) {
            for (int z = box.minZ() >> 4; z <= box.maxZ() >> 4; z++) {
                level.setChunkForced(x, z, true);
                level.getChunk(x, z);
            }
        }
    }

    /** 像世界生成那样逐区块落屋（先填地基、再落模板、再补地基）。 */
    private static void place(Site site) {
        ServerLevel level = site.level();
        BoundingBox box = site.box();
        for (int x = box.minX() >> 4; x <= box.maxX() >> 4; x++) {
            for (int z = box.minZ() >> 4; z <= box.maxZ() >> 4; z++) {
                ChunkPos chunk = new ChunkPos(x, z);
                site.piece().postProcess(level, level.structureManager(), level.getChunkSource().getGenerator(), RandomSource.create(7),
                        new BoundingBox(chunk.getMinBlockX(), level.getMinY(), chunk.getMinBlockZ(), chunk.getMaxBlockX(),
                                level.getMaxY(), chunk.getMaxBlockZ()), chunk, box.getCenter());
            }
        }
    }

    /** 登记并排上整地，等它整完再跑 check。 */
    private static void groundwork(GameTestHelper test, Site site, Runnable check) {
        SettlementRegistry.of(site.level()).record(site.settlement());
        SettlementGroundwork.waitFor(site.level(), site.settlement());
        test.succeedWhen(() -> {
            test.assertTrue(SettlementGroundwork.done(site.level(), site.settlement().id()), "整地还没做完");
            check.run();
        });
    }

    // ---- 用例 ----

    /** 坡地：一头比地基高、一头低（每三格差一格）；地基不悬空，边上不留三格以上的陡坎。 */
    @GameTest(maxTicks = TIMEOUT)
    public void slopeLeavesNoHollowAndNoSteepEdge(GameTestHelper test) {
        Site site = slope(test, 0);
        assertNoHollow(test, site);
        groundwork(test, site, () -> {
            assertNoHollow(test, site);
            assertGentleEdge(test, site);
        });
    }

    /**
     * 整地每刻不超时限：同样的坡地一块接一块整 {@link #ROUNDS} 遍，各取最慢一刻的主线程 CPU。
     * 整地自己慢，每一遍都会慢，中位数就超；机器忙时偶尔多出来的零点几毫秒只落在一两遍里。
     * 单独一刻也不许超过时限的两倍（正式代码记「整地一刻超时」的那条线），只慢一回的现载类这种照样抓得住。
     */
    @GameTest(maxTicks = 3 * TIMEOUT)
    public void groundworkKeepsToItsTickLimit(GameTestHelper test) {
        List<Site> sites = new ArrayList<>();
        List<Double> worst = new ArrayList<>();
        List<String> parts = new ArrayList<>();
        double[] slowest = {0};
        String[] slowestParts = {""};
        int[] ticks = {0};
        Runnable next = () -> {
            Site site = slope(test, 40 * (sites.size() + 1));
            sites.add(site);
            SettlementRegistry.of(site.level()).record(site.settlement());
            SettlementGroundwork.resetStats();
            SettlementGroundwork.waitFor(site.level(), site.settlement());
        };
        // 原版头一回算气温要现载一串类（实测 15 ms）。正常世界里地形落雪时早就载过，超平坦的测试世界没有这一步，
        // 不先问一次就全记到整地砍头一棵树的那一刻。
        BlockPos here = test.absolutePos(BlockPos.ZERO);
        test.getLevel().getBiome(here).value().coldEnoughToSnow(here, test.getLevel().getSeaLevel());
        next.run();
        test.onEachTick(() -> {
            if (worst.size() == ROUNDS) {
                return;
            }
            // 每刻读一次就清零，读到的正好是上一刻的数；别的用例清零也只丢一刻。
            var stats = SettlementGroundwork.stats();
            if (stats.worstCpuMillis() > slowest[0]) {
                slowest[0] = stats.worstCpuMillis();
                slowestParts[0] = SettlementGroundwork.worstParts();
            }
            SettlementGroundwork.resetStats();
            ticks[0] += stats.ticks();
            Site site = sites.getLast();
            if (SettlementGroundwork.done(site.level(), site.settlement().id())) {
                LOGGER.info("整地计时第 {} 遍：{} 刻，最慢一刻 {} ms CPU；分段：{}", sites.size(), ticks[0],
                        String.format("%.2f", slowest[0]), slowestParts[0]);
                test.assertTrue(ticks[0] > 0, "整地没记到刻");
                worst.add(slowest[0]);
                parts.add(slowestParts[0]);
                slowest[0] = 0;
                slowestParts[0] = "";
                ticks[0] = 0;
                if (worst.size() < ROUNDS) {
                    next.run();
                }
            }
        });
        test.succeedWhen(() -> {
            test.assertTrue(worst.size() == ROUNDS, "整地还没做完，做完 " + worst.size() + " 遍");
            double limit = GroundSettings.current().tickMillis();
            List<Double> sorted = worst.stream().sorted().toList();
            test.assertTrue(sorted.get(ROUNDS / 2) <= limit, "整地最慢一刻的中位数超过 " + limit + " ms CPU，各遍：" + worst + "，分段：" + parts);
            test.assertTrue(sorted.getLast() <= 2 * limit, "整地有一刻超过时限的两倍（" + 2 * limit + " ms CPU），各遍：" + worst + "，分段：" + parts);
        });
    }

    /** 一块坡地，屋已落好；dz 错开各块。 */
    private static Site slope(GameTestHelper test, int dz) {
        Site site = build(test, "slope", 560, dz, (x, z) -> Math.floorDiv(x - 6, 3));
        place(site);
        return site;
    }

    /** 崖边：占地东半边下面空着十格；地基一直填到崖底，不悬空。 */
    @GameTest(maxTicks = TIMEOUT)
    public void cliffIsFilledDownToGround(GameTestHelper test) {
        Site site = build(test, "cliff", 600, 0, (x, z) -> x >= 5 ? -10 : 0);
        place(site);
        assertNoHollow(test, site);
        groundwork(test, site, () -> assertNoHollow(test, site));
    }

    /** 林子：屋里、屋边、外圈都种橡树；整完外圈里一棵树也没有，附近也没有浮着的树叶和原木。 */
    @GameTest(maxTicks = TIMEOUT)
    public void forestLeavesNoHalfTrees(GameTestHelper test) {
        Site site = build(test, "forest", 640, 0, (x, z) -> 0);
        ServerLevel level = site.level();
        BoundingBox box = site.box();
        var tree = level.registryAccess().lookupOrThrow(Registries.CONFIGURED_FEATURE).getOrThrow(TreeFeatures.OAK).value();
        int margin = GroundSettings.current().reach();
        int planted = 0;
        int[][] spots = {{2, 2}, {box.getXSpan() / 2, -1}, {-2, box.getZSpan() / 2}, {box.getXSpan() + margin - 1, 3},
                {4, box.getZSpan() + 2}, {box.getXSpan() + 1, box.getZSpan() + 1}};
        for (int[] spot : spots) {
            BlockPos root = new BlockPos(box.minX() + spot[0], FLOOR + 1, box.minZ() + spot[1]);
            if (tree.place(level, level.getChunkSource().getGenerator(), RandomSource.create(planted + 11L), root)) {
                planted++;
            }
        }
        test.assertTrue(planted >= 4, "测试前提不成立：只种活了 " + planted + " 棵树");
        place(site);
        groundwork(test, site, () -> {
            BoundingBox ring = box.inflatedBy(margin, 0, margin);
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int x = ring.minX(); x <= ring.maxX(); x++) {
                for (int z = ring.minZ(); z <= ring.maxZ(); z++) {
                    if (box.isInside(new BlockPos(x, box.minY(), z))) {
                        continue;
                    }
                    for (int y = FLOOR + 1; y <= FLOOR + 30; y++) {
                        BlockState state = level.getBlockState(pos.set(x, y, z));
                        test.assertTrue(!state.is(BlockTags.LOGS) && !natural(state), "外圈留着树：" + state + " @" + pos.toShortString());
                    }
                }
            }
            assertNoFloatingTrees(test, level, box.inflatedBy(margin + 8, 0, margin + 8), box);
        });
    }

    /** 雪地密林（云杉树冠一棵叠一棵、顶上积雪）：外圈清干净，半空不留雪，圈外留下的树都还有树冠，不剩光杆。 */
    @GameTest(maxTicks = TIMEOUT)
    public void snowyForestLeavesNoHangingSnowNorBareTrunks(GameTestHelper test) {
        Site site = build(test, "snowy", 1320, 0, (x, z) -> 0);
        ServerLevel level = site.level();
        BoundingBox box = site.box();
        BoundingBox land = box.inflatedBy(PAD - 2, 0, PAD - 2);
        int margin = GroundSettings.current().reach();
        var tree = level.registryAccess().lookupOrThrow(Registries.CONFIGURED_FEATURE).getOrThrow(TreeFeatures.SPRUCE).value();
        java.util.List<BlockPos> roots = new java.util.ArrayList<>();
        for (int x = land.minX(); x <= land.maxX(); x += 4) {
            for (int z = land.minZ(); z <= land.maxZ(); z += 4) {
                BlockPos root = new BlockPos(x, FLOOR + 1, z);
                if (tree.place(level, level.getChunkSource().getGenerator(), RandomSource.create(roots.size() + 51L), root)) {
                    roots.add(root);
                }
            }
        }
        test.assertTrue(roots.size() >= 60, "测试前提不成立：只种活了 " + roots.size() + " 棵树");
        place(site);
        int snowed = 0;
        for (int x = land.minX(); x <= land.maxX(); x++) {
            for (int z = land.minZ(); z <= land.maxZ(); z++) {
                BlockPos top = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, new BlockPos(x, 0, z));
                if (level.getBlockState(top).isAir() && Blocks.SNOW.defaultBlockState().canSurvive(level, top)) {
                    level.setBlock(top, Blocks.SNOW.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                    snowed += natural(level.getBlockState(top.below())) ? 1 : 0;
                }
            }
        }
        test.assertTrue(snowed >= 200, "测试前提不成立：树冠上只积了 " + snowed + " 格雪");
        groundwork(test, site, () -> {
            BoundingBox ring = box.inflatedBy(margin, 0, margin);
            test.assertTrue(logs(level, ring, box) == 0, "外圈还留着树");
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            int hanging = 0;
            for (int x = land.minX(); x <= land.maxX(); x++) {
                for (int z = land.minZ(); z <= land.maxZ(); z++) {
                    for (int y = FLOOR + 1; y <= FLOOR + 30; y++) {
                        BlockState state = level.getBlockState(pos.set(x, y, z));
                        hanging += state.is(Blocks.SNOW) && !state.canSurvive(level, pos) ? 1 : 0;
                    }
                }
            }
            test.assertTrue(hanging == 0, "半空浮着 " + hanging + " 格雪");
            int kept = 0;
            for (BlockPos root : roots) {
                if (!level.getBlockState(root).is(BlockTags.LOGS)) {
                    continue;
                }
                kept++;
                BlockPos top = root;
                while (level.getBlockState(top.above()).is(BlockTags.LOGS)) {
                    top = top.above();
                }
                test.assertTrue(natural(level.getBlockState(top.above())), "圈外剩了一根光杆：" + root.toShortString());
            }
            test.assertTrue(kept >= 10, "圈外的林子也被清了，只剩 " + kept + " 棵");
            assertNoFloatingTrees(test, level, box.inflatedBy(margin + 8, 0, margin + 8), box);
        });
    }

    /** 坡边的大树：悬空的树干脚下垫着的一团土跟树一起清掉。 */
    @GameTest(maxTicks = TIMEOUT)
    public void felledTreeTakesItsFloatingRootSoil(GameTestHelper test) {
        Site site = build(test, "rootsoil", 1360, 0, (x, z) -> 0);
        ServerLevel level = site.level();
        BoundingBox box = site.box();
        BlockPos floating = new BlockPos(box.minX() - 3, FLOOR + 4, box.minZ() + 2);
        int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
        for (BlockPos root : BlockPos.betweenClosed(floating, floating.offset(1, 0, 1))) {
            level.setBlock(root, Blocks.PODZOL.defaultBlockState(), flags);
            for (int up = 1; up <= 5; up++) {
                level.setBlock(root.above(up), Blocks.SPRUCE_LOG.defaultBlockState(), flags);
            }
        }
        place(site);
        groundwork(test, site, () -> {
            test.assertTrue(logs(level, box.inflatedBy(4, 0, 4), box) == 0, "外圈还留着树");
            for (BlockPos root : BlockPos.betweenClosed(floating, floating.offset(1, 0, 1))) {
                test.assertTrue(level.getBlockState(root).isAir(), "树砍了，脚下的土还浮着：" + root.toShortString());
            }
        });
    }

    /**
     * 整片清树（镇，orch 12-16）：登记了 clearTrees 的聚落种类，占地里离屋远的空地（街上、城门口）和占地外那一圈的树
     * 也整棵清掉，不只是屋四周；圈外的树不动。
     */
    @GameTest(maxTicks = TIMEOUT)
    public void wholeAreaKindClearsTreesAwayFromHouses(GameTestHelper test) {
        Site site = build(test, "whole", 840, 0, (x, z) -> 0);
        ServerLevel level = site.level();
        BoundingBox box = site.box();
        Identifier kind = Identifier.fromNamespaceAndPath(WildHousesMod.MOD_ID, "groundwork_test_whole");
        int margin = 6;
        dev.kizuna.meridian.wildhouses.api.WildWorldgen.clearTrees(kind, margin);
        // 聚落占地比屋大：屋在西北角，东边、南边各空出 14 格（像镇里的街）。
        BoundingBox bounds = new BoundingBox(box.minX(), box.minY(), box.minZ(), box.maxX() + 14, box.maxY(), box.maxZ() + 14);
        WildHouse house = new WildHouse("house1", box, box.getCenter(), Direction.NORTH, true);
        WildSettlement settlement = new WildSettlement("groundwork_test/whole/" + box.getCenter().asLong(), kind,
                bounds.getCenter(), bounds, List.of(house), List.of(new BlockPos(bounds.maxX() + 3, FLOOR + 1, bounds.getCenter().getZ())));
        var tree = level.registryAccess().lookupOrThrow(Registries.CONFIGURED_FEATURE).getOrThrow(TreeFeatures.OAK).value();
        int reach = GroundSettings.current().reach();
        // 离屋都在 reach 以外：两棵在占地里，一棵在占地外 margin 以内，一棵在 margin 外很远（该留着）。
        int[][] inside = {{box.maxX() + reach + 4, box.maxZ() + reach + 4}, {bounds.maxX() - 1, box.minZ() + 1},
                {bounds.maxX() + margin - 2, bounds.maxZ() - 2}};
        int planted = 0;
        for (int[] spot : inside) {
            if (tree.place(level, level.getChunkSource().getGenerator(), RandomSource.create(planted + 31L),
                    new BlockPos(spot[0], FLOOR + 1, spot[1]))) {
                planted++;
            }
        }
        BlockPos keep = new BlockPos(box.minX() - 17, FLOOR + 1, box.minZ() + 4);
        boolean kept = tree.place(level, level.getChunkSource().getGenerator(), RandomSource.create(99L), keep);
        test.assertTrue(planted >= 2 && kept, "测试前提不成立：只种活了 " + planted + " 棵，圈外那棵 " + kept);
        place(site);
        // 屋边一道高出三格的台（镇里上一级台面）：镇自己整过地，逐屋接坡不许动它。
        int ledge = box.maxX() + 1;
        for (int z = box.minZ(); z <= box.maxZ(); z++) {
            for (int y = FLOOR + 1; y <= FLOOR + 3; y++) {
                level.setBlockAndUpdate(new BlockPos(ledge, y, z), Blocks.DIRT.defaultBlockState());
            }
        }
        Site whole = new Site(level, site.piece(), box, settlement);
        groundwork(test, whole, () -> {
            BoundingBox area = bounds.inflatedBy(margin, 0, margin);
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int x = area.minX(); x <= area.maxX(); x++) {
                for (int z = area.minZ(); z <= area.maxZ(); z++) {
                    if (box.isInside(new BlockPos(x, box.minY(), z))) {
                        continue;
                    }
                    for (int y = FLOOR + 1; y <= FLOOR + 30; y++) {
                        BlockState state = level.getBlockState(pos.set(x, y, z));
                        test.assertTrue(!state.is(BlockTags.LOGS) && !natural(state), "整片清树没清到：" + state + " @" + pos.toShortString());
                    }
                }
            }
            for (int z = box.minZ(); z <= box.maxZ(); z++) {
                test.assertTrue(level.getBlockState(pos.set(ledge, FLOOR + 3, z)).is(Blocks.DIRT)
                        && level.getBlockState(pos.set(ledge, FLOOR + 4, z)).isAir(), "自己整过地的聚落，屋边的台被接坡改了：" + pos.toShortString());
            }
            test.assertTrue(level.getBlockState(keep).is(BlockTags.LOGS), "圈外的树也被清了");
            assertNoFloatingTrees(test, level, area.inflatedBy(8, 0, 8), box);
        });
    }

    /** 整片清树的大聚落一块块做：远处那头没载入，近处照样清完、{@code done(…, 位置)} 说好了；整座要等那头也载入过才算完。 */
    @GameTest(maxTicks = TIMEOUT)
    public void wholeAreaKindWorksOnTheLoadedPart(GameTestHelper test) {
        Site site = build(test, "part", 920, 0, (x, z) -> 0);
        ServerLevel level = site.level();
        BoundingBox box = site.box();
        Identifier kind = Identifier.fromNamespaceAndPath(WildHousesMod.MOD_ID, "groundwork_test_part");
        dev.kizuna.meridian.wildhouses.api.WildWorldgen.clearTrees(kind, 6);
        BoundingBox bounds = new BoundingBox(box.minX(), box.minY(), box.minZ(), box.maxX() + 160, box.maxY(), box.maxZ());
        WildSettlement settlement = new WildSettlement("groundwork_test/part/" + box.getCenter().asLong(), kind, bounds.getCenter(), bounds,
                List.of(new WildHouse("house1", box, box.getCenter(), Direction.NORTH, true)));
        place(site);
        BlockPos planted = new BlockPos(box.maxX() + 5, FLOOR + 1, box.minZ() + 2);
        var tree = level.registryAccess().lookupOrThrow(Registries.CONFIGURED_FEATURE).getOrThrow(TreeFeatures.OAK).value();
        test.assertTrue(tree.place(level, level.getChunkSource().getGenerator(), RandomSource.create(31L), planted), "测试前提不成立：树没种活");
        SettlementRegistry.of(level).record(settlement);
        SettlementGroundwork.waitFor(level, settlement);
        BoundingBox land = bounds.inflatedBy(32, 0, 32);
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(SettlementGroundwork.done(level, settlement.id(), box.getCenter()), "近处还没整完"))
                .thenExecute(() -> {
                    test.assertTrue(!level.getBlockState(planted).is(BlockTags.LOGS), "近处的树没清掉");
                    test.assertTrue(level.getChunkSource().getChunkNow(bounds.maxX() >> 4, bounds.minZ() >> 4) == null, "整地把远处的区块载进来了");
                    test.assertTrue(!SettlementGroundwork.done(level, settlement.id()), "远处还没载入，整座就算完了");
                    force(level, land, true);
                })
                .thenWaitUntil(() -> test.assertTrue(SettlementGroundwork.done(level, settlement.id()), "远处载入了，整座还没做完"))
                .thenExecute(() -> force(level, land, false))
                .thenSucceed();
    }

    /** 整片清树的大聚落，近处清到一半就走到另一头去：那头照样清完，不卡在卸载了的那块上；回来接着清，不留半截的树。 */
    @GameTest(maxTicks = TIMEOUT)
    public void wholeAreaKindMovesOnWhenLeftMidway(GameTestHelper test) {
        Site site = build(test, "moveon", 1240, 0, (x, z) -> 0);
        ServerLevel level = site.level();
        BoundingBox box = site.box();
        int margin = 6;
        Identifier kind = Identifier.fromNamespaceAndPath(WildHousesMod.MOD_ID, "groundwork_test_moveon");
        dev.kizuna.meridian.wildhouses.api.WildWorldgen.clearTrees(kind, margin);
        BoundingBox bounds = new BoundingBox(box.minX(), box.minY(), box.minZ(), box.maxX() + 200, box.maxY(), box.maxZ());
        WildSettlement settlement = new WildSettlement("groundwork_test/moveon/" + box.getCenter().asLong(), kind, bounds.getCenter(), bounds,
                List.of(new WildHouse("house1", box, box.getCenter(), Direction.NORTH, true)));
        var tree = level.registryAccess().lookupOrThrow(Registries.CONFIGURED_FEATURE).getOrThrow(TreeFeatures.FANCY_OAK).value();
        BoundingBox ring = box.inflatedBy(margin, 0, margin);
        int planted = 0;
        for (int x = ring.minX() + 1; x < ring.maxX(); x += 3) {
            for (int z = ring.minZ() + 1; z < ring.maxZ(); z += 3) {
                boolean within = x >= box.minX() && x <= box.maxX() && z >= box.minZ() && z <= box.maxZ();
                if (!within && tree.place(level, level.getChunkSource().getGenerator(), RandomSource.create(planted + 31L),
                        new BlockPos(x, FLOOR + 1, z))) {
                    planted++;
                }
            }
        }
        test.assertTrue(planted >= 12, "测试前提不成立：只种活了 " + planted + " 棵树");
        place(site);
        int before = logs(level, ring, box);
        BlockPos away = new BlockPos(bounds.maxX() - 8, FLOOR, box.getCenter().getZ());
        BoundingBox near = box.inflatedBy(PAD + 16, 0, PAD + 16);
        BoundingBox far = new BoundingBox(away).inflatedBy(40, 0, 40);
        SettlementRegistry.of(level).record(settlement);
        SettlementGroundwork.waitFor(level, settlement);
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(logs(level, ring, box) < before, "还没动工"))
                .thenExecute(() -> {
                    force(level, near, false);
                    force(level, far, true);
                })
                .thenWaitUntil(() -> test.assertTrue(SettlementGroundwork.done(level, settlement.id(), away), "人到了另一头，那头没清"))
                .thenExecute(() -> {
                    test.assertTrue(!SettlementGroundwork.done(level, settlement.id()), "近处只清了一半，整座就算完了");
                    force(level, bounds.inflatedBy(48, 0, 48), true);
                })
                .thenWaitUntil(() -> test.assertTrue(SettlementGroundwork.done(level, settlement.id()), "回来以后没接着清完"))
                .thenExecute(() -> {
                    test.assertTrue(logs(level, ring, box) == 0, "回来以后外圈还留着树");
                    assertNoFloatingTrees(test, level, box.inflatedBy(margin + 8, 0, margin + 8), box);
                    force(level, bounds.inflatedBy(48, 0, 48), false);
                })
                .thenSucceed();
    }

    /**
     * 整到一半玩家走开、区块卸载：先搁下，不算做完，也不为它去加载区块；回来以后接着做完，外圈一棵树不剩、没有浮着的半截
     * （12-11 实拍：原来没整到的列直接跳过还记成做完，清到一半的树把区块同步加载回来卡了 156 ms）。
     */
    @GameTest(maxTicks = TIMEOUT)
    public void leavingMidwayPausesUntilReturn(GameTestHelper test) {
        Site site = build(test, "leave", 760, 0, (x, z) -> 0);
        ServerLevel level = site.level();
        BoundingBox box = site.box();
        int margin = GroundSettings.current().reach();
        var tree = level.registryAccess().lookupOrThrow(Registries.CONFIGURED_FEATURE).getOrThrow(TreeFeatures.FANCY_OAK).value();
        // 外圈里密密种一圈大橡树，几刻清不完。
        int planted = 0;
        for (int x = box.minX() - margin + 1; x <= box.maxX() + margin - 1; x += 3) {
            for (int z = box.minZ() - margin + 1; z <= box.maxZ() + margin - 1; z += 3) {
                boolean within = x >= box.minX() && x <= box.maxX() && z >= box.minZ() && z <= box.maxZ();
                if (!within && tree.place(level, level.getChunkSource().getGenerator(), RandomSource.create(planted + 31L),
                        new BlockPos(x, FLOOR + 1, z))) {
                    planted++;
                }
            }
        }
        test.assertTrue(planted >= 12, "测试前提不成立：只种活了 " + planted + " 棵树");
        place(site);
        BoundingBox ring = box.inflatedBy(margin, 0, margin);
        BoundingBox land = box.inflatedBy(PAD + 16, 0, PAD + 16);
        int before = logs(level, ring, box);
        int[] stage = {0};
        long[] left = {0};
        String id = site.settlement().id();
        groundwork(test, site, () -> {
            for (int x = ring.minX(); x <= ring.maxX(); x++) {
                for (int z = ring.minZ(); z <= ring.maxZ(); z++) {
                    test.assertTrue(level.getChunkSource().getChunkNow(x >> 4, z >> 4) != null, "区块还没载回来");
                }
            }
            test.assertTrue(stage[0] == 3, "区块卸载着就记成做完了（走到第 " + stage[0] + " 步）");
            test.assertTrue(logs(level, ring, box) == 0, "回来以后外圈还留着树");
            assertNoFloatingTrees(test, level, box.inflatedBy(margin + 8, 0, margin + 8), box);
        });
        test.onEachTick(() -> {
            if (stage[0] == 0 && logs(level, ring, box) < before) {
                // 动工了：走开。
                force(level, land, false);
                stage[0] = 1;
            } else if (stage[0] == 1 && level.getChunkSource().getChunkNow(ring.minX() >> 4, ring.minZ() >> 4) == null) {
                left[0] = level.getGameTime();
                stage[0] = 2;
            } else if (stage[0] == 2 && level.getGameTime() - left[0] >= 40) {
                test.assertTrue(level.getChunkSource().getChunkNow(ring.minX() >> 4, ring.minZ() >> 4) == null, "整地把卸载了的区块又加载回来了");
                test.assertTrue(!SettlementGroundwork.done(level, id), "区块卸载着，整地却记成做完了");
                force(level, land, true);
                stage[0] = 3;
            }
        });
    }

    private static void force(ServerLevel level, BoundingBox box, boolean forced) {
        for (int x = box.minX() >> 4; x <= box.maxX() >> 4; x++) {
            for (int z = box.minZ() >> 4; z <= box.maxZ() >> 4; z++) {
                level.setChunkForced(x, z, forced);
            }
        }
    }

    /** 外圈里（不算屋子自己的占地）还有几根原木；只在区块载入着时数。 */
    private static int logs(ServerLevel level, BoundingBox ring, BoundingBox house) {
        int count = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = ring.minX(); x <= ring.maxX(); x++) {
            for (int z = ring.minZ(); z <= ring.maxZ(); z++) {
                if (x >= house.minX() && x <= house.maxX() && z >= house.minZ() && z <= house.maxZ()) {
                    continue;
                }
                for (int y = FLOOR + 1; y <= FLOOR + 30; y++) {
                    count += level.getBlockState(pos.set(x, y, z)).is(BlockTags.LOGS) ? 1 : 0;
                }
            }
        }
        return count;
    }

    /** 门前高低不平：北边地面高三格、南边低三格；每个出口外 apron_depth 格都能站人走过去。 */
    @GameTest(maxTicks = TIMEOUT)
    public void exitsOpenOntoWalkableGround(GameTestHelper test) {
        BoundingBox[] holder = new BoundingBox[1];
        Site site = build(test, "door", 680, 0, (x, z) -> z < 0 ? 3 : z > 16 ? -3 : 0);
        holder[0] = site.box();
        place(site);
        groundwork(test, site, () -> {
            ServerLevel level = site.level();
            BoundingBox box = holder[0];
            int floor = box.minY();
            int depth = GroundSettings.current().apronDepth();
            int exits = 0;
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int x = box.minX(); x <= box.maxX(); x++) {
                for (int z = box.minZ(); z <= box.maxZ(); z++) {
                    Direction out = x == box.minX() ? Direction.WEST : x == box.maxX() ? Direction.EAST
                            : z == box.minZ() ? Direction.NORTH : z == box.maxZ() ? Direction.SOUTH : null;
                    if (out == null || !opening(level, x, floor, z)) {
                        continue;
                    }
                    exits++;
                    for (int step = 1; step <= depth; step++) {
                        int sx = x + out.getStepX() * step;
                        int sz = z + out.getStepZ() * step;
                        test.assertTrue(!level.getBlockState(pos.set(sx, floor, sz)).getCollisionShape(level, pos).isEmpty()
                                        && opening(level, sx, floor, sz),
                                "出口 " + x + "," + z + " 外第 " + step + " 格走不过去（脚下 "
                                        + level.getBlockState(new BlockPos(sx, floor, sz)) + "，身子 "
                                        + level.getBlockState(new BlockPos(sx, floor + 1, sz)) + "）");
                    }
                }
            }
            test.assertTrue(exits > 0, "测试前提不成立：这间屋边上找不到出口");
        });
    }

    /** 整完以后再载入、再排：不再整。外圈改一格石头，过几十刻还在。 */
    @GameTest(maxTicks = TIMEOUT)
    public void finishedGroundworkIsNotRedone(GameTestHelper test) {
        Site site = build(test, "again", 720, 0, (x, z) -> Math.floorDiv(z, 4));
        place(site);
        ServerLevel level = site.level();
        BoundingBox box = site.box();
        BlockPos marker = new BlockPos(box.minX() - 1, FLOOR + 4, box.minZ() - 1);
        int[] waited = {-1};
        groundwork(test, site, () -> {
            if (waited[0] < 0) {
                level.setBlock(marker, Blocks.COBBLESTONE.defaultBlockState(), Block.UPDATE_CLIENTS);
                for (int x = box.minX() >> 4; x <= box.maxX() >> 4; x++) {
                    for (int z = box.minZ() >> 4; z <= box.maxZ() >> 4; z++) {
                        SettlementGroundwork.chunkLoaded(level, new ChunkPos(x, z));
                    }
                }
                SettlementGroundwork.waitFor(level, site.settlement());
                waited[0] = (int) level.getGameTime();
            }
            test.assertTrue(level.getGameTime() - waited[0] >= 40, "再等几刻");
            test.assertTrue(level.getBlockState(marker).is(Blocks.COBBLESTONE), "整完的聚落又被整了一遍");
        });
    }

    // ---- 核对 ----

    /** 占地每一列：地基层或它上一格是模板的实心格的，那格底下紧挨着就得是实心的。 */
    private static void assertNoHollow(GameTestHelper test, Site site) {
        ServerLevel level = site.level();
        BoundingBox box = site.box();
        int floor = box.minY();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = box.minX(); x <= box.maxX(); x++) {
            for (int z = box.minZ(); z <= box.maxZ(); z++) {
                int low = Integer.MIN_VALUE;
                for (int y = floor; y <= floor + 1 && low == Integer.MIN_VALUE; y++) {
                    if (!level.getBlockState(pos.set(x, y, z)).getCollisionShape(level, pos).isEmpty()) {
                        low = y;
                    }
                }
                if (low == Integer.MIN_VALUE) {
                    continue;
                }
                BlockState below = level.getBlockState(pos.set(x, low - 1, z));
                test.assertTrue(!below.getCollisionShape(level, pos).isEmpty(),
                        "地基悬空：" + x + "," + (low - 1) + "," + z + " 是 " + below);
            }
        }
    }

    /** 外圈从占地边往外：原地面和地基高差在 5 格以内的，相邻两格高差都不到 3 格。 */
    private static void assertGentleEdge(GameTestHelper test, Site site) {
        ServerLevel level = site.level();
        BoundingBox box = site.box();
        int floor = box.minY();
        int reach = GroundSettings.current().edgeBlend() + 1;
        for (int x = box.minX(); x <= box.maxX(); x++) {
            for (Direction out : new Direction[] {Direction.NORTH, Direction.SOUTH}) {
                int z = out == Direction.NORTH ? box.minZ() : box.maxZ();
                edge(test, level, x, z, out, floor, reach);
            }
        }
        for (int z = box.minZ(); z <= box.maxZ(); z++) {
            for (Direction out : new Direction[] {Direction.WEST, Direction.EAST}) {
                int x = out == Direction.WEST ? box.minX() : box.maxX();
                edge(test, level, x, z, out, floor, reach);
            }
        }
    }

    private static void edge(GameTestHelper test, ServerLevel level, int x, int z, Direction out, int floor, int reach) {
        int far = ground(level, x + out.getStepX() * (reach + 1), z + out.getStepZ() * (reach + 1));
        if (Math.abs(far - floor) > 5) {
            return;
        }
        int last = floor;
        for (int step = 1; step <= reach; step++) {
            int here = ground(level, x + out.getStepX() * step, z + out.getStepZ() * step);
            test.assertTrue(Math.abs(here - last) < 3, "边上陡坎：" + x + "," + z + " 往" + out + "第 " + step + " 格落差 " + (here - last));
            last = here;
        }
    }

    private static int ground(ServerLevel level, int x, int z) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1; y > level.getMinY(); y--) {
            BlockState state = level.getBlockState(pos.set(x, y, z));
            if (!state.is(BlockTags.LEAVES) && !state.is(BlockTags.LOGS) && !state.getCollisionShape(level, pos).isEmpty()) {
                return y;
            }
        }
        return level.getMinY();
    }

    /** 这一格（地面在 floor）上方两格都能过人。 */
    private static boolean opening(ServerLevel level, int x, int floor, int z) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        if (level.getBlockState(pos.set(x, floor, z)).getCollisionShape(level, pos).isEmpty()) {
            return false;
        }
        for (int y = floor + 1; y <= floor + 2; y++) {
            BlockState state = level.getBlockState(pos.set(x, y, z));
            boolean passable = state.getCollisionShape(level, pos).isEmpty()
                    || state.getBlock() instanceof net.minecraft.world.level.block.DoorBlock
                    || state.getBlock() instanceof net.minecraft.world.level.block.FenceGateBlock;
            if (!passable) {
                return false;
            }
        }
        return true;
    }

    private static boolean natural(BlockState state) {
        return state.is(BlockTags.LEAVES) && state.hasProperty(LeavesBlock.PERSISTENT) && !state.getValue(LeavesBlock.PERSISTENT);
    }

    /** 范围里每一团天然树叶六格内都要连得到原木；每根原木都要顺着原木连到地上。 */
    /** house 是屋子自己的占地：模板里的梁柱（去皮原木、木头）架在木板上，不连到地，不算浮着的树。 */
    private static void assertNoFloatingTrees(GameTestHelper test, ServerLevel level, BoundingBox area, BoundingBox house) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = area.minX(); x <= area.maxX(); x++) {
            for (int z = area.minZ(); z <= area.maxZ(); z++) {
                for (int y = FLOOR + 1; y <= FLOOR + 30; y++) {
                    BlockState state = level.getBlockState(pos.set(x, y, z));
                    if (natural(state)) {
                        test.assertTrue(reachesLog(level, pos.immutable()), "浮着的树叶 @" + pos.toShortString());
                    } else if (state.is(BlockTags.LOGS) && !house.isInside(pos)) {
                        test.assertTrue(rooted(level, pos.immutable()), "浮着的原木 @" + pos.toShortString());
                    }
                }
            }
        }
    }

    private static boolean reachesLog(ServerLevel level, BlockPos start) {
        LongOpenHashSet seen = new LongOpenHashSet();
        LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
        queue.enqueue(start.asLong());
        seen.add(start.asLong());
        while (!queue.isEmpty()) {
            long at = queue.dequeueLong();
            if (Math.abs(BlockPos.getX(at) - start.getX()) + Math.abs(BlockPos.getY(at) - start.getY())
                    + Math.abs(BlockPos.getZ(at) - start.getZ()) > 6) {
                continue;
            }
            for (Direction side : Direction.values()) {
                long next = BlockPos.offset(at, side);
                BlockState state = level.getBlockState(BlockPos.of(next));
                if (state.is(BlockTags.LOGS)) {
                    return true;
                }
                if (natural(state) && seen.add(next)) {
                    queue.enqueue(next);
                }
            }
        }
        return false;
    }

    private static boolean rooted(ServerLevel level, BlockPos start) {
        LongOpenHashSet seen = new LongOpenHashSet();
        LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
        queue.enqueue(start.asLong());
        seen.add(start.asLong());
        while (!queue.isEmpty() && seen.size() < 2048) {
            long at = queue.dequeueLong();
            BlockState below = level.getBlockState(BlockPos.of(at).below());
            if (below.is(BlockTags.DIRT) || below.is(Blocks.GRASS_BLOCK) || below.is(BlockTags.BASE_STONE_OVERWORLD)) {
                return true;
            }
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        long next = BlockPos.offset(at, dx, dy, dz);
                        if (level.getBlockState(BlockPos.of(next)).is(BlockTags.LOGS) && seen.add(next)) {
                            queue.enqueue(next);
                        }
                    }
                }
            }
        }
        return false;
    }
}
