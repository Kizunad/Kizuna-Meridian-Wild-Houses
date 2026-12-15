package dev.kizuna.meridian.wildhouses.api;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.kizuna.meridian.wildhouses.WildHousesMod;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacementType;

/**
 * 结构集的「定点」散布（类型 {@code meridian_wild_houses:sites}）：候选起点区块不按格子撒，而是问登记过的
 * {@link WildWorldgen.Sites}，用于每个世界只有固定一两座的聚落（镇）。结构自己在 {@code findGenerationPoint}
 * 里决定候选点上放不放。柴家村、驿站避让它（{@link WildWorldgen#keepClear}）、铺路推算它，都按同一份候选点。
 * <p>
 * 原版 {@code /locate structure} 只认格子散布和同心环，找不到这类结构。
 * <pre>{@code "placement": {"type": "meridian_wild_houses:sites", "sites": "meridian_town:border_town"}}</pre>
 */
public final class SitePlacement extends StructurePlacement {
    public static final MapCodec<SitePlacement> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            Identifier.CODEC.fieldOf("sites").forGetter(SitePlacement::sites)
    ).apply(instance, SitePlacement::new));
    public static final StructurePlacementType<SitePlacement> TYPE = () -> CODEC;

    private final Identifier sites;

    public SitePlacement(Identifier sites) {
        super(Vec3i.ZERO, FrequencyReductionMethod.DEFAULT, 1f, 0, Optional.empty());
        this.sites = sites;
    }

    public Identifier sites() {
        return sites;
    }

    /** 这个世界（种子）的候选起点区块；没登记这份候选点时为空。 */
    public List<ChunkPos> candidates(long seed) {
        return WildWorldgen.sites(sites).map(provider -> provider.candidates(seed)).orElse(List.of());
    }

    /** 这个世界还能落的候选起点：老存档里占地已经生成过的候选点去掉了（{@link WildWorldgen#openSites}）。 */
    public List<ChunkPos> open(long seed) {
        return WildWorldgen.openSites(sites, seed);
    }

    @Override
    protected boolean isPlacementChunk(ChunkGeneratorStructureState state, int chunkX, int chunkZ) {
        return open(state.getLevelSeed()).contains(new ChunkPos(chunkX, chunkZ));
    }

    @Override
    public StructurePlacementType<?> type() {
        return TYPE;
    }

    /** 模组初始化时注册类型。 */
    public static void register() {
        net.minecraft.core.Registry.register(net.minecraft.core.registries.BuiltInRegistries.STRUCTURE_PLACEMENT,
                WildHousesMod.id("sites"), TYPE);
    }
}
