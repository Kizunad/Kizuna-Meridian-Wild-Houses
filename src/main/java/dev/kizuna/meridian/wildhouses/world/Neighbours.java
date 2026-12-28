package dev.kizuna.meridian.wildhouses.world;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.kizuna.meridian.wildhouses.api.SettlementSource;
import dev.kizuna.meridian.wildhouses.api.SitePlacement;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;

/**
 * 起点阶段看邻居：别的结构这时多半还没生成，只能按各结构集的散布规律推算它们的候选起点，再核对频率和那里的群系。
 * 推算偏保守（不看对方自己的地形条件），宁可少放一座，也不压到别的结构上。
 */
public final class Neighbours {
    /** 这些阶段的结构在地下或不占地表，不算邻居。 */
    private static final Set<GenerationStep.Decoration> BELOW = EnumSet.of(GenerationStep.Decoration.RAW_GENERATION,
            GenerationStep.Decoration.UNDERGROUND_STRUCTURES, GenerationStep.Decoration.STRONGHOLDS,
            GenerationStep.Decoration.UNDERGROUND_ORES, GenerationStep.Decoration.UNDERGROUND_DECORATION,
            GenerationStep.Decoration.FLUID_SPRINGS);
    private static final ResourceKey<StructureSet> VILLAGES = ResourceKey.create(Registries.STRUCTURE_SET,
            Identifier.withDefaultNamespace("villages"));

    /**
     * 别的仓追加的避让：这些结构集按各自的半径（区块）算，不用统一的 radius。比如镇比地表结构大得多，
     * 柴家村、驿站要离它的候选起点远一些。只在模组初始化时追加。
     */
    private static final Map<ResourceKey<StructureSet>, Integer> EXTRA = new java.util.concurrent.ConcurrentHashMap<>();

    /** 单方面让着别的聚落的结构集：别的聚落看不见它。只在模组初始化时追加。 */
    private static final Set<ResourceKey<StructureSet>> GIVING_WAY = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private Neighbours() {}

    /** 追加一个结构集的避让半径（区块），取已登记值和新值中较大的。 */
    public static void keepClear(ResourceKey<StructureSet> set, int chunks) {
        EXTRA.merge(set, chunks, Math::max);
    }

    /** 这个结构集让着别的聚落，别的聚落不为它挪位置。 */
    public static void giveWay(ResourceKey<StructureSet> set) {
        GIVING_WAY.add(set);
    }

