package dev.kizuna.meridian.wildhouses.world;

import dev.kizuna.meridian.wildhouses.WildHousesMod;
import dev.kizuna.meridian.wildhouses.api.SiteFrame;
import dev.kizuna.meridian.wildhouses.api.WildHouse;
import dev.kizuna.meridian.wildhouses.api.WildSettlement;
import dev.kizuna.meridian.wildhouses.api.WildSettlements;
import dev.kizuna.meridian.wildhouses.api.WildSites;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

/** 野外地点：平地上的每一处走原版结构生成落在平地上，过一会儿方块一格不少、登记和锚点对得上；渡口另挖一片水，看水面和桩子；
 * 崖里、崖上、地下的各垫一片地直接落，看洞壳盖没盖住、方块一格不差。 */
public final class WildSiteGameTest {
    private static final long COLUMNS_SEED = 20261225L;
    private static final int COLUMN_CHUNKS = 12;
    /** 落地后等这么多刻再核：站不住的旗子、藤、灯笼这时已经掉了。 */
    private static final int SETTLE = 60;
    /** 贴崖、峰顶的模板底离地面这么高。 */
    private static final int DROP = 10;

    @GameTest(maxTicks = 1200)
    public void flatSitesStandAndRegister(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        List<Placed> placed = new ArrayList<>();
        ChunkPos from = away(test, -240, 0);
        for (Holder<Structure> entry : sites(level)) {
            SiteStructure site = (SiteStructure) entry.value();
            // 底下拼了密道的要垫够深的地，和地下那几座一起核。
            if (site.embed() != SiteStructure.Embed.FLAT && site.water().isEmpty() || site.joined().isPresent()) {
                continue;
            }
            StructureStart start = null;
            // 每种往旁边错开一行；同一行里挨个区块试，直到没有别的结构挡着。
            for (int attempt = 0; attempt < 64 && start == null; attempt++) {
                ChunkPos chunk = new ChunkPos(from.x() - attempt * 3, from.z() + placed.size() * 8);
                StructureStart tried = site.generate(entry, level.dimension(), level.registryAccess(),
                        level.getChunkSource().getGenerator(), level.getChunkSource().getGenerator().getBiomeSource(),
                        level.getChunkSource().randomState(), level.getStructureManager(), level.getSeed(), chunk, 0, level, biome -> true);
                start = tried.isValid() ? tried : null;
            }
            if (site.water().isPresent()) {
                test.assertTrue(start == null, site.settlement() + " 是水边的或桥，却落在了没有水的平地上");
                continue;
            }
            test.assertTrue(start != null, site.settlement() + " 在平地上放不下");
            place(level, start);
            placed.add(new Placed(site, start));
        }
        test.assertTrue(placed.size() >= 60, "平地类只落了 " + placed.size() + " 处");
        test.runAfterDelay(SETTLE, () -> {
            for (Placed one : placed) {
                WildSettlement found = registered(test, one.start());
                HousePiece piece = piece(one.start().getPieces());
                same(test, level, one.site(), piece);
                WildHouse house = found.houses().getFirst();
                test.assertTrue(house.anchors().size() == one.site().anchors().size(), found.id() + " 锚点少了");
                for (WildHouse.Anchor anchor : house.anchors()) {
                    test.assertTrue(anchor.name().equals("spawn_out") || house.contains(anchor.pos()), found.id() + " 锚点在外头：" + anchor);
                }
                // 踏步那种半格高的也站得上去。
                test.assertTrue(level.getBlockState(house.entrance()).getCollisionShape(level, house.entrance()).max(net.minecraft.core.Direction.Axis.Y) <= 0.5,
                        found.id() + " 入口站不了人：" + level.getBlockState(house.entrance()));
            }
            test.succeed();
        });
    }

    /** 水边的每一处：真水接着模板的水面，桩子到河底，别的格子底下还是水，靠水的草木落地后不掉。 */
    /** 一个区块一起取的十六柱，和原版逐柱问的一样：真主世界噪声上随手挑几个区块比。 */
    /** 切成几块的大件：每块的每一格都在，轮廓外接得上平地，登记、锚点按整座算；往里放东西的口子每个区块来一回、只来一回。 */
    @GameTest(maxTicks = 2400)
    public void grandSitesStandWhole(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        java.util.Map<BlockPos, java.util.concurrent.atomic.AtomicInteger> furnished = new java.util.concurrent.ConcurrentHashMap<>();
        java.util.Set<String> ready = new java.util.HashSet<>();
        WildSites.whenReady((where, settlement) -> ready.add(settlement.id()));
        List<Holder<Structure>> grands = level.registryAccess().lookupOrThrow(Registries.STRUCTURE).listElements()
                .filter(entry -> entry.value() instanceof GrandStructure).map(entry -> (Holder<Structure>) entry).toList();
        test.assertTrue(!grands.isEmpty(), "一座大件都没有");
        List<StructureStart> starts = new ArrayList<>();
        ChunkPos from = away(test, 0, 400);
        for (Holder<Structure> entry : grands) {
            GrandStructure grand = (GrandStructure) entry.value();
            // 平地世界的地面离世界底只有三格，埋得下脚的大件放不进去：先把地垫高，再照选好址以后的样子摆。
            ChunkPos middle = new ChunkPos(from.x() + starts.size() * 40, from.z());
            Rotation turned = Rotation.values()[starts.size() % 4];
            int floor = level.getMinY() + grand.ground() + 4;
            StructureStart start = new StructureStart(grand, middle, 0, new PiecesContainer(grand.pieces(middle, turned, floor)));
            BoundingBox plot = start.getBoundingBox().inflatedBy(4, 0, 4);
            forced(level, plot);
            for (BlockPos cell : BlockPos.betweenClosed(plot.minX(), level.getMinY() + 1, plot.minZ(), plot.maxX(), floor, plot.maxZ())) {
                level.setBlock(cell, (cell.getY() == floor ? Blocks.GRASS_BLOCK : Blocks.STONE).defaultBlockState(), 2);
            }
            ChunkPos at = start.getChunkPos();
            BoundingBox box = start.getBoundingBox();
            test.assertTrue(at.x() - (box.minX() >> 4) <= 8 && (box.maxX() >> 4) - at.x() <= 8 && at.z() - (box.minZ() >> 4) <= 8
                    && (box.maxZ() >> 4) - at.z() <= 8, entry.getRegisteredName() + " 伸出了起点八个区块以外，远处的会缺一截：" + box);
            WildSettlement expected = grand.describe(start.getPieces()).orElseThrow();
            BlockPos mark = expected.houses().getFirst().entrance();
            WildSites.furnish((world, frame, chunk, random) -> {
                if (frame.site().equals(expected.kind()) && chunk.isInside(mark)) {
                    test.assertTrue(frame.equals(SiteFrame.of(expected)), "给内容仓的坐标和登记的对不上：" + frame);
                    furnished.computeIfAbsent(mark, key -> new java.util.concurrent.atomic.AtomicInteger()).incrementAndGet();
                }
            });
            long began = System.nanoTime();
            place(level, start);
            System.out.println("[wild-houses-grand] " + entry.getRegisteredName() + " 整座落完 " + (System.nanoTime() - began) / 1_000_000 + " ms，转向 "
                    + SiteFrame.of(expected).rotation());
            starts.add(start);
        }
        test.runAfterDelay(SETTLE, () -> {
            List<String> problems = new ArrayList<>();
            for (StructureStart start : starts) {
                GrandStructure grand = (GrandStructure) start.getStructure();
                WildSettlement found = registered(test, start);
                SiteFrame frame = SiteFrame.of(found);
                WildHouse house = found.houses().getFirst();
                for (int i = 0; i < grand.anchors().size(); i++) {
                    BlockPos local = grand.anchors().get(i).pos();
                    test.assertTrue(frame.toWorld(local).equals(house.anchors().get(i).pos()) && frame.toLocal(frame.toWorld(local)).equals(local),
                            found.id() + " 锚点换算不对：" + grand.anchors().get(i));
                }
                test.assertTrue(house.anchors().stream().allMatch(anchor -> house.contains(anchor.pos())), found.id() + " 锚点在外头");
                test.assertTrue(furnished.containsKey(house.entrance()) && furnished.get(house.entrance()).get() == 1, found.id() + " 往里放东西的口子没来或来了不止一回");
                test.assertTrue(ready.contains(found.id()) && WildSites.isReady(level, found.id()), found.id() + " 落定了没有告诉内容仓");
                grand(level, grand, start, frame, problems);
            }
            test.assertTrue(problems.isEmpty(), String.join("；", problems));
            test.succeed();
        });
    }

