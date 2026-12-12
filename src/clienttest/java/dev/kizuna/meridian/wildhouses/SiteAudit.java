package dev.kizuna.meridian.wildhouses;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * 一处建筑落地好不好：悬空、埋门埋窗、半截树、压住的水和岩浆、地基边缘和四周地形的落差。只读世界，不改方块。
 * 建筑由一组「模板格」描述（世界坐标和模板里的方块），连同每列「地面那一层」的高度（人站的那层地坪，世界坐标）。
 * 摸底实拍和 GameTest 共用。
 */
public final class SiteAudit {
    /** 往下数悬空格、往外看树的上限。 */
    private static final int DEEP = 32;
    private static final int TREE_REACH = 8;
    /** 原版树叶离原木超过 6 格就枯落。 */
    private static final int LEAF_REACH = 6;
    /** 地基边上和外面地面差这么多格以上算陡墙。 */
    static final int STEEP = 3;
    /** 明细每样最多列几处。 */
    private static final int DETAIL = 4;

    private SiteAudit() { }

    /**
     * @param hollowColumns 地基下面有空洞的列数
     * @param hollowCells   空洞格数（每列从地基往下数到实地，最多 {@link #DEEP} 格）
     * @param doors         门数；buriedDoors 是门里外两侧有一侧被原地形堵住的个数
     * @param windows       窗数（玻璃、玻璃板、铁栏）；buriedWindows 是贴着土石的个数
     * @param floatingLeaves 六格内连不到原木的天然树叶（会枯落、浮在空中）
     * @param floatingLogs  下面没有支撑的天然原木
     * @param cutTrees      被切的树：没支撑的原木团和浮空树叶团
     * @param fluids        占地里不是模板自带的水、岩浆格
     * @param edges         地基边上的列数；steep 是和外面一格地面差 {@link #STEEP} 格以上的列数
     * @param detail        查原因用：头几处悬空列（底下是什么）、被切的树（在哪、离占地几格）、陡边（哪列、差几格）；不进表
     */
    public record Report(int hollowColumns, int hollowCells, int doors, int buriedDoors, int windows, int buriedWindows,
                         int floatingLeaves, int floatingLogs, int cutTrees, int fluids, int edges, int steep, int maxUp,
                         int maxDown, String detail) {
        public String row() {
            return hollowColumns + "\t" + hollowCells + "\t" + buriedDoors + "/" + doors + "\t" + buriedWindows + "/"
                    + windows + "\t" + cutTrees + "\t" + floatingLeaves + "\t" + floatingLogs + "\t" + fluids + "\t"
                    + steep + "/" + edges + "\t+" + maxUp + "/-" + maxDown;
        }

        public static String header() {
            return "悬空列\t悬空格\t埋门\t埋窗\t半截树\t浮叶\t浮木\t压水\t陡边\t边缘落差";
        }
    }

    /**
     * 一组模板格。floors 是每列地坪的世界高度（键是 {@link #column}），没有的列（屋檐、挑台）不查悬空和边缘。
     */
    public record Building(Map<BlockPos, BlockState> cells, Map<Long, Integer> floors) {
        public static Building of(List<Map.Entry<BlockPos, BlockState>> cells, int groundLayer, BlockPos origin) {
            var map = new HashMap<BlockPos, BlockState>();
            for (var cell : cells) {
                if (!cell.getValue().is(Blocks.STRUCTURE_VOID)) {
                    map.put(cell.getKey().immutable(), cell.getValue());
                }
            }
            // 每列地坪：最低实心格起，往上到 groundLayer 层为止连着的最高实心格；最低实心格高过 groundLayer 一格以上的列是悬挑。
            var lowest = new Long2IntOpenHashMap();
            lowest.defaultReturnValue(Integer.MAX_VALUE);
            for (var entry : map.entrySet()) {
                if (solid(entry.getValue())) {
                    var pos = entry.getKey();
                    lowest.put(column(pos.getX(), pos.getZ()), Math.min(lowest.get(column(pos.getX(), pos.getZ())),
                            pos.getY()));
                }
            }
            int ground = origin.getY() + groundLayer;
            var floors = new HashMap<Long, Integer>();
            for (var entry : lowest.long2IntEntrySet()) {
                int low = entry.getIntValue();
                if (low > ground + 1) {
                    continue;
                }
                int x = (int) (entry.getLongKey() >> 32);
                int z = (int) entry.getLongKey();
                int top = low;
                while (top < ground && solid(map.getOrDefault(new BlockPos(x, top + 1, z), Blocks.AIR.defaultBlockState()))) {
                    top++;
                }
                floors.put(entry.getLongKey(), top);
            }
            return new Building(map, floors);
        }

