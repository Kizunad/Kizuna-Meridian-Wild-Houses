package dev.kizuna.meridian.wildhouses;

import dev.kizuna.meridian.wildhouses.api.WildSettlements;
import dev.kizuna.meridian.wildhouses.world.WildStructure;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.locks.LockSupport;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;

/**
 * 分布统计（不进常规验收）：给 {@code -Dmeridian.wildhouses.survey=种子,种子,…} 才跑，否则直接过。
 * 每个种子用真实主世界噪声建一份生成器（测试世界本身是超平坦），按两个结构集的散布逐个候选区块走原版判定：
 * 先看频率和离村子的避让，再走结构自己的判定。统计出生点 4000 格内各有几座、最近一座多远，以及卡在哪一条。
 * 报告写到运行目录的 {@code wild-houses-survey.txt}。
 */
public final class SettlementSurveyGameTest {
    static final String PROPERTY = "meridian.wildhouses.survey";
    static final int RADIUS = 4000;
    static final List<Identifier> KINDS = List.of(WildSettlements.CHAIJIA_VILLAGE, WildSettlements.YINMA_POST);

    /** 一组最多算这么久，到点按已经算完的候选报数；每隔这么久往日志里报一次进度。 */
    private static final long GROUP_NANOS = 180_000_000_000L;
    private static final long BEAT_NANOS = 60_000_000_000L;

    @GameTest(maxTicks = 100000)
    public void survey(GameTestHelper test) {
        String seeds = System.getProperty(PROPERTY, "");
        if (seeds.isBlank()) {
            test.succeed();
            return;
        }
        List<Long> list = new ArrayList<>();
        for (String seed : seeds.split(",")) {
            list.add(Long.parseLong(seed.trim()));
        }
        StringBuilder report = new StringBuilder("出生点 " + RADIUS + " 格内的分布；距离按方块算，到起点包围盒中心。\n");
        ServerLevel level = test.getLevel();
        // 另开一条线程算，和世界生成一样不占服务端线程；算完一个种子就写一次报告。
        CompletableFuture<Void> work = CompletableFuture.runAsync(() -> {
            for (long seed : list) {
                String part = survey(level, seed);
                report.append(part);
                System.out.println("[wild-houses-survey]\n" + part);
                try {
                    Files.writeString(Path.of("wild-houses-survey.txt"), report.toString());
                } catch (IOException error) {
                    throw new UncheckedIOException(error);
                }
            }
        }, task -> Thread.ofPlatform().daemon().name("wild-houses-survey").start(task));
        test.onEachTick(() -> {
            if (!work.isDone()) {
                // 测试世界的刻不等人，每刻让一让，免得刻数先用完。
                LockSupport.parkNanos(50_000_000L);
            }
        });
        test.succeedWhen(() -> {
            test.assertTrue(work.isDone(), "统计未完");
            work.join();
        });
    }

