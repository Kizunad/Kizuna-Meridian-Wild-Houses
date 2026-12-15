package dev.kizuna.meridian.wildhouses.world;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.kizuna.meridian.wildhouses.WildHousesMod;
import dev.kizuna.meridian.wildhouses.api.WildWorldgen;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.nbt.StreamTagVisitor;
import net.minecraft.nbt.TagType;
import net.minecraft.nbt.visitors.SkipAll;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;
import org.slf4j.Logger;

/**
 * 定点聚落（镇）的候选点在这个存档里还能不能落。老存档更新后才有镇时用：
 * <ol>
 *   <li>每个候选点只在主世界第一次带着这份候选启动时定一次，记进存档（{@code data/meridian_wild_houses/site_ledger.dat}），以后不再改；</li>
 *   <li>候选点的整片占地（起点周围 {@link WildWorldgen.Sites#reach} 区块）外加一圈，只要有一个区块已经生成过（存档里有、
 *       或已在内存里），这个候选点作废——结构起点在区块最早那一步就定了，生成过的区块不会再长出镇，镇压在新旧区块交界会被切半；</li>
 *   <li>新世界开服时什么都没生成，候选点全部能落，和没有这本账一样。</li>
 * </ol>
 * <p>本来的候选点全作废时（跑得远的老玩家），按候选方给的外圈（{@link WildWorldgen.Sites#ring}，同一套打分，有距离上限）
 * 一圈一圈往外找，第一圈里有没生成过的就用那一圈；到上限还没有才没有，日志记一条。
 * 能落的点按种子发布给世界生成线程和铺路推算线程（{@link #published}），两边看到的是同一份。
 */
public final class SiteLedger extends SavedData {
    private static final Logger LOGGER = LogUtils.getLogger();
    /** 占地外再看几圈区块。 */
    static final int MARGIN = 1;

