package dev.kizuna.meridian.wildhouses.world;

import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.structure.Structure;

/**
 * 一个区块的真地表。原版问一柱（{@code getBaseColumn}）要为这一柱建一份从世界底到顶的噪声块；这里一个区块只建一份，
 * 只罩住估计地表上下一段，十六柱一起出，算出来的和原版逐柱问的一样。罩不住的柱子报 {@link #UNKNOWN}，由调用方退回去逐柱问。
 */
final class SurfaceNoise extends NoiseChunk {
    /** 一个区块每边取几柱、柱子在它那格里的偏移。 */
    static final int SIDE = 4;
    static final int OFFSET = 2;
    static final int UNKNOWN = Integer.MIN_VALUE;
    private static final int CHUNK = 16;
    /** 估计地表往下、往上各多罩这么多格。 */
    private static final int BELOW = 16;
    private static final int ABOVE = 24;
    /** 主世界里比这低的空洞灌岩浆，同原版。 */
    private static final int LAVA = -54;

    private SurfaceNoise(int cells, Structure.GenerationContext context, NoiseGeneratorSettings settings, NoiseSettings window, int minX, int minZ) {
        super(cells, context.randomState(), minX, minZ, window, NoBeard.INSTANCE, settings, fluids(settings), Blender.empty());
    }

    /** 估计地表：初始密度里的预估高，比真地表差几格，不认水。 */
    static int estimate(Structure.GenerationContext context, int x, int z) {
        return Mth.floor(context.randomState().router().preliminarySurfaceLevel().compute(new DensityFunction.SinglePointContext(x, 0, z)));
    }

    /** 区块 (chunkX, chunkZ) 的十六柱，先 x 后 z，每柱是 y×2，表面是液体的再加一。 */
    static int[] sample(Structure.GenerationContext context, NoiseBasedChunkGenerator generator, int chunkX, int chunkZ) {
        NoiseGeneratorSettings settings = generator.generatorSettings().value();
        NoiseSettings whole = settings.noiseSettings().clampToHeightAccessor(context.heightAccessor());
        int minX = chunkX * CHUNK;
        int minZ = chunkZ * CHUNK;
        int low = Integer.MAX_VALUE;
        int high = settings.seaLevel();
        for (int[] at : new int[][] {{0, 0}, {CHUNK - 1, 0}, {0, CHUNK - 1}, {CHUNK - 1, CHUNK - 1}, {CHUNK / 2, CHUNK / 2}}) {
            int y = estimate(context, minX + at[0], minZ + at[1]);
            low = Math.min(low, y);
            high = Math.max(high, y);
        }
        int roof = whole.minY() + whole.height();
        int from = Math.max(whole.minY(), Math.floorDiv(low - BELOW, CHUNK) * CHUNK);
        int to = Math.min(roof, Mth.positiveCeilDiv(high + ABOVE - whole.minY(), CHUNK) * CHUNK + whole.minY());
        int[] out = new int[SIDE * SIDE];
        java.util.Arrays.fill(out, UNKNOWN);
        if (to <= from) {
            return out;
        }
        int cellWidth = whole.getCellWidth();
        NoiseSettings window = new NoiseSettings(from, to - from, whole.noiseSizeHorizontal(), whole.noiseSizeVertical());
        SurfaceNoise noise = new SurfaceNoise(CHUNK / cellWidth, context, settings, window, minX, minZ);
        noise.initializeForFirstCellX();
        for (int cellX = 0; cellX < CHUNK / cellWidth; cellX++) {
            noise.advanceCellX(cellX);
            for (int i = 0; i < SIDE; i++) {
                int x = i * CHUNK / SIDE + OFFSET;
                if (x / cellWidth != cellX) {
                    continue;
                }
                for (int k = 0; k < SIDE; k++) {
                    int z = k * CHUNK / SIDE + OFFSET;
                    int found = noise.top(minX + x, minZ + z, x % cellWidth, z / cellWidth, z % cellWidth, from, to, settings.defaultBlock());
                    // 罩子最上面一格就是实的：上头多半还有。
                    out[i * SIDE + k] = found >> 1 == to - 1 && to < roof ? UNKNOWN : found;
                }
            }
            noise.swapSlices();
        }
        noise.stopInterpolation();
        return out;
    }

    private int top(int x, int z, int inX, int cellZ, int inZ, int from, int to, BlockState rock) {
        int height = cellHeight();
        for (int cellY = (to - from) / height - 1; cellY >= 0; cellY--) {
            selectCellYZ(cellY, cellZ);
            for (int inY = height - 1; inY >= 0; inY--) {
                int y = from + cellY * height + inY;
                updateForY(y, (double) inY / height);
                updateForX(x, (double) inX / cellWidth());
                updateForZ(z, (double) inZ / cellWidth());
                BlockState state = getInterpolatedState();
                state = state == null ? rock : state;
                if (!state.isAir()) {
                    return y * 2 + (state.getFluidState().isEmpty() ? 0 : 1);
                }
            }
        }
        return UNKNOWN;
    }

    /** 同原版的公共水位：海平面以下是水，最底下是岩浆。 */
    private static Aquifer.FluidPicker fluids(NoiseGeneratorSettings settings) {
        Aquifer.FluidStatus lava = new Aquifer.FluidStatus(LAVA, Blocks.LAVA.defaultBlockState());
        Aquifer.FluidStatus sea = new Aquifer.FluidStatus(settings.seaLevel(), settings.defaultFluid());
        int deep = Math.min(LAVA, settings.seaLevel());
        return (x, y, z) -> y < deep ? lava : sea;
    }

    /** 量地时没有结构要贴地形。 */
    private enum NoBeard implements DensityFunctions.BeardifierOrMarker {
        INSTANCE;

        @Override
        public double compute(DensityFunction.FunctionContext context) {
            return 0;
        }

        @Override
        public double minValue() {
            return 0;
        }

        @Override
        public double maxValue() {
            return 0;
        }
    }
}
