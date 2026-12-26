package dev.kizuna.meridian.wildhouses.world;

import com.mojang.serialization.Codec;
import dev.kizuna.meridian.wildhouses.WildHousesMod;
import dev.kizuna.meridian.wildhouses.api.WildSettlement;
import dev.kizuna.meridian.wildhouses.api.WildSettlements;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/**
 * 聚落落地后的整地（用户 12-03）：占地四周碰到的树整棵清掉、出口外清出能走的平地、占地边上一两格渐渐接回原地面。
 * <p>
 * 世界生成时一个区块只能改自己，跨区块的树、门外的地都够不着，所以等聚落整片（连外圈）的区块都载入了，
 * 在服务端刻里按时间限一点点做（每刻不超过 {@link GroundSettings#tickMillis}），做完记进存档，重进世界不再做。
 * 做到一半有区块卸载了（玩家走开）就搁下，载回来接着做，没整到的不算做完。
 * 只读已载入的区块，不申请、不生成区块；改方块不做邻格形状更新，免得牵出邻区块。模板占地里的格子一律不动。
 */
public final class SettlementGroundwork {
    /** 往下找树最多看这么多格。 */
    private static final int TREE_DEPTH = 48;
    /** 一棵树最多清这么多格，连成片的林子不一次清一座山。 */
    private static final int TREE_CAP = 4096;
    /** 清树外圈边上的一棵树，树干、树冠再往外最多伸这么多格：这一圈的区块也要载入着才动工，不然砍一半。 */
    private static final int TREE_SPAN = 8;
    private static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_SUPPRESS_DROPS | Block.UPDATE_KNOWN_SHAPE;

    private static final Map<ServerLevel, Set<String>> WAITING = new WeakHashMap<>();
    /** 整片清树的聚落种类：占地外扩几格以内的树都清（镇；见 {@link #clearWhole}）。 */
    private static final Map<net.minecraft.resources.Identifier, Integer> WHOLE = new java.util.concurrent.ConcurrentHashMap<>();
    private static final ArrayDeque<Job> RUNNING = new ArrayDeque<>();
    private static long worstNanos;
    /** 最慢一刻用掉的主线程 CPU 时间：不含 GC 停顿和机器上别的进程抢占，测试按它卡上限。 */
    private static long worstCpuNanos;
    private static final java.lang.management.ThreadMXBean THREADS = java.lang.management.ManagementFactory.getThreadMXBean();
    private static long totalNanos;
    private static int ticks;
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("meridian_wild_houses");
    private static long markCpu;
    private static final StringBuilder MARKS = new StringBuilder();

    /** 查超时用：上一次 mark（或这一刻开头）到现在这一段算 what 的，只记半毫秒以上的段。 */
    private static void mark(String what) {
        long now = cpu();
        long used = now - markCpu;
        markCpu = now;
        if (used >= 500_000L) {
            MARKS.append(what).append(' ').append(String.format("%.2f", used / 1e6)).append(" ms；");
        }
    }

    private SettlementGroundwork() {}

    /** 一座新登记的聚落：排上，等它的区块都载入。 */
    public static void waitFor(ServerLevel level, WildSettlement settlement) {
        if (!Ledger.of(level).done(settlement.id())) {
            WAITING.computeIfAbsent(level, key -> new LinkedHashSet<>()).add(settlement.id());
        }
    }

    /** 区块载入时：压到这个区块、还没整过地的聚落排上（重开世界后接着做）。 */
    public static void chunkLoaded(ServerLevel level, ChunkPos chunk) {
        BoundingBox column = new BoundingBox(chunk.getMinBlockX(), level.getMinY(), chunk.getMinBlockZ(), chunk.getMaxBlockX(),
                level.getMaxY(), chunk.getMaxBlockZ());
        Ledger ledger = Ledger.of(level);
        for (WildSettlement settlement : WildSettlements.all(level)) {
            if (area(settlement).intersects(column) && !ledger.done(settlement.id())) {
                WAITING.computeIfAbsent(level, key -> new LinkedHashSet<>()).add(settlement.id());
            }
        }
    }