        /** 几件拼成一座（荒村的几间屋各有各的地坪高度）。 */
        public static Building merge(List<Building> parts) {
            var cells = new HashMap<BlockPos, BlockState>();
            var floors = new HashMap<Long, Integer>();
            for (var part : parts) {
                cells.putAll(part.cells());
                floors.putAll(part.floors());
            }
            return new Building(cells, floors);
        }

        BoundingBox box() {
            return BoundingBox.encapsulatingPositions(cells.keySet()).orElseThrow();
        }

        boolean solidAt(BlockPos pos) {
            var state = cells.get(pos);
            return state != null && solid(state);
        }
    }

    public static long column(int x, int z) {
        return (long) x << 32 | z & 0xFFFFFFFFL;
    }

    public static Report audit(ServerLevel level, Building building) {
        var box = building.box();
        // 悬空：每列从最低实心模板格往下数，直到实地。
        int hollowColumns = 0;
        int hollowCells = 0;
        var lows = new Long2IntOpenHashMap();
        for (var cell : building.cells().entrySet()) {
            if (solid(cell.getValue())) {
                long key = column(cell.getKey().getX(), cell.getKey().getZ());
                lows.put(key, Math.min(lows.getOrDefault(key, Integer.MAX_VALUE), cell.getKey().getY()));
            }
        }
        var pos = new BlockPos.MutableBlockPos();
        var detail = new StringBuilder();
        int hollowShown = 0;
        for (var floor : building.floors().keySet()) {
            int x = (int) (floor >> 32);
            int z = (int) floor.longValue();
            int y = lows.get(floor.longValue()) - 1;
            int hollow = 0;
            while (hollow < DEEP && !ground(level.getBlockState(pos.set(x, y - hollow, z)))
                    && !building.solidAt(pos)) {
                hollow++;
            }
            if (hollow > 0) {
                hollowColumns++;
                hollowCells += hollow;
                if (hollowShown++ < DETAIL) {
                    // 空洞最上面那格和空洞底下那格各是什么：模板的空气、洞穴空气、水，还是填土没填到。
                    detail.append("悬空 ").append(x).append(',').append(y).append(',').append(z).append(' ').append(hollow)
                            .append("格 顶=").append(name(level.getBlockState(pos.set(x, y, z))))
                            .append(" 底下=").append(name(level.getBlockState(pos.set(x, y - hollow, z)))).append("；");
                }
            }
        }
        // 门：下半格两侧（门板朝向前后），脚和头两格，有一侧被不是模板的方块堵住就算埋。
        int doors = 0;
        int buriedDoors = 0;
        int windows = 0;
        int buriedWindows = 0;
        for (var cell : building.cells().entrySet()) {
            var state = cell.getValue();
            var at = cell.getKey();
            if (state.getBlock() instanceof DoorBlock && state.getValue(DoorBlock.HALF) == DoubleBlockHalf.LOWER) {
                doors++;
                var facing = state.getValue(DoorBlock.FACING);
                boolean buried = false;
                for (var side : new Direction[] {facing, facing.getOpposite()}) {
                    for (int dy = 0; dy <= 1; dy++) {
                        var near = at.relative(side).above(dy);
                        if (!building.solidAt(near) && blocks(level, near)) {
                            buried = true;
                        }
                    }
                }
                buriedDoors += buried ? 1 : 0;
            } else if (state.getBlock() instanceof IronBarsBlock || state.is(BlockTags.IMPERMEABLE)) {
                windows++;
                boolean buried = false;
                for (var side : Direction.Plane.HORIZONTAL) {
                    var near = at.relative(side);
                    if (!building.solidAt(near) && terrain(level.getBlockState(near))) {
                        buried = true;
                    }
                }
                buriedWindows += buried ? 1 : 0;
            }
        }
        // 树：占地外扩一圈里的天然原木和树叶。
        var around = new BoundingBox(box.minX() - TREE_REACH, box.minY() - 4, box.minZ() - TREE_REACH,
                box.maxX() + TREE_REACH, box.maxY() + 2 * TREE_REACH, box.maxZ() + TREE_REACH);
        int[] trees = trees(level, building, around, box, detail);
        // 压水：占地各列里不是模板自带的水、岩浆。
        int fluids = 0;
        for (long key : lows.keySet()) {
            int x = (int) (key >> 32);
            int z = (int) key;
            for (int y = lows.get(key) - 3; y <= box.maxY(); y++) {
                pos.set(x, y, z);
                var state = level.getBlockState(pos);
                var own = building.cells().get(pos);
                if (!state.getFluidState().isEmpty() && (own == null || own.getFluidState().isEmpty())) {
                    fluids++;
                }
            }
        }
        // 边缘：有地坪的边列，和外面相邻一格的地面比。
        int edges = 0;
        int steep = 0;
        int maxUp = 0;
        int maxDown = 0;
        int steepShown = 0;
        for (var entry : building.floors().entrySet()) {
            int x = (int) (entry.getKey() >> 32);
            int z = (int) entry.getKey().longValue();
            boolean edge = false;
            int worst = 0;
            for (var side : Direction.Plane.HORIZONTAL) {
                long outside = column(x + side.getStepX(), z + side.getStepZ());
                if (lows.containsKey(outside)) {
                    continue;
                }
                edge = true;
                int drop = surface(level, building, x + side.getStepX(), z + side.getStepZ()) - entry.getValue();
                maxUp = Math.max(maxUp, drop);
                maxDown = Math.max(maxDown, -drop);
                worst = Math.max(worst, Math.abs(drop));
            }
            if (edge) {
                edges++;
                steep += worst >= STEEP ? 1 : 0;
                if (worst >= STEEP && steepShown++ < DETAIL) {
                    detail.append("陡边 ").append(x).append(',').append(entry.getValue()).append(',').append(z)
                            .append(" 差").append(worst).append("；");
                }
            }
        }
        return new Report(hollowColumns, hollowCells, doors, buriedDoors, windows, buriedWindows, trees[0], trees[1],
                trees[2], fluids, edges, steep, maxUp, maxDown, detail.toString());
    }