    private static void grand(ServerLevel level, GrandStructure grand, StructureStart start, SiteFrame frame, List<String> problems) {
        List<String> wrong = new ArrayList<>();
        int[] seen = new int[1];
        for (StructurePiece piece : start.getPieces()) {
            if (!(piece instanceof GrandPart part)) {
                continue;
            }
            GrandCells cells = GrandCells.of(level.getServer().getResourceManager(), part.file());
            BoundingBox box = part.getBoundingBox();
            ChunkPos.rangeClosed(ChunkPos.containing(new BlockPos(box.minX(), 0, box.minZ())), ChunkPos.containing(new BlockPos(box.maxX(), 0, box.maxZ())))
                    .forEach(chunk -> part.forEach(cells, chunk, (x, y, z, kind) -> {
                        BlockPos at = new BlockPos(x, y, z);
                        BlockState want = cells.kinds()[kind].rotate(part.rotation());
                        BlockState have = level.getBlockState(at);
                        seen[0]++;
                        if (!box.isInside(at) || !(want.isAir() ? have.getCollisionShape(level, at).isEmpty() : have.is(want.getBlock()) || withers(want, have))) {
                            wrong.add(frame.toLocal(at).toShortString() + " 该是 " + want + "，是 " + have);
                        }
                    }));
        }
        // 平地上轮廓外第一圈和里头一样高，不起坎。
        int uneven = 0;
        for (BlockPos rim : grand.site().rim()) {
            for (var side : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                BlockPos out = rim.relative(side);
                if (!grand.site().inside(out.getX(), out.getZ())) {
                    BlockPos at = frame.toWorld(out.atY(grand.ground()));
                    uneven += level.getBlockState(at).getCollisionShape(level, at).isEmpty() || !level.getBlockState(at.above()).getCollisionShape(level, at.above()).isEmpty() ? 1 : 0;
                }
            }
        }
        if (seen[0] < 100_000 || !wrong.isEmpty() || uneven > 0) {
            problems.add(frame.site() + " 核了 " + seen[0] + " 格，" + wrong.size() + " 格不对，边上 " + uneven + " 处不平：" + wrong.stream().limit(6).toList());
        }
    }

    @GameTest(maxTicks = 1200)
    public void surfaceMatchesTheGeneratorColumnByColumn(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        var access = level.registryAccess();
        var settings = access.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(net.minecraft.world.level.levelgen.NoiseGeneratorSettings.OVERWORLD);
        var parameters = access.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                .getOrThrow(net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists.OVERWORLD);
        var generator = new net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator(
                net.minecraft.world.level.biome.MultiNoiseBiomeSource.createFromPreset(parameters), settings);
        var noise = net.minecraft.world.level.levelgen.RandomState.create(access, net.minecraft.world.level.levelgen.NoiseGeneratorSettings.OVERWORLD, COLUMNS_SEED);
        var random = net.minecraft.util.RandomSource.create(COLUMNS_SEED);
        List<String> wrong = new ArrayList<>();
        long[] spent = new long[2];
        int unknown = 0;
        int wet = 0;
        for (int i = 0; i < COLUMN_CHUNKS; i++) {
            ChunkPos chunk = new ChunkPos(random.nextInt(1000) - 500, random.nextInt(1000) - 500);
            var context = new Structure.GenerationContext(access, generator, generator.getBiomeSource(), noise, level.getStructureManager(),
                    COLUMNS_SEED, chunk, level, biome -> true);
            GeneratorTerrain terrain = new GeneratorTerrain(context);
            long began = System.nanoTime();
            int[] all = SurfaceNoise.sample(context, generator, chunk.x(), chunk.z());
            spent[0] += System.nanoTime() - began;
            for (int at = 0; at < all.length; at++) {
                int x = chunk.getMinBlockX() + at / SurfaceNoise.SIDE * 4 + SurfaceNoise.OFFSET;
                int z = chunk.getMinBlockZ() + at % SurfaceNoise.SIDE * 4 + SurfaceNoise.OFFSET;
                began = System.nanoTime();
                int want = terrain.single(x, z);
                spent[1] += System.nanoTime() - began;
                wet += want & 1;
                if (all[at] == SurfaceNoise.UNKNOWN) {
                    unknown++;
                } else if (all[at] != want) {
                    wrong.add(x + "," + z + " 该是 " + want + " 是 " + all[at]);
                }
            }
        }
        System.out.println("[wild-houses-columns] " + COLUMN_CHUNKS + " 个区块：一起取 " + spent[0] / 1000 + " µs，逐柱 " + spent[1] / 1000
                + " µs；罩不住 " + unknown + " 柱，水面 " + wet + " 柱");
        test.assertTrue(wrong.isEmpty(), wrong.size() + " 柱对不上：" + wrong.stream().limit(8).toList());
        test.assertTrue(unknown <= COLUMN_CHUNKS, "罩不住的有 " + unknown + " 柱");
        test.succeed();
    }