    /**
     * 驿站最好落在两座村子之间的路上：离两座村子都至少 minVillageDistance 个区块，两村相距不超过 maxLength，
     * 驿站到两村连线的距离不超过 maxOffset，且落在两村之间（不在延长线上）。单位都是区块。
     * 不在路上的候选点按 offRouteChance 的几率照样放，免得驿站稀少到一张图上难得见到一座。
     */
    record Route(int maxOffset, int maxLength, int minVillageDistance, float offRouteChance) {
        static final Codec<Route> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.intRange(0, 64).fieldOf("max_offset_chunks").forGetter(Route::maxOffset),
                Codec.intRange(1, 128).fieldOf("max_length_chunks").forGetter(Route::maxLength),
                Codec.intRange(0, 64).fieldOf("min_village_distance_chunks").forGetter(Route::minVillageDistance),
                Codec.floatRange(0, 1).optionalFieldOf("off_route_chance", 0f).forGetter(Route::offRouteChance)
        ).apply(instance, Route::new));
    }

    /**
     * 区块中心的地表群系是否在本结构的群系表里。原版在起点算出后才查群系，这里先查一遍，
     * 省掉群系不对的区块上整套地形取样；判定和原版对生成位置的那次检查用同一个谓词。
     */
    public static boolean biomeAtCenter(Structure.GenerationContext context) {
        return context.validBiome().test(GeneratorTerrain.of(context).biome(context.chunkPos()));
    }

    /** 往外 reach 格以内粗看一遍，有没有一处群系合适：都不合适就不用细找地方。 */
    static boolean biomeAround(Structure.GenerationContext context, int reach) {
        return GeneratorTerrain.of(context).biomes(reach).stream().anyMatch(context.validBiome());
    }

    /**
     * radius 个区块内没有别的地表结构的候选起点，villageRadius 个区块内没有村庄的候选起点。self 所在的结构集也算（同种聚落彼此也不挨着）。
     * 村庄单列半径：原版村庄从起点往外最远约五个区块，比别的地表结构大得多。只认群系长得出村庄的候选点，
     * 不像原版 exclusion_zone 那样连海上、山上的空候选也一并避开（那样会白白丢掉四分之一的位置）。
     */
    public static boolean clear(Structure.GenerationContext context, Structure self, int radius, int villageRadius) {
        Registry<StructureSet> sets = context.registryAccess().lookupOrThrow(Registries.STRUCTURE_SET);
        // 同一组野外地点、同样的半径，答案一样：一个候选区块上几十种挨个试，只推算一遍。
        Object asker = site(self)
                ? sets.stream().filter(set -> contains(set, self)).findFirst().<Object>map(set -> set).orElse(self) : self;
        return GeneratorTerrain.of(context).once(new Asked(asker, radius, villageRadius), () -> clear(context, sets, self, radius, villageRadius));
    }

    private record Asked(Object asker, int radius, int villageRadius) {
        @Override
        public boolean equals(Object other) {
            return other instanceof Asked asked && asked.asker == asker && asked.radius == radius && asked.villageRadius == villageRadius;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(asker) * 31 * 31 + radius * 31 + villageRadius;
        }
    }

    private static boolean clear(Structure.GenerationContext context, Registry<StructureSet> sets, Structure self, int radius, int villageRadius) {
        ChunkPos here = context.chunkPos();
        // 自己是让着别人的那种时，离各家聚落要够自己登记的半径：聚落那边不看它，这段距离只有它自己留。
        int ownReach = GIVING_WAY.stream().filter(key -> sets.getValue(key) != null && contains(sets.getValue(key), self))
                .mapToInt(key -> EXTRA.getOrDefault(key, 0)).max().orElse(-1);
        for (Map.Entry<ResourceKey<StructureSet>, StructureSet> entry : sets.entrySet()) {
            StructureSet set = entry.getValue();
            // 老存档里村子和驿站的位置早已推算出来、路也按它们规划了，后添的聚落不能把它们挤走。
            if (ownReach < 0 && !site(self) && GIVING_WAY.contains(entry.getKey())) {
                continue;
            }
            // 野外地点让着聚落，聚落不让它：添一批小景不能挪动村子、驿站和镇的位置（路网也按那些位置推算）。
            if (!onSurface(set) || !site(self) && sitesOnly(set)) {
                continue;
            }
            // 大件稀少又占地宽，几十个区块里总有小景的候选点，挨个让就哪儿都放不下：小地点让大件（keepClear），大件不让它们。
            if (self instanceof GrandStructure && sitesOnly(set) && !contains(set, self)) {
                continue;
            }
            int reach = entry.getKey().equals(VILLAGES) ? villageRadius : Math.max(radius, EXTRA.getOrDefault(entry.getKey(), 0));
            if (settlements(set)) {
                reach = Math.max(reach, ownReach);
            }
            if (reach <= 0) {
                continue;
            }
            List<ChunkPos> starts;
            if (set.placement() instanceof RandomSpreadStructurePlacement spread) {
                starts = candidates(context, spread, here, reach);
            } else if (set.placement() instanceof SitePlacement sites) {
                // 老存档里作废的不算，外扩出去的要算。
                starts = sites.open(context.seed());
            } else {
                continue;
            }
            for (ChunkPos start : starts) {
                if (start.equals(here) && contains(set, self)) {
                    continue;
                }
                if (chebyshev(start, here) <= reach && biomeFits(context, set, start)) {
                    return false;
                }
            }
        }
        return true;
    }

    /** 按 route 判断本区块是否在两座村子之间的路上。没有原版村庄结构集（被数据包删掉）时视为不在路上。 */
    static boolean onVillageRoute(Structure.GenerationContext context, Route route) {
        Registry<StructureSet> sets = context.registryAccess().lookupOrThrow(Registries.STRUCTURE_SET);
        StructureSet villages = sets.getValue(VILLAGES);
        if (villages == null || !(villages.placement() instanceof RandomSpreadStructurePlacement spread)) {
            return false;
        }
        ChunkPos here = context.chunkPos();
        List<ChunkPos> found = new ArrayList<>();
        for (ChunkPos start : candidates(context, spread, here, route.maxLength())) {
            if (chebyshev(start, here) <= route.maxLength() && biomeFits(context, villages, start)) {
                found.add(start);
            }
        }
        for (int a = 0; a < found.size(); a++) {
            for (int b = a + 1; b < found.size(); b++) {
                if (between(here, found.get(a), found.get(b), route)) {
                    return true;
                }
            }
        }
        return false;
    }

    static boolean between(ChunkPos here, ChunkPos a, ChunkPos b, Route route) {
        double abX = b.x() - a.x();
        double abZ = b.z() - a.z();
        double length = Math.sqrt(abX * abX + abZ * abZ);
        if (length == 0 || length > route.maxLength()) {
            return false;
        }
        if (distance(here, a) < route.minVillageDistance() || distance(here, b) < route.minVillageDistance()) {
            return false;
        }
        double t = ((here.x() - a.x()) * abX + (here.z() - a.z()) * abZ) / (length * length);
        if (t <= 0 || t >= 1) {
            return false;
        }
        double offX = a.x() + t * abX - here.x();
        double offZ = a.z() + t * abZ - here.z();
        return Math.sqrt(offX * offX + offZ * offZ) <= route.maxOffset();
    }

    /** 覆盖 here 周围 radius 区块的各散布格里，通过了频率筛的候选起点。 */
    private static List<ChunkPos> candidates(Structure.GenerationContext context, RandomSpreadStructurePlacement spread,
                                             ChunkPos here, int radius) {
        List<ChunkPos> result = new ArrayList<>();
        int spacing = spread.spacing();
        int fromX = Math.floorDiv(here.x() - radius, spacing);
        int toX = Math.floorDiv(here.x() + radius, spacing);
        int fromZ = Math.floorDiv(here.z() - radius, spacing);
        int toZ = Math.floorDiv(here.z() + radius, spacing);
        for (int regionX = fromX; regionX <= toX; regionX++) {
            for (int regionZ = fromZ; regionZ <= toZ; regionZ++) {
                ChunkPos start = spread.getPotentialStructureChunk(context.seed(), regionX * spacing, regionZ * spacing);
                if (spread.applyAdditionalChunkRestrictions(start.x(), start.z(), context.seed())) {
                    result.add(start);
                }
            }
        }
        return result;
    }

    private static boolean onSurface(StructureSet set) {
        return set.structures().stream().anyMatch(entry -> !BELOW.contains(entry.structure().value().step()));
    }

    private static boolean sitesOnly(StructureSet set) {
        return set.structures().stream().allMatch(entry -> site(entry.structure().value()));
    }

    /** 有人住的那类：柴家村、驿站、镇、庄子，不含野外地点。 */
    private static boolean settlements(StructureSet set) {
        return !sitesOnly(set) && set.structures().stream().anyMatch(entry -> entry.structure().value() instanceof SettlementSource);
    }

    /** 野外地点，含切成几块的大件。 */
    private static boolean site(Structure structure) {
        return structure instanceof SiteStructure || structure instanceof GrandStructure;
    }

    private static boolean contains(StructureSet set, Structure structure) {
        return set.structures().stream().anyMatch(entry -> entry.structure().value() == structure);
    }

    /** 候选起点那里的地表群系能长出集里任一种结构。 */
    private static boolean biomeFits(Structure.GenerationContext context, StructureSet set, ChunkPos start) {
        Holder<Biome> biome = GeneratorTerrain.of(context).biome(start);
        return set.structures().stream().anyMatch(entry -> entry.structure().value().biomes().contains(biome));
    }

    private static int chebyshev(ChunkPos a, ChunkPos b) {
        return Math.max(Math.abs(a.x() - b.x()), Math.abs(a.z() - b.z()));
    }

    private static double distance(ChunkPos a, ChunkPos b) {
        double dx = a.x() - b.x();
        double dz = a.z() - b.z();
        return Math.sqrt(dx * dx + dz * dz);
    }
}