    /** 浮空树叶、没支撑的原木、被切的树（没支撑的原木团加浮空树叶团）。 */
    private static int[] trees(ServerLevel level, Building building, BoundingBox around, BoundingBox box,
                               StringBuilder detail) {
        var logs = new LongOpenHashSet();
        var leaves = new LongOpenHashSet();
        var pos = new BlockPos.MutableBlockPos();
        var reach = around.inflatedBy(LEAF_REACH);
        for (int x = reach.minX(); x <= reach.maxX(); x++) {
            for (int z = reach.minZ(); z <= reach.maxZ(); z++) {
                for (int y = reach.minY(); y <= reach.maxY(); y++) {
                    pos.set(x, y, z);
                    if (building.cells().containsKey(pos)) {
                        continue;
                    }
                    var state = level.getBlockState(pos);
                    if (state.is(BlockTags.LOGS)) {
                        logs.add(pos.asLong());
                    } else if (state.is(BlockTags.LEAVES) && state.hasProperty(LeavesBlock.PERSISTENT)
                            && !state.getValue(LeavesBlock.PERSISTENT)) {
                        // distance 7 的天然树叶是世界生成自己就离原木太远的，原版随机刻会让它枯落，不是我们砍出来的；
                        // 我们削掉原木留下的树叶不做形状更新，distance 还是旧的 1–6，照样数得到（见下面数浮叶那一步）。
                        leaves.add(pos.asLong());
                    }
                }
            }
        }
        // 树叶：从原木出发沿树叶走六步，走不到的会枯落。
        var distance = new Long2IntOpenHashMap();
        var queue = new LongArrayFIFOQueue();
        for (long log : logs) {
            distance.put(log, 0);
            queue.enqueue(log);
        }
        while (!queue.isEmpty()) {
            long at = queue.dequeueLong();
            int step = distance.get(at);
            if (step >= LEAF_REACH) {
                continue;
            }
            for (var side : Direction.values()) {
                long next = BlockPos.offset(at, side);
                if (leaves.contains(next) && !distance.containsKey(next)) {
                    distance.put(next, step + 1);
                    queue.enqueue(next);
                }
            }
        }
        var floating = new LongOpenHashSet();
        for (long leaf : leaves) {
            if (!distance.containsKey(leaf) && around.isInside(BlockPos.getX(leaf), BlockPos.getY(leaf),
                    BlockPos.getZ(leaf)) && level.getBlockState(BlockPos.of(leaf)).getValue(LeavesBlock.DISTANCE) < 7) {
                floating.add(leaf);
            }
        }
        // 原木：连成一团（26 邻），团里没有一根下面踩着实地（不是原木、树叶、空气）就是被切下来悬着的。
        int floatingLogs = 0;
        int cut = 0;
        var seen = new LongOpenHashSet();
        for (long log : logs) {
            if (seen.contains(log) || !around.isInside(BlockPos.getX(log), BlockPos.getY(log), BlockPos.getZ(log))) {
                continue;
            }
            var group = new LongOpenHashSet();
            var walk = new LongArrayFIFOQueue();
            walk.enqueue(log);
            seen.add(log);
            boolean supported = false;
            while (!walk.isEmpty()) {
                long at = walk.dequeueLong();
                group.add(at);
                var below = BlockPos.of(at).below();
                var under = level.getBlockState(below);
                if (!under.is(BlockTags.LOGS) && !under.is(BlockTags.LEAVES) && !under.isAir()
                        && under.getFluidState().isEmpty()) {
                    supported = true;
                }
                // 树干往下伸出了扫描框（坡下长上来的高树）：框外那截没扫到，不能当它悬空。
                if (under.is(BlockTags.LOGS) && !logs.contains(below.asLong()) && !building.cells().containsKey(below)) {
                    supported = true;
                }
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dy = -1; dy <= 1; dy++) {
                        for (int dz = -1; dz <= 1; dz++) {
                            long next = BlockPos.offset(at, dx, dy, dz);
                            if (logs.contains(next) && seen.add(next)) {
                                walk.enqueue(next);
                            }
                        }
                    }
                }
            }
            if (!supported) {
                floatingLogs += group.size();
                if (cut++ < DETAIL) {
                    tree(detail, "浮木", log, group.size(), box);
                }
            }
        }
        // 浮空树叶按六邻连成团，一团算一棵被切的树冠。
        var visited = new LongOpenHashSet();
        for (long leaf : floating) {
            if (!visited.add(leaf)) {
                continue;
            }
            boolean show = cut++ < DETAIL;
            int size = 0;
            var walk = new LongArrayFIFOQueue();
            walk.enqueue(leaf);
            while (!walk.isEmpty()) {
                long at = walk.dequeueLong();
                size++;
                for (var side : Direction.values()) {
                    long next = BlockPos.offset(at, side);
                    if (floating.contains(next) && visited.add(next)) {
                        walk.enqueue(next);
                    }
                }
            }
            if (show) {
                tree(detail, "浮叶", leaf, size, box);
            }
        }
        return new int[] {floating.size(), floatingLogs, cut};
    }

    /** 一处被切的树：坐标、格数、离占地框几格（0 是在框里）。 */
    private static void tree(StringBuilder detail, String what, long at, int size, BoundingBox box) {
        int x = BlockPos.getX(at);
        int z = BlockPos.getZ(at);
        int out = Math.max(0, Math.max(Math.max(box.minX() - x, x - box.maxX()), Math.max(box.minZ() - z, z - box.maxZ())));
        detail.append(what).append(' ').append(x).append(',').append(BlockPos.getY(at)).append(',').append(z).append(' ')
                .append(size).append("格 离占地").append(out).append("；");
    }

    private static String name(BlockState state) {
        return net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
    }

    /** 这一列的地面：从高度图往下跳过树、草、雪、水和模板格，第一格实地的高度。 */
    static int surface(ServerLevel level, Building building, int x, int z) {
        var pos = new BlockPos.MutableBlockPos(x, level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z), z);
        while (pos.getY() > level.getMinY()
                && (!ground(level.getBlockState(pos)) || building.cells().containsKey(pos))) {
            pos.move(0, -1, 0);
        }
        return pos.getY();
    }

    /** 踩得住的实地：不是空气、液体、可替换的草花雪、树叶和原木。 */
    static boolean ground(BlockState state) {
        return !state.isAir() && state.getFluidState().isEmpty() && !state.canBeReplaced()
                && !state.is(BlockTags.LEAVES) && !state.is(BlockTags.LOGS);
    }

    static boolean solid(BlockState state) {
        return !state.isAir() && !state.is(Blocks.STRUCTURE_VOID) && !state.liquid();
    }

    private static boolean blocks(ServerLevel level, BlockPos pos) {
        var state = level.getBlockState(pos);
        return !state.getCollisionShape(level, pos).isEmpty() && !state.is(BlockTags.LEAVES) || terrain(state);
    }

    /** 原地形的土石：泥土类、沙、砂砾、主世界石头。 */
    static boolean terrain(BlockState state) {
        return state.is(BlockTags.SUBSTRATE_OVERWORLD) || state.is(BlockTags.DIRT) || state.is(BlockTags.SAND)
                || state.is(Blocks.GRAVEL) || state.is(BlockTags.BASE_STONE_OVERWORLD) || state.is(Blocks.CLAY);
    }
}
