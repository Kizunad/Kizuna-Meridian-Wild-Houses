package dev.kizuna.meridian.wildhouses;

import dev.kizuna.meridian.wildhouses.api.WildSettlements;
import dev.kizuna.meridian.wildhouses.world.HamletStructure;
import dev.kizuna.meridian.wildhouses.world.HousePiece;
import dev.kizuna.meridian.wildhouses.world.PlacementClock;
import dev.kizuna.meridian.wildhouses.world.SettlementGroundwork;
import dev.kizuna.meridian.wildhouses.world.StationStructure;
import dev.kizuna.meridian.wildhouses.world.WildStructure;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

/**
 * 摸底（任务 BUILDGEN）：给 {@code -Dmeridian.wildhouses.buildgen=种子,…} 才跑。每个种子建一个真实主世界，
 * 按原版散布的候选逐个同步生成出来（每种聚落至少五处），记落地（悬空、埋门窗、半截树、压水、边缘落差）和生成耗时，
 * 再逐处飞过去拍一张斜俯视图。报告 {@code buildgen-<标签>.tsv} 写在运行目录。
 */
public final class BuildgenSurvey implements FabricClientGameTest {
    /** 等整地做完最多这么多刻。 */
    private static final int GROUNDWORK_TIMEOUT = 2400;
    static final String PROPERTY = "meridian.wildhouses.buildgen";
    private static final String LABEL = "meridian.wildhouses.buildgen.label";
    private static final int WANT = 6;
    private static final int[] RADII = {4000, 6000, 9000};
    private static final int SETTLE = 40;
    private static final int CHUNK_TIMEOUT = 400;

    private record Candidate(Identifier kind, ChunkPos chunk, int distance, double checkMillis) {}

    @Override
    public void runTest(ClientGameTestContext context) {
        String seeds = System.getProperty(PROPERTY, "");
        if (seeds.isBlank()) {
            return;
        }
        String label = System.getProperty(LABEL, "run");
        StringBuilder report = new StringBuilder("种子\t种类\t序号\t首件原点和屋数\t" + SiteAudit.Report.header()
                + "\t起点判定ms\t地基ms\t落模板ms\t土路ms\t区块数\t最慢一块ms\t同步生成总ms\t整地做完\t整地刻\t整地最慢一刻墙钟ms\t整地最慢一刻CPUms\t整地总ms\n");
        for (String seed : seeds.split(",")) {
            long value = Long.parseLong(seed.trim());
            try (var world = context.worldBuilder().setUseConsistentSettings(false)
                    .adjustSettings(settings -> settings.setSeed(Long.toString(value))).create()) {
                world.getConnection().waitForChunksRender();
                prepare(context, world);
                for (Identifier kind : List.of(WildSettlements.CHAIJIA_VILLAGE, WildSettlements.YINMA_POST)) {
                    survey(context, world, value, kind, report);
                }
            }
        }
        save(report, true);
    }

