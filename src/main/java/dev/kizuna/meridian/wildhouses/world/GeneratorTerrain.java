package dev.kizuna.meridian.wildhouses.world;

import dev.kizuna.meridian.wildhouses.layout.HamletLayout;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.structure.Structure;

/**
 * 从区块生成器的基础地形柱读地表：最高的非空气方块是地表，它是液体就算有水。
 * 结构起点阶段世界里还没有方块，只能问生成器；按 4×4 格取一次并缓存，一个区块的十六柱一起取（{@link SurfaceNoise}）。
 * 一个候选区块上问过的邻居、群系也记在这里。
 */
public final class GeneratorTerrain implements HamletLayout.Terrain {
    private static final int GRID = 4;
    /** 粗看群系隔这么远问一处。 */
    private static final int BIOME_STEP = 16;
    private final Structure.GenerationContext context;
    /** 每个区块十六柱，先 x 后 z，每柱是 y×2，表面是液体的再加一。 */
    private final Long2ObjectOpenHashMap<int[]> chunks = new Long2ObjectOpenHashMap<>();
    private final Map<ChunkPos, Holder<Biome>> biomes = new HashMap<>();
    private final Map<Integer, List<Holder<Biome>>> around = new HashMap<>();
    private final Map<Object, Boolean> answers = new HashMap<>();

    GeneratorTerrain(Structure.GenerationContext context) {
        this.context = context;
    }

    /** 一个候选区块要把一组里的地点挨个试过去，量的是同一片地：同一线程上连着问同一个区块就接着用上回量好的。 */
    private static final ThreadLocal<java.lang.ref.SoftReference<GeneratorTerrain>> LAST = new ThreadLocal<>();

    public static GeneratorTerrain of(Structure.GenerationContext context) {
        var held = LAST.get();
        GeneratorTerrain last = held == null ? null : held.get();
        if (last != null && last.context.randomState() == context.randomState() && last.context.chunkGenerator() == context.chunkGenerator()
                && last.context.chunkPos().equals(context.chunkPos())) {
            return last;
        }
        GeneratorTerrain fresh = new GeneratorTerrain(context);
        LAST.set(new java.lang.ref.SoftReference<>(fresh));
        return fresh;
    }

    @Override
    public int surface(int x, int z) {
        return column(x, z) >> 1;
    }

    @Override
    public boolean water(int x, int z) {
        return (column(x, z) & 1) != 0;
    }

    /** 估计的地表，差几格、不认水，比 {@link #surface} 快得多。 */
    int rough(int x, int z) {
        return context.chunkGenerator() instanceof NoiseBasedChunkGenerator ? SurfaceNoise.estimate(context, x, z) : surface(x, z);
    }

    /** 区块正中的地表群系。 */
    Holder<Biome> biome(ChunkPos chunk) {
        return biomes.computeIfAbsent(chunk, at -> biome(at.getMiddleBlockX(), context.chunkGenerator().getFirstOccupiedHeight(at.getMiddleBlockX(),
                at.getMiddleBlockZ(), Heightmap.Types.WORLD_SURFACE_WG, context.heightAccessor(), context.randomState()), at.getMiddleBlockZ()));
    }

    /** 候选区块正中往外 reach 格以内粗看到的群系。 */
    List<Holder<Biome>> biomes(int reach) {
        return around.computeIfAbsent(reach, far -> {
            List<Holder<Biome>> out = new ArrayList<>();
            int sea = context.chunkGenerator().getSeaLevel();
            for (int x = -far; x <= far; x += BIOME_STEP) {
                for (int z = -far; z <= far; z += BIOME_STEP) {
                    int atX = context.chunkPos().getMiddleBlockX() + x;
                    int atZ = context.chunkPos().getMiddleBlockZ() + z;
                    Holder<Biome> here = biome(atX, Math.max(sea, rough(atX, atZ)), atZ);
                    if (!out.contains(here)) {
                        out.add(here);
                    }
                }
            }
            return out;
        });
    }

    Holder<Biome> biome(int x, int y, int z) {
        return context.biomeSource().getNoiseBiome(QuartPos.fromBlock(x), QuartPos.fromBlock(y), QuartPos.fromBlock(z), context.randomState().sampler());
    }

    /** 在这个候选区块上问过的事只算一遍。 */
    boolean once(Object question, Supplier<Boolean> answer) {
        Boolean known = answers.get(question);
        if (known == null) {
            known = answer.get();
            answers.put(question, known);
        }
        return known;
    }

    private int column(int x, int z) {
        int chunkX = x >> 4;
        int chunkZ = z >> 4;
        int[] columns = chunks.computeIfAbsent(((long) chunkX << 32) ^ (chunkZ & 0xffffffffL), key -> sample(chunkX, chunkZ));
        int at = ((x & 15) / GRID) * SurfaceNoise.SIDE + (z & 15) / GRID;
        if (columns[at] == SurfaceNoise.UNKNOWN) {
            columns[at] = single(Math.floorDiv(x, GRID) * GRID + SurfaceNoise.OFFSET, Math.floorDiv(z, GRID) * GRID + SurfaceNoise.OFFSET);
        }
        return columns[at];
    }

    private int[] sample(int chunkX, int chunkZ) {
        if (context.chunkGenerator() instanceof NoiseBasedChunkGenerator generator) {
            return SurfaceNoise.sample(context, generator, chunkX, chunkZ);
        }
        int[] unknown = new int[SurfaceNoise.SIDE * SurfaceNoise.SIDE];
        java.util.Arrays.fill(unknown, SurfaceNoise.UNKNOWN);
        return unknown;
    }

    /** 逐柱问生成器。 */
    int single(int x, int z) {
        NoiseColumn column = context.chunkGenerator().getBaseColumn(x, z, context.heightAccessor(), context.randomState());
        for (int y = context.heightAccessor().getMaxY(); y >= context.heightAccessor().getMinY(); y--) {
            BlockState state = column.getBlock(y);
            if (!state.isAir()) {
                return y * 2 + (state.getFluidState().isEmpty() ? 0 : 1);
            }
        }
        // 整柱是空气（虚空类生成器）：当作不能落脚。
        return context.heightAccessor().getMinY() * 2 + 1;
    }
}
