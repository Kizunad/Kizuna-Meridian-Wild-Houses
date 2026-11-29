package dev.kizuna.meridian.wildhouses.world;

import dev.kizuna.meridian.wildhouses.layout.HamletLayout;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.Structure;

/**
 * 从区块生成器的基础地形柱读地表：最高的非空气方块是地表，它是液体就算有水。
 * 结构起点阶段世界里还没有方块，只能问生成器；按 4×4 格取一次并缓存，一次起点尝试里最多几百柱。
 */
final class GeneratorTerrain implements HamletLayout.Terrain {
    private static final int GRID = 4;
    private final Structure.GenerationContext context;
    private final Map<Long, int[]> columns = new HashMap<>();

    GeneratorTerrain(Structure.GenerationContext context) {
        this.context = context;
    }

    @Override
    public int surface(int x, int z) {
        return column(x, z)[0];
    }

    @Override
    public boolean water(int x, int z) {
        return column(x, z)[1] != 0;
    }

    private int[] column(int x, int z) {
        int gridX = Math.floorDiv(x, GRID);
        int gridZ = Math.floorDiv(z, GRID);
        return columns.computeIfAbsent(((long) gridX << 32) ^ (gridZ & 0xffffffffL), key -> sample(gridX * GRID + GRID / 2, gridZ * GRID + GRID / 2));
    }

    private int[] sample(int x, int z) {
        NoiseColumn column = context.chunkGenerator().getBaseColumn(x, z, context.heightAccessor(), context.randomState());
        for (int y = context.heightAccessor().getMaxY(); y >= context.heightAccessor().getMinY(); y--) {
            BlockState state = column.getBlock(y);
            if (!state.isAir()) {
                return new int[] {y, state.getFluidState().isEmpty() ? 0 : 1};
            }
        }
        // 整柱是空气（虚空类生成器）：当作不能落脚。
        return new int[] {context.heightAccessor().getMinY(), 1};
    }
}