    record Entry(Identifier sites, ChunkPos chunk, boolean open) {
        static final Codec<Entry> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Identifier.CODEC.fieldOf("sites").forGetter(Entry::sites),
                ChunkPos.CODEC.fieldOf("chunk").forGetter(Entry::chunk),
                Codec.BOOL.fieldOf("open").forGetter(Entry::open)
        ).apply(instance, Entry::new));
    }

    static final Codec<SiteLedger> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Entry.CODEC.listOf().fieldOf("decided").forGetter(SiteLedger::entries)
    ).apply(instance, SiteLedger::new));
    static final SavedDataType<SiteLedger> TYPE = new SavedDataType<>(
            Identifier.fromNamespaceAndPath(WildHousesMod.MOD_ID, "site_ledger"), SiteLedger::new, CODEC, null);

    /** 种子 → 候选表 → 能落的点。 */
    private static final Map<Long, Map<Identifier, List<ChunkPos>>> OPEN = new ConcurrentHashMap<>();

    private final Map<Identifier, Map<ChunkPos, Boolean>> decided = new LinkedHashMap<>();

    private SiteLedger() {}

    private SiteLedger(List<Entry> saved) {
        saved.forEach(entry -> decided.computeIfAbsent(entry.sites(), key -> new LinkedHashMap<>()).put(entry.chunk(), entry.open()));
    }

    public static SiteLedger of(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(TYPE);
    }

    private List<Entry> entries() {
        List<Entry> out = new ArrayList<>();
        decided.forEach((sites, chunks) -> chunks.forEach((chunk, open) -> out.add(new Entry(sites, chunk, open))));
        return out;
    }

    /** 定过的候选点：能落为 true，作废为 false；没定过为空。 */
    public java.util.Optional<Boolean> decision(Identifier sites, ChunkPos chunk) {
        return java.util.Optional.ofNullable(decided.getOrDefault(sites, Map.of()).get(chunk));
    }

    /**
     * 主世界载入时（开服、生成出生点之前）调：登记过的每份候选里没定过的候选点现在定、记账，再按种子发布。已定过的不动。
     */
    public static void decide(ServerLevel level) {
        if (level.dimension() != Level.OVERWORLD) {
            return;
        }
        SiteLedger ledger = of(level);
        long seed = level.getSeed();
        Map<Identifier, List<ChunkPos>> open = new ConcurrentHashMap<>();
        WildWorldgen.allSites().forEach((id, sites) -> open.put(id, ledger.open(level, id, sites, seed)));
        OPEN.put(seed, open);
    }

    /**
     * 一份候选在这个存档里能落的点：本来的候选点里没作废的；全作废了，就按 {@link WildWorldgen.Sites#ring} 一圈一圈往外，
     * 取第一圈里没作废的（每个外圈点同样只定一次、记账）。外圈到头（候选方给的距离上限）还没有，就是空——这个存档没有这座，
     * 日志记一条。每一步的结论都记在账上，所以以后开服得到的是同一份。
     */
    List<ChunkPos> open(ServerLevel level, Identifier id, WildWorldgen.Sites sites, long seed) {
        List<ChunkPos> open = new ArrayList<>();
        for (ChunkPos chunk : sites.candidates(seed)) {
            if (decideOne(level, id, chunk, sites.reach())) {
                open.add(chunk);
            }
        }
        for (int ring = 1; open.isEmpty(); ring++) {
            List<ChunkPos> outer = sites.ring(seed, ring);
            if (outer.isEmpty()) {
                LOGGER.warn("定点聚落：{} 的候选点和外扩的 {} 圈全在本存档生成过的地上，这个存档没有这座", id, ring - 1);
                break;
            }
            for (ChunkPos chunk : outer) {
                if (decideOne(level, id, chunk, sites.reach())) {
                    open.add(chunk);
                }
            }
            if (!open.isEmpty()) {
                LOGGER.info("定点聚落：{} 本来的候选点全作废，外扩到第 {} 圈：{}", id, ring, open);
            }
        }
        return List.copyOf(open);
    }

    /** 定一个候选点（已定过的直接返回原结论）。 */
    boolean decideOne(ServerLevel level, Identifier sites, ChunkPos chunk, int reach) {
        var chunks = decided.computeIfAbsent(sites, key -> new LinkedHashMap<>());
        Boolean known = chunks.get(chunk);
        if (known != null) {
            return known;
        }
        java.util.Optional<ChunkPos> seen = generatedAround(level, chunk, reach + MARGIN);
        boolean open = seen.isEmpty();
        chunks.put(chunk, open);
        setDirty();
        if (!open) {
            LOGGER.info("定点聚落：{} 的候选点 {} 作废（占地里的区块 {} 在本存档已经生成过）", sites, chunk, seen.get());
        }
        return open;
    }

    /**
     * 这个种子的世界里一份候选能落的点；没发布过（推算用的虚拟种子、没开过这个种子的服）为空，调用方按本来的候选点算。
     * 生成线程、推算线程上可调。
     */
    public static java.util.Optional<List<ChunkPos>> published(long seed, Identifier sites) {
        return java.util.Optional.ofNullable(OPEN.getOrDefault(seed, Map.of()).get(sites));
    }

    /**
     * 只给测试：替某个种子（多半是推算用的虚拟种子，没有存档）的一份候选直接发布能落的点；传 null 撤掉。
     * 正式流程只走 {@link #decide}。
     */
    public static void openForTest(long seed, Identifier sites, List<ChunkPos> open) {
        Map<Identifier, List<ChunkPos>> bySites = OPEN.computeIfAbsent(seed, key -> new ConcurrentHashMap<>());
        if (open == null) {
            bySites.remove(sites);
        } else {
            bySites.put(sites, List.copyOf(open));
        }
    }

    /** 关服时清掉发布的结论（同一进程里可能再开别的存档，种子可以相同）。 */
    public static void forget() {
        OPEN.clear();
    }

    /** 以 center 为中心 reach 区块内第一个已经生成过的区块（在内存里，或存档里有）。 */
    static java.util.Optional<ChunkPos> generatedAround(ServerLevel level, ChunkPos center, int reach) {
        var source = level.getChunkSource();
        var scanner = source.chunkMap.chunkScanner();
        for (int dx = -reach; dx <= reach; dx++) {
            for (int dz = -reach; dz <= reach; dz++) {
                ChunkPos pos = new ChunkPos(center.x() + dx, center.z() + dz);
                if (source.hasChunk(pos.x(), pos.z())) {
                    return java.util.Optional.of(pos);
                }
                AtomicBoolean found = new AtomicBoolean();
                scanner.scanChunk(pos, new SkipAll() {
                    @Override
                    public StreamTagVisitor.ValueResult visitRootEntry(TagType<?> type) {
                        found.set(true);
                        return StreamTagVisitor.ValueResult.HALT;
                    }
                }).join();
                if (found.get()) {
                    return java.util.Optional.of(pos);
                }
            }
        }
        return java.util.Optional.empty();
    }
}