    @GameTest(maxTicks = 1200)
    public void shoreSitesStandInRealWater(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        List<Placed> placed = new ArrayList<>();
        for (Holder<Structure> entry : sites(level)) {
            SiteStructure site = (SiteStructure) entry.value();
            if (site.embed() != SiteStructure.Embed.SHORE) {
                continue;
            }
            HousePiece.Water water = site.water().orElseThrow();
            ChunkPos chunk = away(test, -340, placed.size() * 8);
            BlockPos middle = chunk.getMiddleBlockPosition(0);
            forced(level, new BoundingBox(middle.getX() - 24, 0, middle.getZ() - 24, middle.getX() + 24, 0, middle.getZ() + 24));
            int top = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, middle.getX(), middle.getZ()) - 1;
            // 岸在北；水从模板写的那一排起，三格深，比模板再往外宽几格，水面以上挖空。
            BlockPos origin = middle.atY(top - site.ground());
            int surface = water.from().getY();
            int shore = water.from().getZ();
            int width = water.to().getX();
            int far = water.to().getZ() + 6;
            for (BlockPos at : BlockPos.betweenClosed(origin.offset(-7, surface - 3, shore - 1), origin.offset(width + 7, surface - 3, far + 1))) {
                level.setBlock(at, Blocks.STONE.defaultBlockState(), 2);
            }
            for (BlockPos at : BlockPos.betweenClosed(origin.offset(-6, surface - 2, shore), origin.offset(width + 6, site.ground(), far))) {
                level.setBlock(at, (at.getY() > origin.getY() + surface ? Blocks.AIR : Blocks.WATER).defaultBlockState(), 2);
            }
            StructureStart start = new StructureStart(site, chunk, 0,
                    new PiecesContainer(site.pieces(level.getStructureManager(), origin, Rotation.NONE)));
            place(level, start);
            placed.add(new Placed(site, start));
        }
        test.assertTrue(placed.size() >= 7, "水边的只有 " + placed.size() + " 处");
        test.runAfterDelay(SETTLE, () -> {
            List<String> wrong = new ArrayList<>();
            for (Placed one : placed) {
                registered(test, one.start());
                HousePiece piece = piece(one.start().getPieces());
                same(test, level, one.site(), piece);
                HousePiece.Water water = one.site().water().orElseThrow();
                for (BlockPos cell : BlockPos.betweenClosed(water.from(), water.to())) {
                    BlockPos at = piece.toWorld(cell);
                    BlockState top = level.getBlockState(at);
                    BlockState below = level.getBlockState(at.below());
                    boolean pile = water.piles().contains(cell.immutable());
                    if (pile ? !below.is(top.getBlock()) || !level.getBlockState(at.below(2)).is(top.getBlock()) : !below.is(Blocks.WATER)) {
                        wrong.add(one.site().settlement().getPath() + " " + cell.toShortString() + (pile ? " 的桩子没到河底：" : " 底下的水被填了：") + below);
                    }
                }
                if (!level.getFluidState(piece.toWorld(water.to().offset(0, 0, 3))).isSource()) {
                    wrong.add(one.site().settlement().getPath() + " 模板外头的水没了");
                }
            }
            test.assertTrue(wrong.isEmpty(), wrong.size() + " 处不对：" + wrong.stream().limit(8).toList());
            test.succeed();
        });
    }

    private record Placed(SiteStructure site, StructureStart start) {}

    static List<Holder<Structure>> sites(ServerLevel level) {
        return List.of("wayside", "stronghold", "secret").stream()
                .flatMap(group -> level.registryAccess().lookupOrThrow(Registries.STRUCTURE_SET).getValue(WildHousesMod.id(group)).structures().stream())
                .map(entry -> entry.structure()).toList();
    }

    private static HousePiece piece(List<StructurePiece> pieces) {
        return pieces.stream().filter(HousePiece.class::isInstance).map(HousePiece.class::cast).findFirst().orElseThrow();
    }

    /** 嵌进地形的：垫一片平地（地下的垫够深）直接落，山全靠代码盖。 */
    @GameTest(maxTicks = 1200)
    public void sunkenSitesStandWholeAndCovered(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        List<Placed> placed = new ArrayList<>();
        for (Holder<Structure> entry : sites(level)) {
            SiteStructure site = (SiteStructure) entry.value();
            if ((site.embed() == SiteStructure.Embed.FLAT || site.water().isPresent()) && site.joined().isEmpty()) {
                continue;
            }
            Rotation rotation = Rotation.values()[placed.size() % 4];
            ChunkPos chunk = away(test, -440, placed.size() * 8);
            boolean high = site.embed() == SiteStructure.Embed.LEDGE || site.embed() == SiteStructure.Embed.PEAK || site.embed() == SiteStructure.Embed.GORGE;
            BlockPos origin = chunk.getMiddleBlockPosition(60);
            List<StructurePiece> pieces = site.pieces(level.getStructureManager(), origin, rotation);
            HousePiece house = piece(pieces);
            BoundingBox box = pieces.stream().filter(SitePart.class::isInstance).map(StructurePiece::getBoundingBox)
                    .reduce(house.getBoundingBox(), (one, other) -> BoundingBox.encapsulatingBoxes(List.of(one, other)).orElseThrow());
            forced(level, box.inflatedBy(16, 0, 16));
            // 地面：贴崖的、峰顶的、跨涧的在底下十格（看崖、山坡和藤接不接得下来），别的和模板的地面层齐。
            int top = high ? origin.getY() - DROP : origin.getY() + site.ground();
            int bottom = Math.min(top, box.minY()) - 3;
            for (BlockPos at : BlockPos.betweenClosed(box.minX() - 12, bottom, box.minZ() - 12, box.maxX() + 12, top, box.maxZ() + 12)) {
                level.setBlock(at, (at.getY() == top ? Blocks.GRASS_BLOCK : Blocks.STONE).defaultBlockState(), 2);
            }
            if (site.embed() == SiteStructure.Embed.UNDER) {
                // 占地上的林子，用模板里少见的木头；模板自己写了这种木头的格子（荒废庄园的枯树）核的时候不算。
                BoundingBox own = house.getBoundingBox();
                for (int x = own.minX() + 1; x <= own.maxX(); x += 5) {
                    for (int z = own.minZ() + 1; z <= own.maxZ(); z += 5) {
                        int crown = Math.min(top + 7, own.maxY());
                        for (int y = top + 1; y < crown; y++) {
                            level.setBlock(new BlockPos(x, y, z), Blocks.PALE_OAK_LOG.defaultBlockState(), 2);
                        }
                        level.setBlock(new BlockPos(x, crown, z), Blocks.PALE_OAK_LEAVES.defaultBlockState(), 2);
                    }
                }
            }
            StructureStart start = new StructureStart(site, chunk, 0, new PiecesContainer(pieces));
            place(level, start);
            placed.add(new Placed(site, start));
        }
        test.assertTrue(placed.size() >= 30, "嵌进地形的只有 " + placed.size() + " 处");
        test.runAfterDelay(SETTLE, () -> {
            List<String> wrong = new ArrayList<>();
            for (Placed one : placed) {
                registered(test, one.start());
                List<SitePart> parts = one.start().getPieces().stream().filter(SitePart.class::isInstance).map(SitePart.class::cast).toList();
                whole(level, one.site(), piece(one.start().getPieces()), parts, wrong);
                parts.forEach(part -> joined(level, part, wrong));
                BoundingBox own = piece(one.start().getPieces()).getBoundingBox();
                java.util.Set<BlockPos> written = palePart(level, one.site(), piece(one.start().getPieces()));
                long trees = BlockPos.betweenClosedStream(own).filter(at -> !written.contains(at)).map(level::getBlockState)
                        .filter(state -> state.is(Blocks.PALE_OAK_LOG) || state.is(Blocks.PALE_OAK_LEAVES)).count();
                if (trees > 0) {
                    wrong.add(one.site().settlement().getPath() + " 占地上还留着 " + trees + " 格野树");
                }
                supported(level, one.site(), piece(one.start().getPieces()), wrong);
            }
            test.assertTrue(wrong.isEmpty(), String.join("；", wrong));
            test.succeed();
        });
    }

    /** 地下的落在比地基高三格的地上：占地里的土留着，沿边不许被外圈整地夹出一道沟；紧挨占地的岩浆换成石头。 */
    @GameTest(maxTicks = 6000)
    public void sunkenSitesLeaveNoDitchAroundThem(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        int rise = 3;
        List<Placed> placed = new ArrayList<>();
        List<BlockPos> lava = new ArrayList<>();
        for (Holder<Structure> entry : sites(level)) {
            SiteStructure site = (SiteStructure) entry.value();
            if (site.embed() != SiteStructure.Embed.UNDER || site.joined().isPresent()) {
                continue;
            }
            ChunkPos chunk = away(test, -640, placed.size() * 8);
            BlockPos origin = chunk.getMiddleBlockPosition(60);
            List<StructurePiece> pieces = site.pieces(level.getStructureManager(), origin, Rotation.values()[placed.size() % 4]);
            BoundingBox box = piece(pieces).getBoundingBox();
            forced(level, box.inflatedBy(16, 0, 16));
            int top = origin.getY() + site.ground() + rise;
            for (BlockPos at : BlockPos.betweenClosed(box.minX() - 12, box.minY() - 3, box.minZ() - 12, box.maxX() + 12, top, box.maxZ() + 12)) {
                level.setBlock(at, (at.getY() == top ? Blocks.GRASS_BLOCK : Blocks.STONE).defaultBlockState(), 2);
            }
            // 西北角外头一小池岩浆。
            BlockPos pool = new BlockPos(box.minX() - 2, top, box.minZ() - 2);
            level.setBlock(pool, Blocks.LAVA.defaultBlockState(), 2);
            lava.add(pool);
            StructureStart start = new StructureStart(site, chunk, 0, new PiecesContainer(pieces));
            place(level, start);
            placed.add(new Placed(site, start));
        }
        test.assertTrue(placed.size() >= 15, "地下的只有 " + placed.size() + " 处");
        graded(test, placed, () -> {
            List<String> wrong = new ArrayList<>();
            // 露天的坑、带院子的，模板自己把沿边的高土清了；别的都该留着，不然没试到沟。
            int banked = 0;
            for (int i = 0; i < placed.size(); i++) {
                Placed one = placed.get(i);
                registered(test, one.start());
                BoundingBox box = piece(one.start().getPieces()).getBoundingBox();
                int floor = box.minY() + one.site().ground();
                int ditch = 0;
                int kept = 0;
                int wall = 0;
                for (int x = box.minX(); x <= box.maxX(); x++) {
                    for (int side : new int[] {-1, 1}) {
                        int z = side < 0 ? box.minZ() : box.maxZ();
                        int outside = SettlementGroundwork.ground(level, x, z + side);
                        kept += high(level, x, z, 1, 0, floor + rise) ? 1 : 0;
                        ditch += high(level, x, z, 1, 0, floor + rise) && outside < floor + rise ? 1 : 0;
                        wall += level.getBlockState(new BlockPos(x, floor + 1, z)).isAir() && outside > floor + 1 ? 1 : 0;
                    }
                }
                for (int z = box.minZ(); z <= box.maxZ(); z++) {
                    for (int side : new int[] {-1, 1}) {
                        int x = side < 0 ? box.minX() : box.maxX();
                        int outside = SettlementGroundwork.ground(level, x + side, z);
                        kept += high(level, x, z, 0, 1, floor + rise) ? 1 : 0;
                        ditch += high(level, x, z, 0, 1, floor + rise) && outside < floor + rise ? 1 : 0;
                        wall += level.getBlockState(new BlockPos(x, floor + 1, z)).isAir() && outside > floor + 1 ? 1 : 0;
                    }
                }
                banked += kept > 0 ? 1 : 0;
                if (ditch > 0) {
                    wrong.add(one.site().settlement().getPath() + " 沿边 " + kept + " 格留着高土，外头有 " + ditch + " 格凹下去");
                }
                if (wall > 0) {
                    wrong.add(one.site().settlement().getPath() + " 沿边是平的，外头有 " + wall + " 格直坎");
                }
                int inner = 0;
                // 模板自己写的草皮（垒起来的土台）不算天然高土。
                java.util.Set<BlockPos> turf = new java.util.HashSet<>();
                HousePiece house = piece(one.start().getPieces());
                level.getStructureManager().getOrCreate(one.site().template())
                        .filterBlocks(house.origin(), HousePiece.settings(house.rotation()), Blocks.GRASS_BLOCK).forEach(info -> turf.add(info.pos().immutable()));
                for (int x = box.minX(); x <= box.maxX(); x++) {
                    for (int z = box.minZ(); z <= box.maxZ(); z++) {
                        if (level.getBlockState(new BlockPos(x, floor + rise, z)).is(Blocks.GRASS_BLOCK) && !turf.contains(new BlockPos(x, floor + rise, z))) {
                            for (net.minecraft.core.Direction side : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                                BlockPos court = new BlockPos(x, floor + 1, z).relative(side);
                                inner += box.isInside(court) && level.getBlockState(court).isAir() ? 1 : 0;
                            }
                        }
                    }
                }
                if (inner > 0) {
                    wrong.add(one.site().settlement().getPath() + " 前庭边上有 " + inner + " 格三格高的直壁");
                }
                if (level.getBlockState(lava.get(i)).is(Blocks.LAVA)) {
                    wrong.add(one.site().settlement().getPath() + " 边上的岩浆还在");
                }
            }
            test.assertTrue(banked >= 5, "沿边留着高土的只有 " + banked + " 处");
            test.assertTrue(wrong.isEmpty(), String.join("；", wrong));
            test.succeed();
        });
    }

    /** 雪地里落的：外圈整过的地雪要盖回去，草皮记的「顶上有雪」和真的对得上（对不上画成灰草）。一半落得比四周低两格，一半高两格。 */
    @GameTest(maxTicks = 6000)
    public void snowIsLaidBackAroundSites(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        List<Placed> placed = new ArrayList<>();
        for (Holder<Structure> entry : sites(level)) {
            SiteStructure site = (SiteStructure) entry.value();
            if (site.embed() != SiteStructure.Embed.FLAT || site.joined().isPresent() || placed.size() >= 12) {
                continue;
            }
            ChunkPos chunk = away(test, -740, placed.size() * 8);
            BlockPos origin = chunk.getMiddleBlockPosition(60);
            List<StructurePiece> pieces = site.pieces(level.getStructureManager(), origin, Rotation.values()[placed.size() % 4]);
            BoundingBox box = piece(pieces).getBoundingBox();
            forced(level, box.inflatedBy(16, 0, 16));
            int top = origin.getY() + site.ground() + (placed.size() % 2 == 0 ? 2 : -2);
            BlockState turf = Blocks.GRASS_BLOCK.defaultBlockState().setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.SNOWY, true);
            for (BlockPos at : BlockPos.betweenClosed(box.minX() - 12, box.minY() - 6, box.minZ() - 12, box.maxX() + 12, top + 1, box.maxZ() + 12)) {
                level.setBlock(at, at.getY() > top ? Blocks.SNOW.defaultBlockState() : at.getY() == top ? turf : Blocks.DIRT.defaultBlockState(),
                        net.minecraft.world.level.block.Block.UPDATE_CLIENTS | net.minecraft.world.level.block.Block.UPDATE_KNOWN_SHAPE);
            }
            StructureStart start = new StructureStart(site, chunk, 0, new PiecesContainer(pieces));
            place(level, start);
            placed.add(new Placed(site, start));
        }
        test.assertTrue(placed.size() >= 10, "平地的只有 " + placed.size() + " 处");
        graded(test, placed, () -> {
            List<String> wrong = new ArrayList<>();
            int moved = 0;
            for (int i = 0; i < placed.size(); i++) {
                Placed one = placed.get(i);
                registered(test, one.start());
                BoundingBox box = piece(one.start().getPieces()).getBoundingBox();
                int before = box.minY() + one.site().ground() + (i % 2 == 0 ? 2 : -2);
                int grey = 0;
                int bare = 0;
                for (int x = box.minX() - 8; x <= box.maxX() + 8; x++) {
                    for (int z = box.minZ() - 8; z <= box.maxZ() + 8; z++) {
                        if (x >= box.minX() && x <= box.maxX() && z >= box.minZ() && z <= box.maxZ()) {
                            continue;
                        }
                        BlockPos ground = new BlockPos(x, SettlementGroundwork.ground(level, x, z), z);
                        BlockState turf = level.getBlockState(ground);
                        boolean snow = level.getBlockState(ground.above()).is(Blocks.SNOW);
                        moved += ground.getY() == before ? 0 : 1;
                        grey += turf.is(Blocks.GRASS_BLOCK)
                                && turf.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.SNOWY) != snow ? 1 : 0;
                        // 挨着灯的会化；原来高两格的那几处，雪在削平之前就可能已经被檐下的灯化掉，所以原来那一层也要量。
                        boolean melts = level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, ground.above()) > 11
                                || level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, new BlockPos(x, before + 1, z)) > 11;
                        bare += !snow && !melts ? 1 : 0;
                    }
                }
                if (grey + bare > 0) {
                    wrong.add(one.site().settlement().getPath() + " 外圈灰草 " + grey + " 格、没雪 " + bare + " 格");
                }
            }
            test.assertTrue(moved > 0, "外圈一格都没整过，什么也没试到");
            test.assertTrue(wrong.isEmpty(), String.join("；", wrong));
            test.succeed();
        });
    }

    /** 四周比它高六格的平地地点：外圈往外一格最多升一格，不是一个直上直下的坑。 */
    @GameTest(maxTicks = 6000)
    public void highGroundIsCutToASlope(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        int rise = 6;
        List<Placed> placed = new ArrayList<>();
        for (Holder<Structure> entry : sites(level)) {
            SiteStructure site = (SiteStructure) entry.value();
            if (site.embed() != SiteStructure.Embed.FLAT || site.joined().isPresent() || placed.size() >= 4) {
                continue;
            }
            ChunkPos chunk = away(test, -840, placed.size() * 8);
            BlockPos origin = chunk.getMiddleBlockPosition(60);
            List<StructurePiece> pieces = site.pieces(level.getStructureManager(), origin, Rotation.values()[placed.size() % 4]);
            BoundingBox box = piece(pieces).getBoundingBox();
            forced(level, box.inflatedBy(24, 0, 24));
            int top = origin.getY() + site.ground() + rise;
            for (BlockPos at : BlockPos.betweenClosed(box.minX() - 16, box.minY() - 3, box.minZ() - 16, box.maxX() + 16, top, box.maxZ() + 16)) {
                level.setBlock(at, (at.getY() == top ? Blocks.GRASS_BLOCK : Blocks.DIRT).defaultBlockState(), 2);
            }
            StructureStart start = new StructureStart(site, chunk, 0, new PiecesContainer(pieces));
            place(level, start);
            placed.add(new Placed(site, start));
        }
        graded(test, placed, () -> {
            List<String> wrong = new ArrayList<>();
            for (Placed one : placed) {
                BoundingBox box = piece(one.start().getPieces()).getBoundingBox();
                int floor = box.minY() + one.site().ground();
                int steep = 0;
                for (int x = box.minX() - rise; x <= box.maxX() + rise; x++) {
                    for (int z = box.minZ() - rise; z <= box.maxZ() + rise; z++) {
                        int out = Math.max(Math.max(box.minX() - x, x - box.maxX()), Math.max(box.minZ() - z, z - box.maxZ()));
                        steep += out > 0 && SettlementGroundwork.ground(level, x, z) > floor + out ? 1 : 0;
                    }
                }
                if (steep > 0) {
                    wrong.add(one.site().settlement().getPath() + " 外圈有 " + steep + " 格比坡高");
                }
            }
            test.assertTrue(wrong.isEmpty(), String.join("；", wrong));
            test.succeed();
        });
    }

    /** 压着占地边长的巨型蘑菇和树一样整棵清：模板只削掉占地里那半，外头不许留菌柄、菌盖。 */
    @GameTest(maxTicks = 6000)
    public void giantMushroomIsClearedWhole(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        SiteStructure site = sites(level).stream().map(entry -> (SiteStructure) entry.value())
                .filter(one -> one.embed() == SiteStructure.Embed.FLAT && one.joined().isEmpty()).findFirst().orElseThrow();
        ChunkPos chunk = away(test, -940, 0);
        BlockPos origin = chunk.getMiddleBlockPosition(60);
        List<StructurePiece> pieces = site.pieces(level.getStructureManager(), origin, Rotation.NONE);
        BoundingBox box = piece(pieces).getBoundingBox();
        forced(level, box.inflatedBy(24, 0, 24));
        int top = origin.getY() + site.ground();
        for (BlockPos at : BlockPos.betweenClosed(box.minX() - 16, top - 3, box.minZ() - 16, box.maxX() + 16, top, box.maxZ() + 16)) {
            level.setBlock(at, (at.getY() == top ? Blocks.MYCELIUM : Blocks.DIRT).defaultBlockState(), 2);
        }
        BlockPos stem = new BlockPos(box.maxX() + 1, top + 1, box.minZ() + 2);
        for (BlockPos at : BlockPos.betweenClosed(stem.offset(-3, 5, -3), stem.offset(3, 5, 3))) {
            level.setBlock(at, Blocks.BROWN_MUSHROOM_BLOCK.defaultBlockState(), 2);
        }
        for (int up = 0; up < 5; up++) {
            level.setBlock(stem.above(up), Blocks.MUSHROOM_STEM.defaultBlockState(), 2);
        }
        StructureStart start = new StructureStart(site, chunk, 0, new PiecesContainer(pieces));
        place(level, start);
        graded(test, List.of(new Placed(site, start)), () -> {
            long left = BlockPos.betweenClosedStream(stem.offset(-3, 0, -3), stem.offset(3, 5, 3)).map(level::getBlockState)
                    .filter(state -> state.is(Blocks.BROWN_MUSHROOM_BLOCK) || state.is(Blocks.MUSHROOM_STEM)).count();
            test.assertTrue(left == 0, "巨型蘑菇还剩 " + left + " 格");
            test.succeed();
        });
    }

    /** 雪地里地下的地点：占地里露天的野地上长着比模板高的树，整地才砍，砍完底下也要补上雪。 */
    @GameTest(maxTicks = 6000)
    public void snowIsLaidUnderFelledCrowns(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        SiteStructure site = sites(level).stream().map(entry -> (SiteStructure) entry.value())
                .filter(one -> one.embed() == SiteStructure.Embed.UNDER && one.settlement().getPath().equals("buried_river")).findFirst().orElseThrow();
        ChunkPos chunk = away(test, -1040, 0);
        BlockPos origin = chunk.getMiddleBlockPosition(60);
        List<StructurePiece> pieces = site.pieces(level.getStructureManager(), origin, Rotation.NONE);
        BoundingBox box = piece(pieces).getBoundingBox();
        forced(level, box.inflatedBy(24, 0, 24));
        int top = box.minY() + site.ground();
        Holder<net.minecraft.world.level.biome.Biome> cold = level.registryAccess().lookupOrThrow(Registries.BIOME)
                .getOrThrow(net.minecraft.world.level.biome.Biomes.SNOWY_TAIGA);
        for (ChunkPos at : ChunkPos.rangeClosed(ChunkPos.containing(new BlockPos(box.minX() - 8, 0, box.minZ() - 8)),
                ChunkPos.containing(new BlockPos(box.maxX() + 8, 0, box.maxZ() + 8))).toList()) {
            // 一次最多填三万多格，按区块、按高度分着填。
            for (int y = top - 32; y < box.maxY() + 32; y += 32) {
                var filled = net.minecraft.server.commands.FillBiomeCommand.fill(level, new BlockPos(at.getMinBlockX(), y, at.getMinBlockZ()),
                        new BlockPos(at.getMaxBlockX(), y + 31, at.getMaxBlockZ()), cold);
                test.assertTrue(filled.left().isPresent(), "群系没改成");
            }
        }
        for (BlockPos at : BlockPos.betweenClosed(box.minX() - 12, box.minY() - 2, box.minZ() - 12, box.maxX() + 12, top, box.maxZ() + 12)) {
            level.setBlock(at, (at.getY() == top ? Blocks.GRASS_BLOCK : Blocks.DIRT).defaultBlockState(),
                    net.minecraft.world.level.block.Block.UPDATE_CLIENTS | net.minecraft.world.level.block.Block.UPDATE_KNOWN_SHAPE);
        }
        BlockState crown = Blocks.SPRUCE_LEAVES.defaultBlockState().setValue(net.minecraft.world.level.block.LeavesBlock.DISTANCE, 1);
        int high = box.maxY() + 3;
        for (BlockPos at : BlockPos.betweenClosed(box.minX(), high, box.minZ(), box.maxX(), high, box.maxZ())) {
            level.setBlock(at, crown, net.minecraft.world.level.block.Block.UPDATE_CLIENTS | net.minecraft.world.level.block.Block.UPDATE_KNOWN_SHAPE);
        }
        StructureStart start = new StructureStart(site, chunk, 0, new PiecesContainer(pieces));
        place(level, start);
        graded(test, List.of(new Placed(site, start)), () -> {
            int laid = 0;
            int bare = 0;
            int leaves = 0;
            for (int x = box.minX(); x <= box.maxX(); x++) {
                for (int z = box.minZ(); z <= box.maxZ(); z++) {
                    leaves += level.getBlockState(new BlockPos(x, high, z)).is(Blocks.SPRUCE_LEAVES) ? 1 : 0;
                    BlockPos above = new BlockPos(x, level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, x, z), z);
                    if (level.getBlockState(above.below()).is(Blocks.SNOW) || level.getBlockState(above).is(Blocks.SNOW)) {
                        laid++;
                    } else if (level.getBlockState(above.below()).is(Blocks.GRASS_BLOCK) && level.getBlockState(above).isAir()
                            && level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, above) < 10) {
                        bare++;
                    }
                }
            }
            test.assertTrue(leaves == 0, "树冠还剩 " + leaves + " 格");
            test.assertTrue(laid > 40, "占地里只有 " + laid + " 格有雪，没试到");
            test.assertTrue(bare == 0, "占地里还有 " + bare + " 格草地没雪");
            test.succeed();
        });
    }

    /** 等这几处都整完地再核：整仓一起跑时整地要排队，等固定的刻数会核在它前头。 */
    private static void graded(GameTestHelper test, List<Placed> placed, Runnable check) {
        ServerLevel level = test.getLevel();
        test.startSequence().thenIdle(SETTLE).thenWaitUntil(() -> {
            List<String> left = new ArrayList<>();
            for (Placed one : placed) {
                BlockPos middle = piece(one.start().getPieces()).getBoundingBox().getCenter();
                boolean done = dev.kizuna.meridian.wildhouses.api.WildSettlements.nearest(level, middle, one.site().settlement())
                        .filter(found -> found.bounds().isInside(middle)).filter(found -> SettlementGroundwork.done(level, found.id())).isPresent();
                if (!done) {
                    left.add(one.site().settlement().getPath());
                }
            }
            test.assertTrue(left.isEmpty(), "还没整完地：" + String.join("、", left));
        }).thenExecute(check);
    }

    /** 占地边上这一格连同沿边两侧各一格都还是原来那么高：离出口远，外头不该动。 */
    private static boolean high(ServerLevel level, int x, int z, int alongX, int alongZ, int top) {
        for (int step = -1; step <= 1; step++) {
            if (!level.getBlockState(new BlockPos(x + step * alongX, top, z + step * alongZ)).is(Blocks.GRASS_BLOCK)) {
                return false;
            }
        }
        return true;
    }

    /** 模板自己写了苍白橡木的格子。 */
    private static java.util.Set<BlockPos> palePart(ServerLevel level, SiteStructure site, HousePiece piece) {
        StructureTemplate template = level.getStructureManager().getOrCreate(site.template());
        java.util.Set<BlockPos> found = new java.util.HashSet<>();
        for (var block : List.of(Blocks.PALE_OAK_LOG, Blocks.PALE_OAK_LEAVES)) {
            template.filterBlocks(piece.origin(), HousePiece.settings(piece.rotation()), block).forEach(info -> found.add(info.pos().immutable()));
        }
        return found;
    }

    /** 贴崖的：崖面一路接到地面，台子前头底下是空的，藤接到地面、长的有歇脚石；峰顶的、跨涧的两头：底下垫实。 */
    private static void supported(ServerLevel level, SiteStructure site, HousePiece piece, List<String> problems) {
        StructureTemplate template = level.getStructureManager().getOrCreate(site.template());
        String name = site.settlement().getPath();
        int hollow = 0;
        if (site.embed() == SiteStructure.Embed.LEDGE) {
            for (int down = 1; down < DROP; down++) {
                for (int x = 0; x < template.getSize().getX(); x++) {
                    BlockPos wall = piece.toWorld(new BlockPos(x, -down, template.getSize().getZ() - 1));
                    hollow += level.getBlockState(wall).getCollisionShape(level, wall).isEmpty() ? 1 : 0;
                    BlockPos front = piece.toWorld(new BlockPos(x, -down, 0));
                    if (!level.getBlockState(front).getCollisionShape(level, front).isEmpty()) {
                        problems.add(name + " 台子前头底下被填了：" + x + "," + -down);
                        return;
                    }
                }
            }
            boolean rested = true;
            for (StructureTemplate.StructureBlockInfo info : template.filterBlocks(piece.origin(), HousePiece.settings(piece.rotation()), Blocks.VINE)) {
                if (info.pos().getY() != piece.origin().getY()) {
                    continue;
                }
                BlockPos ground = info.pos().below(DROP);
                for (BlockPos at = info.pos().below(); at.getY() > ground.getY(); at = at.below()) {
                    if (!level.getBlockState(at).is(Blocks.VINE)) {
                        problems.add(name + " 的藤没接到地面，断在 " + at.subtract(piece.origin()).toShortString() + "：" + level.getBlockState(at));
                        return;
                    }
                }
                BlockPos rest = info.pos().below(6).relative(piece.rotation().rotate(net.minecraft.core.Direction.EAST));
                rested &= !level.getBlockState(rest).getCollisionShape(level, rest).isEmpty();
            }
            if (name.equals("hermit_cliff") && !rested) {
                problems.add(name + " 的藤旁边没有歇脚石");
            }
        } else if (site.embed() == SiteStructure.Embed.PEAK || site.embed() == SiteStructure.Embed.GORGE) {
            for (StructureTemplate.StructureBlockInfo info : template.filterBlocks(piece.origin(), HousePiece.settings(piece.rotation()), Blocks.STONE)) {
                BlockPos below = info.pos().below();
                hollow += info.pos().getY() == piece.origin().getY() && level.getBlockState(below).isAir() ? 1 : 0;
            }
            Vec3i size = template.getSize();
            if (site.embed() == SiteStructure.Embed.PEAK) {
                // 四面都抹成山坡：每面正中往外三格，比地面层最多低五格，不是直上直下的墙。
                for (BlockPos side : List.of(new BlockPos(size.getX() / 2, 0, -3), new BlockPos(size.getX() / 2, 0, size.getZ() + 2),
                        new BlockPos(-3, 0, size.getZ() / 2), new BlockPos(size.getX() + 2, 0, size.getZ() / 2))) {
                    BlockPos at = piece.toWorld(side);
                    int low = piece.origin().getY() + site.ground() - SettlementGroundwork.ground(level, at.getX(), at.getZ());
                    if (low > 5) {
                        problems.add(name + " 模板 " + side.toShortString() + " 那面是直墙，外头低 " + low + " 格");
                    }
                }
            }
            BlockPos chasm = piece.toWorld(new BlockPos(size.getX() / 2, -1, size.getZ() / 2));
            if (site.embed() == SiteStructure.Embed.GORGE && !level.getBlockState(chasm).isAir()) {
                problems.add(name + " 桥底下的涧被填了：" + level.getBlockState(chasm));
            }
        }
        if (hollow > 0) {
            problems.add(name + " 底下有 " + hollow + " 格悬空");
        }
    }

    /** 每座桥：架在一条真的河上，两头踩实，桥墩到河底，桥下还是水，从这头走得到那头（断桥走不到）。 */
    @GameTest(maxTicks = 1200)
    public void bridgesCrossRealWater(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        List<Placed> placed = new ArrayList<>();
        for (Holder<Structure> entry : sites(level)) {
            SiteStructure site = (SiteStructure) entry.value();
            if (site.embed() != SiteStructure.Embed.SPAN) {
                continue;
            }
            HousePiece.Water water = site.water().orElseThrow();
            int width = level.getStructureManager().getOrCreate(site.template()).getSize().getX();
            ChunkPos chunk = away(test, -540, placed.size() * 8);
            BlockPos middle = chunk.getMiddleBlockPosition(0);
            forced(level, new BoundingBox(middle.getX() - 48, 0, middle.getZ() - 48, middle.getX() + 48, 0, middle.getZ() + 48));
            BlockPos origin = middle.atY(level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, middle.getX(), middle.getZ()) - 1);
            int gap = site.span().orElseThrow().gap().getLast();
            int from = (water.from().getZ() + water.to().getZ() - gap + 1) / 2;
            // 河和岸齐平，三格深，横着穿过桥底。
            for (BlockPos at : BlockPos.betweenClosed(origin.offset(-10, -4, from - 1), origin.offset(width + 9, -3, from + gap))) {
                level.setBlock(at, Blocks.STONE.defaultBlockState(), 2);
            }
            for (BlockPos at : BlockPos.betweenClosed(origin.offset(-9, -2, from), origin.offset(width + 8, 0, from + gap - 1))) {
                level.setBlock(at, Blocks.WATER.defaultBlockState(), 2);
            }
            StructureStart start = new StructureStart(site, chunk, 0, new PiecesContainer(site.pieces(level.getStructureManager(), origin, Rotation.NONE)));
            place(level, start);
            placed.add(new Placed(site, start));
        }
        test.assertTrue(placed.size() == 4, "桥有 " + placed.size() + " 座");
        test.runAfterDelay(SETTLE, () -> {
            List<String> wrong = new ArrayList<>();
            for (Placed one : placed) {
                registered(test, one.start());
                HousePiece piece = piece(one.start().getPieces());
                same(test, level, one.site(), piece);
                String name = one.site().settlement().getPath();
                HousePiece.Water water = one.site().water().orElseThrow();
                int gap = one.site().span().orElseThrow().gap().getLast();
                int first = (water.from().getZ() + water.to().getZ() - gap + 1) / 2;
                for (BlockPos pile : water.piles()) {
                    BlockPos under = piece.toWorld(pile.below());
                    if (level.getBlockState(under).getCollisionShape(level, under).isEmpty()) {
                        wrong.add(name + " 的桥墩没到底：" + pile.toShortString());
                    }
                }
                for (BlockPos cell : BlockPos.betweenClosed(new BlockPos(water.from().getX(), 0, first), new BlockPos(water.to().getX(), 0, first + gap - 1))) {
                    if (!water.piles().contains(cell.immutable()) && !level.getFluidState(piece.toWorld(cell.below())).isSource()) {
                        wrong.add(name + " 桥下的水没了：" + cell.toShortString());
                    }
                }
                int length = level.getStructureManager().getOrCreate(one.site().template()).getSize().getZ();
                if (crosses(level, piece, water.to().getX() + 1, length) == name.equals("broken_bridge")) {
                    wrong.add(name + (name.equals("broken_bridge") ? " 断了却走得过去" : " 走不到对岸"));
                }
            }
            test.assertTrue(wrong.isEmpty(), wrong.size() + " 处不对：" + wrong.stream().limit(8).toList());
            test.succeed();
        });
    }

    /** 从桥这头沿桥面一步一格（上下最多一格，不下水）走不走得到那头。 */
    private static boolean crosses(ServerLevel level, HousePiece piece, int width, int length) {
        java.util.Set<BlockPos> seen = new java.util.HashSet<>();
        java.util.ArrayDeque<BlockPos> open = new java.util.ArrayDeque<>();
        for (int x = 0; x < width; x++) {
            BlockPos foot = new BlockPos(x, 1, 0);
            if (stands(level, piece, foot)) {
                seen.add(foot);
                open.add(foot);
            }
        }
        while (!open.isEmpty()) {
            BlockPos at = open.poll();
            if (at.getZ() == length - 1) {
                return true;
            }
            for (net.minecraft.core.Direction way : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                for (int rise = -1; rise <= 1; rise++) {
                    BlockPos next = at.relative(way).above(rise);
                    if (next.getX() >= 0 && next.getX() < width && next.getZ() >= 0 && next.getZ() < length && !seen.contains(next) && stands(level, piece, next)) {
                        seen.add(next);
                        open.add(next);
                    }
                }
            }
        }
        return false;
    }

    /** 脚下实、身上两格空。半砖和台阶占着脚那格时算站在它上面一格。 */
    private static boolean stands(ServerLevel level, HousePiece piece, BlockPos local) {
        BlockPos feet = piece.toWorld(local);
        return !level.getBlockState(feet.below()).getCollisionShape(level, feet.below()).isEmpty()
                && level.getBlockState(feet).getCollisionShape(level, feet).isEmpty()
                && level.getBlockState(feet.above()).getCollisionShape(level, feet.above()).isEmpty();
    }

    /** 模板写了的格子一格不差（写空气的没有实心东西），崖里的洞壳上头都盖着土石。 */
    private static void whole(ServerLevel level, SiteStructure site, HousePiece piece, List<SitePart> parts, List<String> problems) {
        StructureTemplate template = level.getStructureManager().getOrCreate(site.template());
        List<String> wrong = new ArrayList<>();
        java.util.Map<Long, Integer> tops = new java.util.HashMap<>();
        // 模板在这一列最高写了空气的地方：比实心的还高，就是本来就露天的（石坑、剑崖）。
        java.util.Map<Long, Integer> open = new java.util.HashMap<>();
        for (var block : net.minecraft.core.registries.BuiltInRegistries.BLOCK) {
            for (StructureTemplate.StructureBlockInfo info : template.filterBlocks(piece.origin(), HousePiece.settings(piece.rotation()), block)) {
                // 拼上去的盖掉的那几格，归它自己核。
                if (parts.stream().flatMap(part -> part.boxes().stream()).anyMatch(box -> box.isInside(info.pos()))) {
                    continue;
                }
                BlockState have = level.getBlockState(info.pos());
                if (info.state().isAir()) {
                    open.merge(BlockPos.asLong(info.pos().getX(), 0, info.pos().getZ()), info.pos().getY(), Math::max);
                    if (!have.getCollisionShape(level, info.pos()).isEmpty() && !prop(site, have)) {
                        wrong.add(info.pos().subtract(piece.origin()).toShortString() + " 该空着，是 " + have.getBlock().getDescriptionId());
                    }
                    continue;
                }
                if (!have.is(block) && !withers(info.state(), have) && !swapped(site, piece, info, have) && !thawed(level, info.pos(), info.state(), have) && !unhung(level, info.pos(), info.state(), have)) {
                    wrong.add(info.pos().subtract(piece.origin()).toShortString() + " 该是 " + block.getDescriptionId() + "，是 " + have.getBlock().getDescriptionId());
                }
                tops.merge(BlockPos.asLong(info.pos().getX(), 0, info.pos().getZ()), info.pos().getY(), Math::max);
            }
        }
        wrong.addAll(missing(level, site, piece, parts));
        if (!wrong.isEmpty()) {
            problems.add(site.settlement().getPath() + " 有 " + wrong.size() + " 格不对：" + wrong.stream().limit(5).toList());
        }
        if (site.embed() != SiteStructure.Embed.CLIFF) {
            return;
        }
        int bare = 0;
        BlockPos into = BlockPos.ZERO.relative(piece.rotation().rotate(net.minecraft.core.Direction.SOUTH));
        for (var top : tops.entrySet()) {
            if (open.getOrDefault(top.getKey(), Integer.MIN_VALUE) > top.getValue()) {
                continue;
            }
            BlockPos at = BlockPos.of(top.getKey());
            // 门脸那几排（露天和崖面）本来就露着。
            BlockPos from = at.subtract(piece.origin().atY(0));
            int depth = from.getX() * into.getX() + from.getZ() * into.getZ();
            if (depth >= site.front() + 2 && level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, at.getX(), at.getZ()) - 1 <= top.getValue()) {
                bare++;
            }
        }
        if (bare > 0) {
            problems.add(site.settlement().getPath() + " 有 " + bare + " 列洞壳露在外头");
        }
    }

    /** 结构表里写着要另外摆的家什，占的是模板里的空格。表里没写的摆件照样算多出来的。 */
    private static boolean prop(SiteStructure site, BlockState have) {
        var id = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(have.getBlock());
        return site.props().stream().anyMatch(prop -> prop.id().equals(id));
    }

    /** 不抽签的家什件件都得在；拼上去的那几格盖着的不算。 */
    private static List<String> missing(ServerLevel level, SiteStructure site, HousePiece piece, List<SitePart> parts) {
        List<String> missing = new ArrayList<>();
        for (var prop : site.props()) {
            BlockPos at = piece.toWorld(prop.pos());
            if (prop.chance() < 1 || prop.group().isPresent() || parts.stream().flatMap(part -> part.boxes().stream()).anyMatch(box -> box.isInside(at))) {
                continue;
            }
            BlockState have = level.getBlockState(at);
            if (!net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(have.getBlock()).equals(prop.id())) {
                missing.add(prop.pos().toShortString() + " 没摆上 " + prop.id() + "，是 " + have.getBlock().getDescriptionId());
            }
        }
        return missing;
    }

    /** 压在底下的草皮变成土、没处扎根的花草掉了：原版自己的变化，不算没落对。 */
    private static boolean withers(BlockState want, BlockState have) {
        return want.is(Blocks.GRASS_BLOCK) && have.is(Blocks.DIRT)
                || have.isAir() && (want.getBlock() instanceof net.minecraft.world.level.block.VegetationBlock || want.is(Blocks.HANGING_ROOTS))
                || rusted(want, have);
    }

    /** 沿边掺边的：地面层最外几圈的土石换成了当地的地皮。 */
    private static boolean swapped(SiteStructure site, HousePiece piece, StructureTemplate.StructureBlockInfo info, BlockState have) {
        return site.mixed() && info.pos().getY() == piece.origin().getY() + site.ground() && HousePiece.blended(piece.getBoundingBox(), info.pos())
                && (HousePiece.earth(info.state()) || info.state().is(Blocks.PACKED_MUD)) && HousePiece.earth(have);
    }

    /** 没打蜡的铜在随机刻里往下锈了一级或几级。 */
    private static boolean rusted(BlockState want, BlockState have) {
        for (var next = net.minecraft.world.level.block.WeatheringCopper.getNext(want.getBlock()); next.isPresent();
                next = net.minecraft.world.level.block.WeatheringCopper.getNext(next.get())) {
            if (have.is(next.get())) {
                return true;
            }
        }
        return false;
    }

    /** 灯笼、篝火边上的薄雪在随机刻里化掉了（原版：方块光过 11 就化）。离灯远的雪没了照样算没落对。 */
    private static boolean thawed(ServerLevel level, BlockPos at, BlockState want, BlockState have) {
        return want.is(Blocks.SNOW) && have.isAir() && level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, at) > 11;
    }

    /** 模板把洞穴藤挂在树叶这类挂不住的东西底下，落地后自己掉了。只认这一种，别的东西掉了照样算没落对。 */
    private static boolean unhung(ServerLevel level, BlockPos at, BlockState want, BlockState have) {
        return have.isAir() && want.is(Blocks.CAVE_VINES) && !level.getBlockState(at.above()).isAir() && !want.canSurvive(level, at);
    }

    /** 拼上去的：它那几个盒子里一格不差，盒子写空气的地方没有实心东西。 */
    private static void joined(ServerLevel level, SitePart part, List<String> problems) {
        StructureTemplate template = level.getStructureManager().getOrCreate(part.joined().template());
        List<String> wrong = new ArrayList<>();
        int seen = 0;
        for (var block : net.minecraft.core.registries.BuiltInRegistries.BLOCK) {
            for (StructureTemplate.StructureBlockInfo info : template.filterBlocks(part.origin(), HousePiece.settings(part.rotation()), block)) {
                if (part.boxes().stream().noneMatch(box -> box.isInside(info.pos()))) {
                    continue;
                }
                seen++;
                BlockState have = level.getBlockState(info.pos());
                if (info.state().isAir() ? !have.getCollisionShape(level, info.pos()).isEmpty() : !have.is(block) && !rusted(info.state(), have)) {
                    wrong.add(info.pos().subtract(part.origin()).toShortString() + " 该是 " + block.getDescriptionId() + "，是 " + have.getBlock().getDescriptionId());
                }
            }
        }
        if (seen == 0 || !wrong.isEmpty()) {
            problems.add(part.joined().template().getPath() + " 核了 " + seen + " 格，" + wrong.size() + " 格不对：" + wrong.stream().limit(5).toList());
        }
    }

    /** 模板里地面以上的方块在世界里一格不差（种类），该是空气的也没被树和土占着；藤自己往旁边爬的不算。 */
    private static void same(GameTestHelper test, ServerLevel level, SiteStructure site, HousePiece piece) {
        StructureTemplate template = level.getStructureManager().getOrCreate(site.template());
        List<String> wrong = new ArrayList<>();
        java.util.Set<BlockPos> extra = new java.util.HashSet<>();
        for (int x = 0; x < template.getSize().getX(); x++) {
            for (int y = site.ground() + 1; y < template.getSize().getY(); y++) {
                for (int z = 0; z < template.getSize().getZ(); z++) {
                    BlockPos at = piece.toWorld(new BlockPos(x, y, z));
                    BlockState have = level.getBlockState(at);
                    if (!have.isAir() && !have.is(Blocks.VINE) && !prop(site, have)) {
                        extra.add(at.immutable());
                    }
                }
            }
        }
        for (var block : net.minecraft.core.registries.BuiltInRegistries.BLOCK) {
            for (StructureTemplate.StructureBlockInfo info : template.filterBlocks(piece.origin(), HousePiece.settings(piece.rotation()), block)) {
                if (info.pos().getY() <= piece.origin().getY() + site.ground() || info.state().isAir()) {
                    continue;
                }
                extra.remove(info.pos());
                BlockState have = level.getBlockState(info.pos());
                // 上头压着实心方块的草皮在随机刻里变成土，是原版的事。
                boolean smothered = info.state().is(Blocks.GRASS_BLOCK) && have.is(Blocks.DIRT) && level.getBlockState(info.pos().above()).isSolidRender();
                if (!have.is(block) && !smothered && !rusted(info.state(), have) && !thawed(level, info.pos(), info.state(), have)) {
                    wrong.add(info.pos().toShortString() + " 该是 " + block.getDescriptionId() + "，是 "
                            + level.getBlockState(info.pos()).getBlock().getDescriptionId());
                }
            }
        }
        wrong.addAll(missing(level, site, piece, List.of()));
        test.assertTrue(wrong.isEmpty(), site.settlement() + " 有 " + wrong.size() + " 格不对：" + wrong.stream().limit(6).toList());
        test.assertTrue(extra.isEmpty(), site.settlement() + " 地面以上多出 " + extra.size() + " 格："
                + extra.stream().limit(6).map(at -> at.toShortString() + " " + level.getBlockState(at).getBlock().getDescriptionId()).toList());
    }

    private static WildSettlement registered(GameTestHelper test, StructureStart start) {
        WildSettlement expected = ((WildStructure) start.getStructure()).describe(start.getPieces()).orElseThrow();
        Optional<WildSettlement> stored = WildSettlements.byId(test.getLevel(), expected.id());
        test.assertTrue(stored.isPresent() && stored.get().equals(expected), "没登记或对不上：" + expected.id());
        return expected;
    }

    private static ChunkPos away(GameTestHelper test, int dx, int dz) {
        ChunkPos here = ChunkPos.containing(test.absolutePos(BlockPos.ZERO));
        return new ChunkPos(here.x() + dx, here.z() + dz);
    }

    private static List<ChunkPos> forced(ServerLevel level, BoundingBox box) {
        List<ChunkPos> chunks = ChunkPos.rangeClosed(ChunkPos.containing(new BlockPos(box.minX(), 0, box.minZ())),
                ChunkPos.containing(new BlockPos(box.maxX(), 0, box.maxZ()))).toList();
        for (ChunkPos chunk : chunks) {
            level.setChunkForced(chunk.x(), chunk.z(), true);
            level.getChunk(chunk.x(), chunk.z());
        }
        return chunks;
    }

    private static void place(ServerLevel level, StructureStart start) {
        ChunkGenerator generator = level.getChunkSource().getGenerator();
        for (ChunkPos chunk : forced(level, start.getBoundingBox())) {
            start.placeInChunk(level, level.structureManager(), generator, level.getRandom(),
                    new BoundingBox(chunk.getMinBlockX(), level.getMinY(), chunk.getMinBlockZ(), chunk.getMaxBlockX(),
                            level.getMaxY() + 1, chunk.getMaxBlockZ()), chunk);
        }
    }
}