    static String survey(ServerLevel level, long seed) {
        var access = level.registryAccess();
        var settings = access.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD);
        var parameters = access.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                .getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD);
        ChunkGenerator generator = new NoiseBasedChunkGenerator(MultiNoiseBiomeSource.createFromPreset(parameters), settings);
        RandomState random = RandomState.create(access, NoiseGeneratorSettings.OVERWORLD, seed);
        ChunkGeneratorStructureState state = ChunkGeneratorStructureState.createForNormal(random, seed, generator.getBiomeSource(),
                access.lookupOrThrow(Registries.STRUCTURE_SET));
        BlockPos spawn = random.sampler().findSpawnPosition();
        StringBuilder text = new StringBuilder("种子 " + seed + " 出生点 " + spawn.getX() + "," + spawn.getZ() + "\n");
        for (Identifier kind : KINDS) {
            Holder.Reference<Structure> structure = access.lookupOrThrow(Registries.STRUCTURE).get(kind).orElseThrow();
            StructureSet set = access.lookupOrThrow(Registries.STRUCTURE_SET).getValue(kind);
            RandomSpreadStructurePlacement spread = (RandomSpreadStructurePlacement) set.placement();
            Map<String, Integer> reasons = new TreeMap<>();
            List<Integer> found = new ArrayList<>();
            List<Integer> reliefs = new ArrayList<>();
            int spacing = spread.spacing();
            ChunkPos origin = ChunkPos.containing(spawn);
            int reach = RADIUS / 16 / spacing + 1;
            int fromX = Math.floorDiv(origin.x(), spacing) - reach;
            int fromZ = Math.floorDiv(origin.z(), spacing) - reach;
            for (int regionX = fromX; regionX <= fromX + 2 * reach; regionX++) {
                for (int regionZ = fromZ; regionZ <= fromZ + 2 * reach; regionZ++) {
                    ChunkPos chunk = spread.getPotentialStructureChunk(seed, regionX * spacing, regionZ * spacing);
                    if (distance(spawn, chunk.getMiddleBlockX(), chunk.getMiddleBlockZ()) > RADIUS) {
                        continue;
                    }
                    String reason;
                    if (!spread.applyAdditionalChunkRestrictions(chunk.x(), chunk.z(), seed)) {
                        reason = "frequency";
                    } else if (!spread.isStructureChunk(state, chunk.x(), chunk.z())) {
                        reason = "village_zone";
                    } else {
                        var context = new Structure.GenerationContext(access, generator, generator.getBiomeSource(), random,
                                level.getStructureManager(), seed, chunk, level, structure.value().biomes()::contains);
                        WildStructure.Verdict verdict = ((WildStructure) structure.value()).check(context);
                        reason = verdict.reason();
                        if (verdict.relief() >= 0) {
                            reliefs.add(verdict.relief());
                        }
                        if (verdict.stub().isPresent()) {
                            // 原版在判定后还按起点位置的群系再查一次（同 Structure.isValidBiome）。
                            BlockPos at = verdict.stub().get().position();
                            var biome = generator.getBiomeSource().getNoiseBiome(QuartPos.fromBlock(at.getX()),
                                    QuartPos.fromBlock(at.getY()), QuartPos.fromBlock(at.getZ()), random.sampler());
                            if (!structure.value().biomes().contains(biome)) {
                                reason = "biome_at_stub";
                            } else {
                                found.add((int) Math.round(distance(spawn, at.getX(), at.getZ())));
                            }
                        }
                    }
                    reasons.merge(reason, 1, Integer::sum);
                }
            }
            found.sort(null);
            reliefs.sort(null);
            long within2500 = found.stream().filter(d -> d <= 2500).count();
            text.append("  ").append(kind.getPath()).append("：").append(found.size()).append(" 座，最近 ")
                    .append(found.isEmpty() ? "无" : found.getFirst()).append("，2500 内 ").append(within2500)
                    .append(" 座；距离 ").append(found).append("\n    卡点 ").append(reasons)
                    .append("\n    算到占地的高差 ").append(reliefs).append('\n');
        }
        text.append(sites("wayside", RADIUS / 2, level, access, generator, state, random, seed, spawn));
        text.append(sites("stronghold", RADIUS, level, access, generator, state, random, seed, spawn));
        text.append(sites("secret", RADIUS * 2, level, access, generator, state, random, seed, spawn));
        return text.toString();
    }

    /** 野外地点的一组：一个候选区块按权重抽，抽到的放不下就换下一种（原版结构集的规矩）；数各种各落了几处、一处离最近的另一处多远、判一个候选要多久。 */
    private static String sites(String group, int radius, ServerLevel level, net.minecraft.core.RegistryAccess access, ChunkGenerator generator,
                                  ChunkGeneratorStructureState state, RandomState random, long seed, BlockPos spawn) {
        StructureSet set = access.lookupOrThrow(Registries.STRUCTURE_SET).getValue(WildHousesMod.id(group));
        RandomSpreadStructurePlacement spread = (RandomSpreadStructurePlacement) set.placement();
        Map<String, Integer> kinds = new TreeMap<>();
        Map<String, Integer> reasons = new TreeMap<>();
        List<BlockPos> found = new ArrayList<>();
        Map<String, long[]> spent = new TreeMap<>();
        int candidates = 0;
        long began = System.nanoTime();
        long beat = began;
        ChunkPos origin = ChunkPos.containing(spawn);
        int reach = radius / 16 / spread.spacing() + 1;
        var pick = net.minecraft.util.RandomSource.create(seed);
        // 从出生点往外一圈圈算，到点停下时算完的仍是一整片。
        List<int[]> order = new ArrayList<>();
        for (int i = -reach; i <= reach; i++) {
            for (int k = -reach; k <= reach; k++) {
                order.add(new int[] {i, k});
            }
        }
        order.sort(java.util.Comparator.comparingInt(cell -> Math.max(Math.abs(cell[0]), Math.abs(cell[1]))));
        boolean cut = false;
        for (int[] cell : order) {
            {
                int i = cell[0];
                int k = cell[1];
                if (System.nanoTime() - began > GROUP_NANOS) {
                    cut = true;
                    break;
                }
                if (System.nanoTime() - beat > BEAT_NANOS) {
                    beat = System.nanoTime();
                    System.out.println("[wild-houses-survey] 种子 " + seed + " " + group + " 算了 " + candidates + " 个候选，落了 " + found.size() + " 处");
                }
                ChunkPos chunk = spread.getPotentialStructureChunk(seed, origin.x() + i * spread.spacing(), origin.z() + k * spread.spacing());
                if (distance(spawn, chunk.getMiddleBlockX(), chunk.getMiddleBlockZ()) > radius || !spread.isStructureChunk(state, chunk.x(), chunk.z())) {
                    continue;
                }
                candidates++;
                List<StructureSet.StructureSelectionEntry> left = new ArrayList<>(set.structures());
                while (!left.isEmpty()) {
                    int roll = pick.nextInt(left.stream().mapToInt(StructureSet.StructureSelectionEntry::weight).sum());
                    int index = 0;
                    while (roll >= left.get(index).weight()) {
                        roll -= left.get(index++).weight();
                    }
                    Structure structure = left.remove(index).structure().value();
                    var context = new Structure.GenerationContext(access, generator, generator.getBiomeSource(), random,
                            level.getStructureManager(), seed, chunk, level, structure.biomes()::contains);
                    long checked = System.nanoTime();
                    WildStructure.Verdict verdict = ((WildStructure) structure).check(context);
                    long[] cost = spent.computeIfAbsent(((dev.kizuna.meridian.wildhouses.world.SiteStructure) structure).embed().getSerializedName(), key -> new long[2]);
                    cost[0] += System.nanoTime() - checked;
                    cost[1]++;
                    String name = access.lookupOrThrow(Registries.STRUCTURE).getKey(structure).getPath();
                    reasons.merge((((dev.kizuna.meridian.wildhouses.world.SiteStructure) structure).embed().getSerializedName() + "_") + verdict.reason(), 1, Integer::sum);
                    if (verdict.stub().isPresent()) {
                        BlockPos at = verdict.stub().get().position();
                        if (context.validBiome().test(generator.getBiomeSource().getNoiseBiome(QuartPos.fromBlock(at.getX()),
                                QuartPos.fromBlock(at.getY()), QuartPos.fromBlock(at.getZ()), random.sampler()))) {
                            kinds.merge(name, 1, Integer::sum);
                            found.add(at);
                            break;
                        }
                    }
                }
            }
        }
        List<Integer> gaps = new ArrayList<>();
        for (BlockPos one : found) {
            found.stream().filter(other -> other != one).mapToInt(other -> (int) distance(one, other.getX(), other.getZ())).min()
                    .ifPresent(gaps::add);
        }
        gaps.sort(null);
        long millis = (System.nanoTime() - began) / 1_000_000;
        StringBuilder costs = new StringBuilder();
        spent.forEach((embed, cost) -> costs.append(' ').append(embed).append(' ').append(cost[1]).append(" 次共 ").append(cost[0] / 1_000_000).append(" ms"));
        return "  " + group + "：" + radius + " 格内" + (cut ? "（到点停了，只算了靠里的）" : "") + " " + candidates + " 个候选落了 " + found.size() + " 处 " + kinds + "\n    到最近另一处的距离，中位 "
                + (gaps.isEmpty() ? "无" : gaps.get(gaps.size() / 2)) + "；逐类卡点 " + reasons + "；平均一个候选 " + millis / Math.max(1, candidates) + " ms；分类用时" + costs + "\n";
    }

    static double distance(BlockPos spawn, int x, int z) {
        double dx = x - spawn.getX();
        double dz = z - spawn.getZ();
        return Math.sqrt(dx * dx + dz * dz);
    }
}
