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

    @GameTest(maxTicks = 20000)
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
        int[] next = {0};
        // 一刻统计一个种子，免得一刻卡太久。
        test.onEachTick(() -> {
            if (next[0] < list.size()) {
                report.append(survey(test.getLevel(), list.get(next[0]++)));
                if (next[0] == list.size()) {
                    try {
                        Files.writeString(Path.of("wild-houses-survey.txt"), report.toString());
                    } catch (IOException error) {
                        throw new UncheckedIOException(error);
                    }
                    System.out.println("[wild-houses-survey]\n" + report);
                }
            }
        });
        test.succeedWhen(() -> test.assertTrue(next[0] == list.size(), "统计未完"));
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
        return text.toString();
    }

    static double distance(BlockPos spawn, int x, int z) {
        double dx = x - spawn.getX();
        double dz = z - spawn.getZ();
        return Math.sqrt(dx * dx + dz * dz);
    }
}