    /** 数据先落盘：拍照再出岔子，表也在。 */
    private static void save(StringBuilder report, boolean done) {
        try {
            Files.writeString(Path.of("buildgen-" + System.getProperty("meridian.wildhouses.buildgen.label", "run") + ".tsv"),
                    report.toString());
            if (done) {
                Files.writeString(Path.of("../clienttest-results.txt"), "success=true\n");
            }
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    private static void prepare(ClientGameTestContext context, TestSingleplayerContext world) {
        var host = world.getServer();
        host.runCommand("gamerule spawn_monsters false");
        host.runCommand("time set noon");
        host.runCommand("weather clear");
        host.runCommand("gamemode spectator @a");
        context.runOnClient(client -> {
            client.gui.setScreen(null);
            if (!client.gui.hud.isHidden()) {
                client.gui.hud.toggle();
            }
        });
    }

    private static void survey(ClientGameTestContext context, TestSingleplayerContext world, long seed, Identifier kind,
                               StringBuilder report) {
        var host = world.getServer();
        List<Candidate> found = host.computeOnServer(server -> candidates(server.overworld(), kind));
        for (int index = 0; index < found.size(); index++) {
            Candidate candidate = found.get(index);
            int number = index;
            // 一处一处生成：一次同步生成一整座，记耗时账。
            String row = host.computeOnServer(server -> {
                SettlementGroundwork.resetStats();
                return generate(server.overworld(), candidate);
            });
            // 整地（清整树、出口平地、边上接坡）在聚落区块都载入后按时间限分刻做。没有玩家在旁边，区块一两刻就卸载，
            // 所以先按住这一片再等，等到真记了「做完」才审（12-11 那趟没按住，整到一半就审了）。
            host.computeOnServer(server -> hold(server.overworld(), candidate, true));
            int waited = 0;
            while (waited++ < GROUNDWORK_TIMEOUT && !host.computeOnServer(server -> settled(server.overworld(), candidate))) {
                context.waitTick();
            }
            boolean done = host.computeOnServer(server -> settled(server.overworld(), candidate));
            row += host.computeOnServer(server -> {
                var stats = SettlementGroundwork.stats();
                return String.format("\t%s\t%d\t%.2f\t%.2f\t%.1f", done ? "是" : "否", stats.ticks(), stats.worstMillis(),
                        stats.worstCpuMillis(), stats.totalMillis());
            });
            Audited audited = host.computeOnServer(server -> audit(server.overworld(), candidate));
            System.out.println("BUILDGEN-DETAIL " + seed + " " + kind.getPath() + " " + number + "（整地做完：" + done + "）：" + audited.detail());
            report.append(seed + "\t" + kind.getPath() + "\t" + number + "\t" + audited.head() + "\t" + audited.row() + "\t" + row + "\n");
            if (audited.box() != null) {
                shoot(context, world, seed + "-" + kind.getPath() + "-" + number, audited.box());
            }
            host.computeOnServer(server -> hold(server.overworld(), candidate, false));
            save(report, false);
        }
    }

    /** 一座审完的聚落：首件原点和屋数、审计行、查原因的明细、占地框（没生成出来时为空）。 */
    private record Audited(String head, String row, String detail, BoundingBox box) {}

    private static int reach(Candidate candidate) {
        return candidate.kind().equals(WildSettlements.YINMA_POST) ? 8 : 5;
    }

    /** 按住或放开候选四周的区块。 */
    private static boolean hold(ServerLevel level, Candidate candidate, boolean forced) {
        int reach = reach(candidate);
        for (int dx = -reach; dx <= reach; dx++) {
            for (int dz = -reach; dz <= reach; dz++) {
                level.setChunkForced(candidate.chunk().x() + dx, candidate.chunk().z() + dz, forced);
            }
        }
        return forced;
    }

    /** 候选这座聚落登记了、整地也记了做完。 */
    private static boolean settled(ServerLevel level, Candidate candidate) {
        BoundingBox box = box(start(level, candidate));
        if (box == null) {
            return true;
        }
        for (var settlement : WildSettlements.all(level)) {
            if (settlement.kind().equals(candidate.kind()) && settlement.bounds().intersects(box)) {
                return SettlementGroundwork.done(level, settlement.id());
            }
        }
        return false;
    }

    /** 候选区块里这一种聚落的起点；旁边别的聚落不算。 */
    private static StructureStart start(ServerLevel level, Candidate candidate) {
        var structure = level.registryAccess().lookupOrThrow(Registries.STRUCTURE).getValue(candidate.kind());
        var start = level.getChunk(candidate.chunk().x(), candidate.chunk().z()).getAllStarts().get(structure);
        return start != null && start.isValid() ? start : null;
    }

    /** 各屋占地合起来的框。 */
    private static BoundingBox box(StructureStart start) {
        if (start == null) {
            return null;
        }
        return BoundingBox.encapsulatingBoxes(start.getPieces().stream().filter(HousePiece.class::isInstance)
                .map(StructurePiece::getBoundingBox).toList()).orElse(null);
    }

    /** 原版散布的候选区块里，按和 {@code check} 同一套判定能放下的，按离出生点从近到远取 WANT 个。 */
    private static List<Candidate> candidates(ServerLevel level, Identifier kind) {
        var access = level.registryAccess();
        long seed = level.getSeed();
        var chunkSource = level.getChunkSource();
        var generator = chunkSource.getGenerator();
        var state = chunkSource.getGeneratorState();
        var random = chunkSource.randomState();
        BlockPos spawn = level.getRespawnData().globalPos().pos();
        Holder.Reference<Structure> structure = access.lookupOrThrow(Registries.STRUCTURE).get(kind).orElseThrow();
        var set = access.lookupOrThrow(Registries.STRUCTURE_SET).getValue(kind);
        var spread = (RandomSpreadStructurePlacement) set.placement();
        List<Candidate> found = new ArrayList<>();
        for (int radius : RADII) {
            found.clear();
            int spacing = spread.spacing();
            ChunkPos origin = ChunkPos.containing(spawn);
            int reach = radius / 16 / spacing + 1;
            int fromX = Math.floorDiv(origin.x(), spacing) - reach;
            int fromZ = Math.floorDiv(origin.z(), spacing) - reach;
            for (int regionX = fromX; regionX <= fromX + 2 * reach; regionX++) {
                for (int regionZ = fromZ; regionZ <= fromZ + 2 * reach; regionZ++) {
                    ChunkPos chunk = spread.getPotentialStructureChunk(seed, regionX * spacing, regionZ * spacing);
                    double distance = Math.hypot(chunk.getMiddleBlockX() - spawn.getX(), chunk.getMiddleBlockZ() - spawn.getZ());
                    if (distance > radius || !spread.applyAdditionalChunkRestrictions(chunk.x(), chunk.z(), seed)
                            || !spread.isStructureChunk(state, chunk.x(), chunk.z())) {
                        continue;
                    }
                    var context = new Structure.GenerationContext(access, generator, generator.getBiomeSource(), random,
                            level.getStructureManager(), seed, chunk, level, structure.value().biomes()::contains);
                    long began = System.nanoTime();
                    var verdict = ((WildStructure) structure.value()).check(context);
                    double millis = (System.nanoTime() - began) / 1e6;
                    if (verdict.stub().isPresent()) {
                        BlockPos at = verdict.stub().get().position();
                        var biome = generator.getBiomeSource().getNoiseBiome(QuartPos.fromBlock(at.getX()),
                                QuartPos.fromBlock(at.getY()), QuartPos.fromBlock(at.getZ()), random.sampler());
                        if (structure.value().biomes().contains(biome)) {
                            found.add(new Candidate(kind, chunk, (int) distance, millis));
                        }
                    }
                }
            }
            if (found.size() >= WANT) {
                break;
            }
        }
        found.sort(Comparator.comparingInt(Candidate::distance));
        return found.subList(0, Math.min(WANT, found.size()));
    }

    /** 同步把一处聚落及四周的区块生成到 FULL，返回耗时那几列。 */
    private static String generate(ServerLevel level, Candidate candidate) {
        PlacementClock.reset();
        int reach = reach(candidate);
        long began = System.nanoTime();
        for (int dx = -reach; dx <= reach; dx++) {
            for (int dz = -reach; dz <= reach; dz++) {
                level.getChunk(candidate.chunk().x() + dx, candidate.chunk().z() + dz);
            }
        }
        long wall = System.nanoTime() - began;
        Map<String, PlacementClock.Entry> clock = PlacementClock.snapshot();
        long chunks = 0;
        long slowest = 0;
        double foundation = 0;
        double template = 0;
        double path = 0;
        for (var entry : clock.entrySet()) {
            String key = entry.getKey();
            var value = entry.getValue();
            slowest = Math.max(slowest, value.slowest());
            if (key.endsWith(".foundation")) {
                foundation += value.nanos() / 1e6;
            } else if (key.endsWith(".template")) {
                template += value.nanos() / 1e6;
                chunks += value.chunks();
            } else if (key.equals("path")) {
                path += value.nanos() / 1e6;
            }
        }
        return String.format("%.1f\t%.1f\t%.1f\t%.1f\t%d\t%.1f\t%.0f", candidate.checkMillis(), foundation, template, path, chunks, slowest / 1e6,
                wall / 1e6);
    }

    /** 审计读已落好的世界，只看这座聚落自己的屋。 */
    private static Audited audit(ServerLevel level, Candidate candidate) {
        var start = start(level, candidate);
        BoundingBox box = box(start);
        if (box == null) {
            return new Audited("0 0", "（没生成）" + "\t".repeat(9), "", null);
        }
        List<SiteAudit.Building> parts = new ArrayList<>();
        BlockPos first = null;
        for (var piece : start.getPieces()) {
            if (piece instanceof HousePiece house) {
                first = first == null ? house.origin() : first;
                List<Map.Entry<BlockPos, net.minecraft.world.level.block.state.BlockState>> cells = new ArrayList<>();
                addCells(level, templateOf(start.getStructure(), house), house, cells);
                parts.add(SiteAudit.Building.of(cells, 0, new BlockPos(0, house.origin().getY(), 0)));
            }
        }
        var report = SiteAudit.audit(level, SiteAudit.Building.merge(parts));
        return new Audited(first.toShortString().replace(" ", "") + " " + parts.size(), report.row(), report.detail(), box);
    }

    private static Identifier templateOf(Structure structure, HousePiece house) {
        if (structure instanceof StationStructure station) {
            return station.template();
        }
        var hamlet = (HamletStructure) structure;
        return hamlet.houses().stream().filter(spec -> spec.id().equals(house.house())).findFirst().orElseThrow().template();
    }

    @SuppressWarnings("unchecked")
    private static void addCells(ServerLevel level, Identifier id, HousePiece house,
                                 List<Map.Entry<BlockPos, net.minecraft.world.level.block.state.BlockState>> out) {
        try {
            StructureTemplate template = level.getStructureManager().get(id).orElseThrow();
            var field = StructureTemplate.class.getDeclaredField("palettes");
            field.setAccessible(true);
            Object palette = ((List<?>) field.get(template)).getFirst();
            Method blocks = palette.getClass().getDeclaredMethod("blocks");
            blocks.setAccessible(true);
            for (var info : (List<StructureTemplate.StructureBlockInfo>) blocks.invoke(palette)) {
                BlockPos at = StructureTemplate.transform(info.pos(), Mirror.NONE, house.rotation(), BlockPos.ZERO)
                        .offset(house.origin());
                out.add(Map.entry(at, info.state().rotate(house.rotation())));
            }
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException(error);
        }
    }

    /** 从东南上方斜看整座聚落：离中心的远近按占地大小定，近到看得清地基和树，雾也罩不住。 */
    private static void shoot(ClientGameTestContext context, TestSingleplayerContext world, String name, BoundingBox box) {
        BlockPos subject = new BlockPos(box.getCenter().getX(), box.minY() + 2, box.getCenter().getZ());
        int span = Math.max(22, Math.max(box.getXSpan(), box.getZSpan()));
        // 驿站正屋 103 格宽，照比例退会退到一百二十多格外，客户端视距只有 5 块，拍出来只剩天边一个小点（12-12 补拍）。
        // 宽的改从更高处俯看，退的远近封顶 64 格。
        int reach = Math.min(span, 64);
        BlockPos high = span > 48 ? subject.offset(reach * 3 / 10, reach * 9 / 10, reach * 5 / 10)
                : subject.offset(span / 2, span * 7 / 10, span * 9 / 10);
        double dx = subject.getX() - high.getX();
        double dz = subject.getZ() - high.getZ();
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        // 眼睛比脚高一格半多。
        float pitch = (float) Math.toDegrees(Math.atan2(high.getY() + 1.6 - subject.getY(), Math.hypot(dx, dz)));
        world.getServer().runCommand(String.format(java.util.Locale.ROOT, "tp @a %d %d %d %.1f %.1f", high.getX(), high.getY(), high.getZ(), yaw, pitch));
        try {
            context.waitFor(client -> client.level != null
                    && client.level.getChunkSource().hasChunk(high.getX() >> 4, high.getZ() >> 4)
                    && client.level.getChunkSource().hasChunk(subject.getX() >> 4, subject.getZ() >> 4), CHUNK_TIMEOUT);
        } catch (AssertionError timeout) {
            System.out.println("buildgen：" + name + " 的区块没到客户端，跳过截图");
            return;
        }
        // 占地远角可能在视距（5 块）外，等不到就不等，近处这一半照样拍（12-12 驿站 18 处全因远角没到跳过）。
        try {
            context.waitFor(client -> client.level.getChunkSource().hasChunk(box.minX() >> 4, box.minZ() >> 4)
                    && client.level.getChunkSource().hasChunk(box.maxX() >> 4, box.maxZ() >> 4), SETTLE * 2);
        } catch (AssertionError far) {
            System.out.println("buildgen：" + name + " 占地远角的区块没到客户端，只拍近处");
        }
        context.waitTicks(SETTLE);
        world.getConnection().waitForChunksRender();
        context.takeScreenshot(name);
    }
}