    /** 每刻服务端跑完时调：按时间限推进整地。 */
    public static void tick(MinecraftServer server) {
        // 类还在后台预载时先不开工：头一回载类一刻要 8 ms（12-07 实测）。
        if (RUNNING.isEmpty() && WAITING.isEmpty() || !ClassWarmup.ready()) {
            return;
        }
        long began = System.nanoTime();
        long beganCpu = cpu();
        markCpu = beganCpu;
        MARKS.setLength(0);
        SlowTickSampler.open((long) (2 * GroundSettings.current().tickMillis() * 1_000_000L));
        long deadline = began + GroundSettings.current().softNanos();
        for (ServerLevel level : server.getAllLevels()) {
            Set<String> waiting = WAITING.get(level);
            if (waiting == null) {
                continue;
            }
            var iterator = waiting.iterator();
            while (iterator.hasNext() && System.nanoTime() < deadline) {
                String id = iterator.next();
                var settlement = SettlementRegistry.of(level).byId(id);
                if (settlement.isEmpty() || Ledger.of(level).done(id) || running(level, id)) {
                    iterator.remove();
                } else if (whole(settlement.get()) || loaded(level, area(settlement.get()))) {
                    // 整片清树的一小块一小块做，哪块载入做哪块，不用等齐。
                    iterator.remove();
                    mark("等区块");
                    RUNNING.add(new Job(level, settlement.get()));
                    mark("开活");
                }
            }
            if (waiting.isEmpty()) {
                WAITING.remove(level);
            }
        }
        // 有区块卸载了的活转到队尾等着，转满一圈都动不了就收工。
        int idle = 0;
        while (idle < RUNNING.size() && System.nanoTime() < deadline) {
            Job job = RUNNING.peekFirst();
            mark("排活");
            if (!job.ready()) {
                RUNNING.addLast(RUNNING.removeFirst());
                idle++;
                continue;
            }
            idle = 0;
            if (job.step(deadline)) {
                RUNNING.removeFirst();
                finish(job.level, job.settlement);
                mark("记账");
            }
        }
        long used = System.nanoTime() - began;
        long usedCpu = cpu() - beganCpu;
        String stacks = SlowTickSampler.close();
        if (usedCpu > 2 * GroundSettings.current().tickMillis() * 1_000_000L) {
            // 开发环境另附主线程调用栈采样，直接指到慢在哪个调用上。
            mark("其余");
            LOGGER.warn("整地一刻超时：用了 {} ms CPU（墙钟 {} ms）；分段：{}{}", String.format("%.2f", usedCpu / 1e6),
                    String.format("%.2f", used / 1e6), MARKS, stacks.isEmpty() ? "" : "\n" + stacks);
        }
        worstNanos = Math.max(worstNanos, used);
        worstCpuNanos = Math.max(worstCpuNanos, usedCpu);
        totalNanos += used;
        ticks++;
    }

    /** 关服时清掉内存里的活（没做完的下次载入时从头再做，整地本身重做无害）。 */
    public static void clear() {
        RUNNING.clear();
        WAITING.clear();
    }

    private static boolean running(ServerLevel level, String id) {
        return RUNNING.stream().anyMatch(job -> job.level == level && job.settlement.id().equals(id));
    }

    /** 测试和摸底用：还有正在整的，或者区块已载齐、下一刻就要整的。等区块的不算（那些可能永远等不到）。 */
    public static boolean busy(MinecraftServer server) {
        for (Job job : RUNNING) {
            if (job.ready()) {
                return true;
            }
        }
        for (ServerLevel level : server.getAllLevels()) {
            for (String id : WAITING.getOrDefault(level, Set.of())) {
                var settlement = SettlementRegistry.of(level).byId(id);
                if (settlement.isPresent() && !Ledger.of(level).done(id) && loaded(level, area(settlement.get()))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static long cpu() {
        return THREADS.isCurrentThreadCpuTimeSupported() ? THREADS.getCurrentThreadCpuTime() : System.nanoTime();
    }

    /**
     * 测试和摸底用：做过整地的刻数、最慢一刻墙钟、最慢一刻主线程 CPU、累计（毫秒）。
     * 墙钟含 GC 停顿和别的进程抢占；CPU 时间只算整地自己干的活。
     */
    public record Stats(int ticks, double worstMillis, double worstCpuMillis, double totalMillis) {}

    public static Stats stats() {
        return new Stats(ticks, worstNanos / 1e6, worstCpuNanos / 1e6, totalNanos / 1e6);
    }

    public static void resetStats() {
        ticks = 0;
        worstNanos = 0;
        worstCpuNanos = 0;
        totalNanos = 0;
    }

    public static boolean done(ServerLevel level, String id) {
        return Ledger.of(level).done(id);
    }

    /**
     * 聚落里 at 这一带整完没有。镇这种整片清树的大聚落按区块一块块做：本区块和四周的都清过就算，
     * 不用等玩家把整座镇走遍；别的聚落等于 {@link #done(ServerLevel, String)}。
     */
    public static boolean done(ServerLevel level, String id, BlockPos at) {
        Ledger ledger = Ledger.of(level);
        if (ledger.done(id)) {
            return true;
        }
        var settlement = SettlementRegistry.of(level).byId(id);
        if (settlement.isEmpty() || !whole(settlement.get())) {
            return false;
        }
        BoundingBox all = sweeps(settlement.get(), List.of()).getFirst();
        ChunkPos here = ChunkPos.containing(at);
        for (int x = here.x() - 1; x <= here.x() + 1; x++) {
            for (int z = here.z() - 1; z <= here.z() + 1; z++) {
                if (all.intersects(x << 4, z << 4, (x << 4) + 15, (z << 4) + 15) && !ledger.done(tile(id, new ChunkPos(x, z)))) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean whole(WildSettlement settlement) {
        return WHOLE.containsKey(settlement.kind());
    }

    /** 账上一座聚落里一个区块的记号。 */
    private static String tile(String id, ChunkPos chunk) {
        return id + Ledger.TILE + chunk.x() + "," + chunk.z();
    }

    /**
     * 这种聚落整片清树：占地外扩 margin 格以内碰到的树整棵清掉（街上、城门口、镇外接坡那一圈），不只是每间屋四周。
     * 屋占地里仍只清模板顶以上的。这种聚落的地是它自己整的，清完树不再逐屋做出口平地和边上接坡。模组初始化时调。
     */
    public static void clearWhole(net.minecraft.resources.Identifier kind, int margin) {
        WHOLE.put(kind, margin);
    }

    /** 整地要读写的整片范围：聚落占地外扩最远一圈（整片清树的按登记的那一圈），再加那一圈上的树往外伸的几格。 */
    static BoundingBox area(WildSettlement settlement) {
        int reach = Math.max(GroundSettings.current().reach(), WHOLE.getOrDefault(settlement.kind(), 0));
        return settlement.bounds().inflatedBy(reach + TREE_SPAN);
    }

    /** 整座做完：记账，一块块的记号不用再留。 */
    private static void finish(ServerLevel level, WildSettlement settlement) {
        Ledger ledger = Ledger.of(level);
        if (whole(settlement)) {
            ledger.dropTiles(settlement.id());
        }
        ledger.finish(settlement.id());
    }

    /** 要扫树的几片：整片清树的是整片占地外扩一圈；别的是每块模板占地外扩 {@link GroundSettings#reach}。 */
    static List<BoundingBox> sweeps(WildSettlement settlement, List<BoundingBox> footprints) {
        Integer whole = WHOLE.get(settlement.kind());
        if (whole != null) {
            return List.of(settlement.bounds().inflatedBy(whole, 0, whole));
        }
        int margin = GroundSettings.current().reach();
        return footprints.stream().map(box -> box.inflatedBy(margin, 0, margin)).toList();
    }

    private static boolean loaded(ServerLevel level, BoundingBox box) {
        for (int x = box.minX() >> 4; x <= box.maxX() >> 4; x++) {
            for (int z = box.minZ() >> 4; z <= box.maxZ() >> 4; z++) {
                if (level.getChunkSource().getChunkNow(x, z) == null) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean has(ServerLevel level, int x, int z) {
        return level.getChunkSource().getChunkNow(x >> 4, z >> 4) != null;
    }

    // ---- 一座聚落的整地活 ----

    /** 没有哪块载入着时，隔这么多刻再看。 */
    private static final int RETRY = 20;

    /** 先整片清树，再逐块占地做外圈（出口平地、边上接坡；整片清树的聚落自己整过地，不做外圈）。 */
    private static final class Job implements Own, Template {
        private final ServerLevel level;
        private final WildSettlement settlement;
        private final BoundingBox area;
        private final List<BoundingBox> footprints;
        private final List<BoundingBox> sweeps;
        private final List<Ring> rings = new ArrayList<>();
        private int footprint;
        private int cursor;
        private boolean swept;
        private int ring;
        /** 正在找全的那棵树、找全了还没清的格子。 */
        private Feller feller;
        private final it.unimi.dsi.fastutil.longs.LongArrayList pending = new it.unimi.dsi.fastutil.longs.LongArrayList();
        /** 整片清树的：sweeps 是一个个区块，这里记还没清的几块；footprint 是手上这块，-1 是还没挑。别的聚落为 null。 */
        private final java.util.BitSet left;
        /** 清到一半放下的几块，各自还没清的树。 */
        private final it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<it.unimi.dsi.fastutil.longs.LongArrayList> held =
                new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>();
        private long retry;

        Job(ServerLevel level, WildSettlement settlement) {
            this.level = level;
            this.settlement = settlement;
            this.area = area(settlement);
            this.footprints = ForeignLeaves.areas(settlement);
            List<BoundingBox> all = sweeps(settlement, footprints);
            if (whole(settlement)) {
                this.sweeps = tiles(all.getFirst());
                this.left = new java.util.BitSet();
                this.left.set(0, sweeps.size());
                this.footprint = -1;
            } else {
                this.sweeps = all;
                this.left = null;
            }
        }

        /** 整片按区块切开，清过的不再列。 */
        private List<BoundingBox> tiles(BoundingBox box) {
            Ledger ledger = Ledger.of(level);
            List<BoundingBox> tiles = new ArrayList<>();
            for (int x = box.minX() >> 4; x <= box.maxX() >> 4; x++) {
                for (int z = box.minZ() >> 4; z <= box.maxZ() >> 4; z++) {
                    if (!ledger.done(tile(settlement.id(), new ChunkPos(x, z)))) {
                        tiles.add(new BoundingBox(Math.max(box.minX(), x << 4), box.minY(), Math.max(box.minZ(), z << 4),
                                Math.min(box.maxX(), (x << 4) + 15), box.maxY(), Math.min(box.maxZ(), (z << 4) + 15)));
                    }
                }
            }
            return tiles;
        }

        /** 眼下干得动：要读写的区块都载入着。整片清树的只看手上这块，手上没有就挑一块载入着的。 */
        boolean ready() {
            if (left == null) {
                return loaded(level, area);
            }
            if (footprint >= 0 && !open(footprint)) {
                // 手上这块卸载了：放下它去做别的块，不然人走到镇子另一头也没人清。找全了没清完的树记着，回来接着清。
                if (!pending.isEmpty()) {
                    held.put(footprint, new it.unimi.dsi.fastutil.longs.LongArrayList(pending));
                    pending.clear();
                }
                feller = null;
                cursor = 0;
                footprint = -1;
            }
            if (footprint < 0 && !left.isEmpty() && level.getGameTime() >= retry) {
                footprint = left.nextSetBit(0);
                while (footprint >= 0 && !open(footprint)) {
                    footprint = left.nextSetBit(footprint + 1);
                }
                retry = footprint < 0 ? level.getGameTime() + RETRY : 0;
                var rest = held.remove(footprint);
                if (rest != null) {
                    pending.addAll(rest);
                }
            }
            return left.isEmpty() || footprint >= 0 && open(footprint);
        }

        private boolean open(int tile) {
            return loaded(level, sweeps.get(tile).inflatedBy(TREE_SPAN, 0, TREE_SPAN));
        }

        boolean step(long deadline) {
            while (!swept) {
                if (!ready()) {
                    return false;
                }
                if (left == null ? footprint >= sweeps.size() : left.isEmpty()) {
                    swept = true;
                    footprint = 0;
                    cursor = 0;
                    break;
                }
                BoundingBox box = sweeps.get(footprint);
                int width = box.getXSpan();
                int columns = width * box.getZSpan();
                while (cursor < columns || feller != null || !pending.isEmpty()) {
                    if (System.nanoTime() >= deadline) {
                        mark("清树");
                        return false;
                    }
                    // 一棵树分步找全、一格一格清，每一小步都查时间（12-05 实测整棵一次清一刻 16 ms CPU）。
                    if (!pending.isEmpty()) {
                        clearTreeCell(level, pending.removeLong(pending.size() - 1), this);
                        continue;
                    }
                    if (feller != null) {
                        if (feller.advance(level)) {
                            pending.addAll(feller.removed);
                            feller = null;
                        }
                        continue;
                    }
                    int x = box.minX() + cursor % width;
                    int z = box.minZ() + cursor / width;
                    // 占地里的列只看模板顶以上（模板自己的格子落地时已把树削掉，伸出屋顶的树冠还在）。
                    BlockPos tree = findTree(level, x, z, top(x, z), this);
                    if (tree == null) {
                        cursor++;
                    } else {
                        // 这一列清完再看一遍：底下可能还压着别的树。
                        feller = new Feller(level, tree, this);
                    }
                }
                cursor = 0;
                if (left == null) {
                    footprint++;
                } else {
                    Ledger.of(level).finish(tile(settlement.id(), new ChunkPos(box.minX() >> 4, box.minZ() >> 4)));
                    left.clear(footprint);
                    footprint = -1;
                }
            }
            // 整片清树的是世界生成时自己整过地的（镇）：再逐屋接坡会把街面抹歪，外圈不做。
            while (ring < footprints.size() && !WHOLE.containsKey(settlement.kind())) {
                if (rings.size() <= ring) {
                    mark("清树");
                    rings.add(new Ring(level, footprints.get(ring)));
                    mark("外圈找出口");
                }
                boolean done = rings.get(ring).step(deadline, this);
                mark("外圈整地");
                if (!done) {
                    return false;
                }
                ring++;
            }
            return true;
        }

        /** 这一列在聚落哪块模板占地里：外圈整地不动这些列。 */
        @Override
        public boolean inside(int x, int z) {
            for (BoundingBox box : footprints) {
                if (x >= box.minX() && x <= box.maxX() && z >= box.minZ() && z <= box.maxZ()) {
                    return true;
                }
            }
            return false;
        }

        /** 这一格是模板自己的格子：清树不碰、也不顺着它找树（模板里的原木墙）。 */
        @Override
        public boolean inside(int x, int y, int z) {
            for (BoundingBox box : footprints) {
                if (box.isInside(x, y, z)) {
                    return true;
                }
            }
            return false;
        }

        /** 这一列清树往下看到哪一格为止（不含）：占地里的列到模板顶，外面的不限。 */
        private int top(int x, int z) {
            int top = Integer.MIN_VALUE;
            for (BoundingBox box : footprints) {
                if (x >= box.minX() && x <= box.maxX() && z >= box.minZ() && z <= box.maxZ()) {
                    top = Math.max(top, box.maxY());
                }
            }
            return top;
        }
    }

    @FunctionalInterface
    private interface Own {
        boolean inside(int x, int z);
    }

    /** 模板自己的格子（三维）。 */
    @FunctionalInterface
    private interface Template {
        boolean inside(int x, int y, int z);
    }

    // ---- 清树 ----

    /** 一列从顶往下第一格树（原木或天然树叶，不算模板自己的格子）；先碰到别的实心东西、或到了 floor 就没有。 */
    private static BlockPos findTree(ServerLevel level, int x, int z, int floor, Template own) {
        if (!has(level, x, z)) {
            return null;
        }
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int top = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
        for (int y = top; y > Math.max(Math.max(level.getMinY(), top - TREE_DEPTH), floor); y--) {
            if (own.inside(x, y, z)) {
                return null;
            }
            BlockState state = level.getBlockState(pos.set(x, y, z));
            if (state.is(BlockTags.LOGS) || natural(state)) {
                return pos.immutable();
            } else if (!state.isAir() && !state.canBeReplaced()) {
                return null;
            }
        }
        return null;
    }

    /** 自然长的树叶：不持久（模板里的、玩家放的都是持久的）。 */
    static boolean natural(BlockState state) {
        return state.is(BlockTags.LEAVES) && state.hasProperty(LeavesBlock.PERSISTENT) && !state.getValue(LeavesBlock.PERSISTENT);
    }

    /**
     * 一棵树分步找全，不动世界：每推一步只看一格的邻格（连成片的林子一次找全一刻要十几毫秒）。
     * 从树叶起顺 distance 往小走到原木；原木 26 邻连成树干和枝；再往外把连不到别的原木的树叶一并算上。
     * 模板自己的格子不算、也不顺着它找。找不到原木的一团树叶只清走过的那些。
     */
    private static final class Feller {
        private final long start;
        private final Template own;
        private final LongOpenHashSet removed = new LongOpenHashSet();
        private final LongOpenHashSet seen = new LongOpenHashSet();
        private final LongArrayFIFOQueue loose = new LongArrayFIFOQueue();
        private final LongArrayFIFOQueue logs = new LongArrayFIFOQueue();
        private final LongArrayFIFOQueue crown = new LongArrayFIFOQueue();
        /** 树干已经找全，砍掉的格子都进了 crown。 */
        private boolean trunkDone;

        Feller(ServerLevel level, BlockPos at, Template own) {
            this.start = at.asLong();
            this.own = own;
            BlockState first = level.getBlockState(at);
            if (first.is(BlockTags.LOGS)) {
                removed.add(start);
                logs.enqueue(start);
            } else if (natural(first)) {
                seen.add(start);
                loose.enqueue(start);
            }
        }

        /** 推一小步；找全了返回真。 */
        boolean advance(ServerLevel level) {
            if (removed.size() >= TREE_CAP) {
                return true;
            }
            if (!loose.isEmpty() && seen.size() < TREE_CAP) {
                long at = loose.dequeueLong();
                removed.add(at);
                int distance = distanceOf(level, at);
                for (Direction side : Direction.values()) {
                    long next = BlockPos.offset(at, side);
                    if (seen.contains(next) || !usable(level, next)) {
                        continue;
                    }
                    BlockState state = level.getBlockState(BlockPos.of(next));
                    if (state.is(BlockTags.LOGS)) {
                        if (removed.add(next)) {
                            logs.enqueue(next);
                        }
                    } else if (natural(state) && state.getValue(LeavesBlock.DISTANCE) < distance) {
                        // 只往更小的走，通到自己的树干为止。一样大的也走，会顺着叠在一起的树冠漫过整片林子，
                        // 漫到 TREE_CAP 停下时树叶没了、树干还没轮到，留下一排光杆。
                        seen.add(next);
                        loose.enqueue(next);
                    }
                }
                return false;
            }
            loose.clear();
            if (!logs.isEmpty()) {
                long at = logs.dequeueLong();
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dy = -1; dy <= 1; dy++) {
                        for (int dz = -1; dz <= 1; dz++) {
                            long next = BlockPos.offset(at, dx, dy, dz);
                            if (!removed.contains(next) && usable(level, next)
                                    && level.getBlockState(BlockPos.of(next)).is(BlockTags.LOGS)) {
                                removed.add(next);
                                logs.enqueue(next);
                            }
                        }
                    }
                }
                return false;
            }
            if (!trunkDone) {
                // 树干找全了：砍掉的原木和上面走过的树叶，每一格的六个邻格都要查还连不连得住。
                trunkDone = true;
                for (long at : removed) {
                    crown.enqueue(at);
                }
                return false;
            }
            if (!crown.isEmpty()) {
                long at = crown.dequeueLong();
                for (Direction side : Direction.values()) {
                    long next = BlockPos.offset(at, side);
                    if (removed.contains(next) || !usable(level, next)) {
                        continue;
                    }
                    BlockState state = level.getBlockState(BlockPos.of(next));
                    if (natural(state) && !held(level, next, state.getValue(LeavesBlock.DISTANCE))) {
                        removed.add(next);
                        crown.enqueue(next);
                    }
                }
                return false;
            }
            if (removed.isEmpty()) {
                removed.add(start);
            }
            return true;
        }

        /**
         * 这格树叶还连得住：有一格留下的邻格 distance 比它小（原木算 0）。每格都往小走，走得到头就一定到了留下的原木。
         * 不按「比砍掉的那格正好大一」认：两棵树冠叠着时，distance 只在各自生成那会儿算，邻格能差两级，那样认会漏下几格浮叶。
         * 没载入的邻格当它连得住。
         */
        private boolean held(ServerLevel level, long leaf, int distance) {
            for (Direction side : Direction.values()) {
                long next = BlockPos.offset(leaf, side);
                if (!has(level, BlockPos.getX(next), BlockPos.getZ(next))) {
                    return true;
                }
                if (removed.contains(next) || !usable(level, next)) {
                    continue;
                }
                BlockState state = level.getBlockState(BlockPos.of(next));
                if (state.is(BlockTags.LOGS) || natural(state) && state.getValue(LeavesBlock.DISTANCE) < distance) {
                    return true;
                }
            }
            return false;
        }

        private boolean usable(ServerLevel level, long at) {
            int x = BlockPos.getX(at);
            int z = BlockPos.getZ(at);
            return has(level, x, z) && !own.inside(x, BlockPos.getY(at), z);
        }
    }

    /** 清掉找全的一格：模板自己的格子、带方块实体的、已经不是树的都不动；区块不在了也不动，去读会当场同步加载（12-11 实测卡 156 ms）。 */
    private static void clearTreeCell(ServerLevel level, long packed, Template own) {
        BlockPos pos = BlockPos.of(packed);
        if (!has(level, pos.getX(), pos.getZ())) {
            return;
        }
        if (own.inside(pos.getX(), pos.getY(), pos.getZ()) || level.getBlockEntity(pos) != null) {
            return;
        }
        BlockState state = level.getBlockState(pos);
        if (state.is(BlockTags.LOGS) || natural(state)) {
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), FLAGS);
            dropHangers(level, pos, own);
        }
    }

    /** 清格子不通知邻格，靠它站着、挂着的东西（树冠上的雪、树干上的藤）不会自己掉，跟着清掉；藤一路往下查。 */
    private static void dropHangers(ServerLevel level, BlockPos cleared, Template own) {
        it.unimi.dsi.fastutil.longs.LongArrayList open = new it.unimi.dsi.fastutil.longs.LongArrayList();
        open.add(cleared.asLong());
        while (!open.isEmpty()) {
            BlockPos from = BlockPos.of(open.removeLong(open.size() - 1));
            for (Direction side : Direction.values()) {
                BlockPos at = from.relative(side);
                if (own.inside(at.getX(), at.getY(), at.getZ()) || !has(level, at.getX(), at.getZ())) {
                    continue;
                }
                BlockState state = level.getBlockState(at);
                if (!state.is(Blocks.SNOW) && !state.is(Blocks.VINE)) {
                    continue;
                }
                // 站不站得住要看它的四邻，四邻没载入的先留着，不为它去加载区块。
                if (has(level, at.getX() - 1, at.getZ()) && has(level, at.getX() + 1, at.getZ()) && has(level, at.getX(), at.getZ() - 1)
                        && has(level, at.getX(), at.getZ() + 1) && !state.canSurvive(level, at)) {
                    level.setBlock(at, Blocks.AIR.defaultBlockState(), FLAGS);
                    open.add(at.asLong());
                }
            }
        }
    }

    private static int distanceOf(ServerLevel level, long at) {
        BlockState state = level.getBlockState(BlockPos.of(at));
        return natural(state) ? state.getValue(LeavesBlock.DISTANCE) : 0;
    }

    // ---- 外圈：出口平地、边上接坡 ----

    /**
     * 一块模板占地的外圈，从占地边往外一格一格做。出口（占地边上地面层上方能走过去的格子：门、栅栏门、空着的）外
     * apron_depth 格、两侧各 apron_half_width 格削平或垫平到地基那层、头上清两格；别处边上 edge_blend 格向原地面渐接，
     * 高差超过 cliff 的是崖，不硬接。
     */
    private static final class Ring {
        private final ServerLevel level;
        private final BoundingBox box;
        private final int floor;
        private final LongOpenHashSet exits = new LongOpenHashSet();
        private final List<long[]> cells = new ArrayList<>();
        private int cursor;

        /** 找出口走到第几列（x）；布外圈走到第几圈。都分步做，每步查时间（12-10 整仓实测一次做完一刻 4.75 ms CPU）。 */
        private int exitColumn;
        private int laid;

        Ring(ServerLevel level, BoundingBox box) {
            this.level = level;
            this.box = box;
            this.floor = box.minY();
            this.exitColumn = box.minX();
        }

        /** 占地边上一列 x：地面层上方能走过去的格子记成出口。 */
        private void findExits(int x) {
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            // 只走四条边：中间的列不可能是出口。
            int step = x == box.minX() || x == box.maxX() ? 1 : Math.max(1, box.maxZ() - box.minZ());
            for (int z = box.minZ(); z <= box.maxZ(); z += step) {
                if (!has(level, x, z)) {
                    continue;
                }
                BlockState feet = level.getBlockState(pos.set(x, floor + 1, z));
                BlockState head = level.getBlockState(pos.set(x, floor + 2, z));
                boolean door = feet.getBlock() instanceof DoorBlock && feet.getValue(DoorBlock.HALF) == DoubleBlockHalf.LOWER;
                boolean gate = feet.getBlock() instanceof FenceGateBlock;
                boolean open = feet.getCollisionShape(level, pos.set(x, floor + 1, z)).isEmpty()
                        && head.getCollisionShape(level, pos.set(x, floor + 2, z)).isEmpty();
                BlockState ground = level.getBlockState(pos.set(x, floor, z));
                if ((door || gate || open) && !ground.getCollisionShape(level, pos).isEmpty()) {
                    exits.add(BlockPos.asLong(x, 0, z));
                }
            }
        }

        /** 外圈第 distance 圈：只走外框上的格子（原来每圈扫整块方框再用集合去重，占地大时一刻几毫秒）。 */
        private void layOut(int distance) {
            int minX = box.minX() - distance;
            int maxX = box.maxX() + distance;
            int minZ = box.minZ() - distance;
            int maxZ = box.maxZ() + distance;
            for (int x = minX; x <= maxX; x++) {
                add(x, minZ, distance);
                add(x, maxZ, distance);
            }
            for (int z = minZ + 1; z < maxZ; z++) {
                add(minX, z, distance);
                add(maxX, z, distance);
            }
        }

        private void add(int x, int z, int distance) {
            cells.add(new long[] {x, z, distance, apron(x, z, distance) ? 1 : 0});
        }

        /** 外圈这一格在不在某个出口前的平地里。 */
        private boolean apron(int x, int z, int distance) {
            return distance <= GroundSettings.current().apronDepth() && front(x, z);
        }

        boolean step(long deadline, Own own) {
            GroundSettings settings = GroundSettings.current();
            while (exitColumn <= box.maxX()) {
                if (System.nanoTime() >= deadline) {
                    return false;
                }
                findExits(exitColumn++);
            }
            int reach = settings.apronDepth() + settings.edgeBlend();
            while (laid < reach) {
                if (System.nanoTime() >= deadline) {
                    return false;
                }
                layOut(++laid);
            }
            while (cursor < cells.size()) {
                if (System.nanoTime() >= deadline) {
                    return false;
                }
                long[] cell = cells.get(cursor++);
                int x = (int) cell[0];
                int z = (int) cell[1];
                int distance = (int) cell[2];
                if (own.inside(x, z)) {
                    continue;
                }
                if (cell[3] == 1) {
                    shape(level, x, z, floor, own, true);
                    continue;
                }
                // 出口正前方的平地外面从平地边起算，别处从占地边起算；接 edge_blend 格。
                int step = front(x, z) ? distance - settings.apronDepth() : distance;
                if (step < 1 || step > settings.edgeBlend()) {
                    continue;
                }
                int natural = ground(level, x, z);
                if (natural == Integer.MIN_VALUE || Math.abs(natural - floor) > settings.blendLimit()) {
                    continue;
                }
                int target = floor + Math.round((natural - floor) * (float) step / (settings.edgeBlend() + 1));
                shape(level, x, z, target, own, false);
            }
            return true;
        }

        /** 这一格在某个出口正前方（含两侧 apron_half_width 格）的延长线上。 */
        private boolean front(int x, int z) {
            int edgeX = Math.clamp(x, box.minX(), box.maxX());
            int edgeZ = Math.clamp(z, box.minZ(), box.maxZ());
            if (edgeX != x && edgeZ != z) {
                return false;
            }
            boolean alongX = edgeZ != z;
            int half = GroundSettings.current().apronHalf();
            for (int side = -half; side <= half; side++) {
                if (exits.contains(BlockPos.asLong(alongX ? edgeX + side : edgeX, 0, alongX ? edgeZ : edgeZ + side))) {
                    return true;
                }
            }
            return false;
        }
    }

    /** 一列的原地面：从地表往下跳过树、草、雪层，第一格有碰撞的高度；是水面或没载入返回最小值。 */
    static int ground(ServerLevel level, int x, int z) {
        if (!has(level, x, z)) {
            return Integer.MIN_VALUE;
        }
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int top = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
        for (int y = top; y > level.getMinY(); y--) {
            BlockState state = level.getBlockState(pos.set(x, y, z));
            if (!state.getFluidState().isEmpty()) {
                return Integer.MIN_VALUE;
            }
            if (state.is(BlockTags.LOGS) || state.is(BlockTags.LEAVES) || state.canBeReplaced()) {
                continue;
            }
            // 土路、耕地这类不满一格的也算地面。
            if (!state.getCollisionShape(level, pos).isEmpty()) {
                return y;
            }
        }
        return Integer.MIN_VALUE;
    }

    /**
     * 把一列整到地面高 floor：高了削（连上面的草木），低了垫；新地面沿用这一列原来的地皮，垫进去的用同类土石。
     * headroom 为真时把头上两格清空（出口前要能走）。带方块实体的格子不动。
     */
    static void shape(ServerLevel level, int x, int z, int floor, Own own, boolean headroom) {
        if (own.inside(x, z)) {
            return;
        }
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int natural = ground(level, x, z);
        if (natural == Integer.MIN_VALUE) {
            return;
        }
        BlockState skin = level.getBlockState(pos.set(x, natural, z));
        if (natural > floor) {
            int top = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
            for (int y = top; y > floor; y--) {
                remove(level, pos.set(x, y, z));
            }
        } else if (headroom) {
            for (int y = floor + 1; y <= floor + 2; y++) {
                remove(level, pos.set(x, y, z));
            }
        }
        BlockState soil = HousePiece.soil(skin);
        for (int y = natural + 1; y < floor; y++) {
            put(level, pos.set(x, y, z), soil);
        }
        if (floor != natural) {
            put(level, pos.set(x, floor, z), skin.is(BlockTags.BASE_STONE_OVERWORLD) ? soil : skin);
        }
    }

    private static void remove(ServerLevel level, BlockPos pos) {
        if (!level.getBlockState(pos).isAir() && level.getBlockEntity(pos) == null) {
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), FLAGS);
        }
    }

    private static void put(ServerLevel level, BlockPos pos, BlockState state) {
        if (level.getBlockEntity(pos) == null) {
            level.setBlock(pos, state, FLAGS);
        }
    }

    // ---- 存档：整完的聚落 ----

    /** 每个维度一份：整完地的聚落编号。重进世界不再整。 */
    static final class Ledger extends SavedData {
        static final Codec<Ledger> CODEC = Codec.STRING.listOf().xmap(Ledger::new, ledger -> List.copyOf(ledger.done));
        static final SavedDataType<Ledger> TYPE = new SavedDataType<>(
                Identifier.fromNamespaceAndPath(WildHousesMod.MOD_ID, "groundwork"), Ledger::new, CODEC, null);
        /** 整片清树的聚落做到一半时，清过的区块也记在里头：聚落编号、这个记号、区块坐标。全做完就只剩聚落编号。 */
        static final String TILE = "#";
        private final Set<String> done = new LinkedHashSet<>();

        private Ledger() {}

        private Ledger(List<String> saved) {
            done.addAll(saved);
        }

        static Ledger of(ServerLevel level) {
            return level.getDataStorage().computeIfAbsent(TYPE);
        }

        boolean done(String id) {
            return done.contains(id);
        }

        /** 整座做完了，一块块的记号不用再留。 */
        void dropTiles(String id) {
            String prefix = id + TILE;
            if (done.removeIf(entry -> entry.startsWith(prefix))) {
                setDirty();
            }
        }

        void finish(String id) {
            if (done.add(id)) {
                setDirty();
            }
        }
    }
}
