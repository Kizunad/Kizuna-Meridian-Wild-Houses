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
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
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
    /** 树根垫的土一团最多这么多格。 */
    private static final int ROOT_SOIL = 12;
    /** 清树外圈边上的一棵树，树干、树冠再往外最多伸这么多格：这一圈的区块也要载入着才动工，不然砍一半。 */
    private static final int TREE_SPAN = 8;
    private static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_SUPPRESS_DROPS | Block.UPDATE_KNOWN_SHAPE;

    private static final Map<ServerLevel, Set<String>> WAITING = new WeakHashMap<>();
    /** 整完地还没补发光照的区块。 */
    private static final java.util.SequencedSet<Relight> UNLIT = new LinkedHashSet<>();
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
    /** 这一刻记下的各段：名字、用时。只存数，真超时了才拼成字：头一回 String.format 要现载一串类，这笔钱会算进整地自己的账。 */
    private static final String[] MARK_NAMES = new String[32];
    private static final long[] MARK_NANOS = new long[MARK_NAMES.length];
    private static int marks;
    /** 清零以来最慢那一刻的分段和采样栈，测试报红时附上；同样只存数。 */
    private static final String[] WORST_NAMES = new String[MARK_NAMES.length];
    private static final long[] WORST_NANOS = new long[MARK_NAMES.length];
    private static int worstMarks;
    private static String worstStacks = "";
    /** 开服后头一座聚落开工的那一刻记过账没有：现载类全落在这一刻，每次开服记一行。 */
    private static boolean opened;

    /** 查超时用：上一次 mark（或这一刻开头）到现在这一段算 what 的，只记半毫秒以上的段。 */
    private static void mark(String what) {
        long now = cpu();
        long used = now - markCpu;
        markCpu = now;
        if (used >= 500_000L && marks < MARK_NAMES.length) {
            MARK_NAMES[marks] = what;
            MARK_NANOS[marks++] = used;
        }
    }

    private static String marked(String[] names, long[] nanos, int count) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < count; i++) {
            text.append(names[i]).append(' ').append(String.format("%.2f", nanos[i] / 1e6)).append(" ms；");
        }
        return text.toString();
    }

    /**
     * 开服时在后台走一遍开活要用的容器和算法，不碰世界。光把类载进来不够：{@code LongArrayList} 的构造器才牵出 {@code LongArrays}，
     * 字符串拼接、布外圈也是头一回走到才现造类，不预演就全落在第一座聚落开活的那一刻。
     */
    static void rehearse() {
        BoundingBox box = new BoundingBox(0, 0, 0, 8, 8, 8);
        var house = new dev.kizuna.meridian.wildhouses.api.WildHouse("rehearsal", box, new BlockPos(4, 1, 0), Direction.NORTH, false);
        var settlement = new WildSettlement("rehearsal", Identifier.fromNamespaceAndPath(WildHousesMod.MOD_ID, "rehearsal"),
                BlockPos.ZERO, box, List.of(house));
        area(settlement);
        whole(settlement);
        sweeps(settlement, ForeignLeaves.areas(settlement));
        tile(settlement.id(), new ChunkPos(0, 0));
        new Ring(null, box, 0, null, true).layOut(1);

        var set = new LongOpenHashSet();
        var queue = new LongArrayFIFOQueue();
        var list = new it.unimi.dsi.fastutil.longs.LongArrayList();
        for (int i = 0; i < 64; i++) {
            set.add(i);
            queue.enqueue(i);
            list.add(i);
        }
        list.addAll(set);
        for (long at : set) {
            list.add(at);
        }
        while (!queue.isEmpty()) {
            queue.dequeueLong();
        }
        queue.clear();
        list.removeLong(list.size() - 1);
        var held = new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<it.unimi.dsi.fastutil.longs.LongArrayList>();
        held.put(0, new it.unimi.dsi.fastutil.longs.LongArrayList(list));
        held.remove(0);
        var left = new java.util.BitSet();
        left.set(0, 4);
        left.nextSetBit(0);
        left.clear(0);
    }

    /**
     * 开服完、还没人进来时在主线程走一遍补光：原版等光照的那几个 lambda 头一回走到才现造，一次要三四毫秒，
     * 不先走就落在头一座聚落整完的那一刻。这时没有玩家，什么也不会发出去。
     */
    public static void rehearseLight(MinecraftServer server) {
        new Relight(server.overworld(), new ChunkPos(0, 0)).afterLight(server);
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
            if (area(level, settlement).intersects(column) && !ledger.done(settlement.id())) {
                WAITING.computeIfAbsent(level, key -> new LinkedHashSet<>()).add(settlement.id());
            }
        }
    }

    /** 每刻服务端跑完时调：按时间限推进整地。 */
    public static void tick(MinecraftServer server) {
        // 类还在后台预载时先不开工：头一回载类一刻要 8 ms（12-07 实测）。
        if (RUNNING.isEmpty() && WAITING.isEmpty() && UNLIT.isEmpty() || !ClassWarmup.ready()) {
            return;
        }
        long began = System.nanoTime();
        long beganCpu = cpu();
        markCpu = beganCpu;
        marks = 0;
        boolean opening = false;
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
                } else if (whole(settlement.get()) || loaded(level, area(level, settlement.get()))) {
                    // 整片清树的一小块一小块做，哪块载入做哪块，不用等齐。
                    iterator.remove();
                    if (GrandStructure.of(level, settlement.get().kind()).isPresent()) {
                        // 大件落的时候自己接过坡了，不整地。
                        finish(level, settlement.get());
                        continue;
                    }
                    mark("等区块");
                    RUNNING.add(new Job(level, settlement.get()));
                    opening = true;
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
                if (!whole(job.settlement)) {
                    relight(job.level, job.area);
                }
                mark("记账");
            }
        }
        while (!UNLIT.isEmpty() && System.nanoTime() < deadline) {
            Relight next = UNLIT.removeFirst();
            if (has(next.level, next.pos.getMinBlockX(), next.pos.getMinBlockZ())) {
                next.afterLight(server);
            }
            mark("补光");
        }
        long used = System.nanoTime() - began;
        long usedCpu = cpu() - beganCpu;
        String stacks = SlowTickSampler.close();
        if (opening && !opened) {
            opened = true;
            LOGGER.info("头一座聚落开工那一刻：{} ms CPU（墙钟 {} ms）", String.format("%.2f", usedCpu / 1e6), String.format("%.2f", used / 1e6));
        }
        if (usedCpu > 2 * GroundSettings.current().tickMillis() * 1_000_000L) {
            // 开发环境另附主线程调用栈采样，直接指到慢在哪个调用上。
            mark("其余");
            LOGGER.warn("整地一刻超时：用了 {} ms CPU（墙钟 {} ms）；分段：{}{}", String.format("%.2f", usedCpu / 1e6),
                    String.format("%.2f", used / 1e6), marked(MARK_NAMES, MARK_NANOS, marks), stacks.isEmpty() ? "" : "\n" + stacks);
        }
        worstNanos = Math.max(worstNanos, used);
        if (usedCpu > worstCpuNanos) {
            worstCpuNanos = usedCpu;
            System.arraycopy(MARK_NAMES, 0, WORST_NAMES, 0, marks);
            System.arraycopy(MARK_NANOS, 0, WORST_NANOS, 0, marks);
            worstMarks = marks;
            worstStacks = stacks;
        }
        totalNanos += used;
        ticks++;
    }

    /** 关服时清掉内存里的活（没做完的下次载入时从头再做，整地本身重做无害）。 */
    public static void clear() {
        RUNNING.clear();
        WAITING.clear();
        UNLIT.clear();
        opened = false;
    }

    private static boolean running(ServerLevel level, String id) {
        for (Job job : RUNNING) {
            if (job.level == level && job.settlement.id().equals(id)) {
                return true;
            }
        }
        return false;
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
                if (settlement.isPresent() && !Ledger.of(level).done(id) && loaded(level, area(level, settlement.get()))) {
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

    /** 测试用：清零以来最慢那一刻里半毫秒以上的各段，采到了调用栈的附上。 */
    public static String worstParts() {
        return marked(WORST_NAMES, WORST_NANOS, worstMarks) + (worstStacks.isEmpty() ? "" : "\n" + worstStacks);
    }

    public static void resetStats() {
        worstMarks = 0;
        worstStacks = "";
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

    /** 要等哪一片区块载入：大件太宽，等不到整座都载入，只等有锚点的那几处。 */
    private static BoundingBox area(ServerLevel level, WildSettlement settlement) {
        if (GrandStructure.of(level, settlement.kind()).isEmpty()) {
            return area(settlement);
        }
        var house = settlement.houses().getFirst();
        List<BlockPos> spots = new ArrayList<>();
        spots.add(house.entrance());
        house.anchors().forEach(anchor -> spots.add(anchor.pos()));
        return BoundingBox.encapsulatingPositions(spots).orElseThrow().inflatedBy(TREE_SPAN);
    }

    /** 记下这片连光照得到的一圈，要给看得见的玩家补发光照。 */
    private static void relight(ServerLevel level, BoundingBox box) {
        for (int x = box.minX() - 15 >> 4; x <= box.maxX() + 15 >> 4; x++) {
            for (int z = box.minZ() - 15 >> 4; z <= box.maxZ() + 15 >> 4; z++) {
                UNLIT.add(new Relight(level, new ChunkPos(x, z)));
            }
        }
    }

    /**
     * 把一个区块算好的光照发给看得见它的玩家。区块是连方块带光照一起发的，光照在另一条线程上慢慢算：
     * 刚整完地就发出去的区块带的是旧光照，原版之后只给视野边上的玩家更新光照，近处的指望客户端跟着方块改动自己算，
     * 可那些改动已经在区块里了，客户端不会再算，削低的地就一直是黑的。
     */
    private record Relight(ServerLevel level, ChunkPos pos) implements Runnable {
        /** 等光照线程把这个区块算完，再回主线程补发。 */
        void afterLight(MinecraftServer server) {
            level.getChunkSource().getLightEngine().waitForPendingTasks(pos.x(), pos.z()).thenRunAsync(this, server);
        }

        @Override
        public void run() {
            if (!has(level, pos.getMinBlockX(), pos.getMinBlockZ())) {
                return;
            }
            List<net.minecraft.server.level.ServerPlayer> players = level.getChunkSource().chunkMap.getPlayers(pos, false);
            if (players.isEmpty()) {
                return;
            }
            var packet = new net.minecraft.network.protocol.game.ClientboundLightUpdatePacket(pos, level.getLightEngine(), null, null);
            for (net.minecraft.server.level.ServerPlayer player : players) {
                player.connection.send(packet);
            }
        }
    }

    /** 整座落定：先告诉登记过的内容仓，再记账，中途关服的下回重来。 */
    private static void finish(ServerLevel level, WildSettlement settlement) {
        dev.kizuna.meridian.wildhouses.api.WildSites.settled(level, settlement);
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
        List<BoundingBox> around = new ArrayList<>();
        for (BoundingBox box : footprints) {
            around.add(box.inflatedBy(margin, 0, margin));
        }
        return around;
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
        /** 野外地点的结构；别的聚落为 null。开活在主线程上，这里不用 lambda 和流：头一回要现造类，一刻 13 ms。 */
        private final SiteStructure site;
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
            this.site = SiteStructure.of(level, settlement.kind()).orElse(null);
            List<BoundingBox> all = cut() ? forecourt() : sweeps(settlement, footprints);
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

        /** 嵌在崖里、贴在崖上、立在峰顶、跨在涧上的：山坡都留着。 */
        private boolean cut() {
            return site != null && (site.front() > 0 || site.embed() == SiteStructure.Embed.PEAK || site.embed() == SiteStructure.Embed.GORGE);
        }

        /** 桥：模板的正面朝哪边；不是桥的为 null。 */
        private Direction bridge() {
            return site != null && site.embed() == SiteStructure.Embed.SPAN ? settlement.houses().getFirst().facing() : null;
        }

        /** 要清树的：崖里的只清门前（入口所在一面、占地外几格以内），山上的树留着；贴崖的不清；峰顶、跨涧的和平地上一样清一圈。 */
        private List<BoundingBox> forecourt() {
            if (site.embed() == SiteStructure.Embed.PEAK || site.embed() == SiteStructure.Embed.GORGE) {
                return sweeps(settlement, footprints);
            }
            if (site.embed() == SiteStructure.Embed.LEDGE) {
                return List.of();
            }
            BoundingBox box = settlement.houses().getFirst().bounds();
            net.minecraft.core.Direction out = settlement.houses().getFirst().facing();
            int margin = GroundSettings.current().reach();
            int x = out.getStepX();
            int z = out.getStepZ();
            return List.of(new BoundingBox(x > 0 ? box.maxX() + 1 : x < 0 ? box.minX() - margin : box.minX(), box.minY(),
                    z > 0 ? box.maxZ() + 1 : z < 0 ? box.minZ() - margin : box.minZ(),
                    x < 0 ? box.minX() - 1 : x > 0 ? box.maxX() + margin : box.maxX(), box.maxY(),
                    z < 0 ? box.minZ() - 1 : z > 0 ? box.maxZ() + margin : box.maxZ()));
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
                    relight(level, box);
                    left.clear(footprint);
                    footprint = -1;
                }
            }
            // 整片清树的是世界生成时自己整过地的（镇）：再逐屋接坡会把街面抹歪，外圈不做。
            while (ring < footprints.size() && !WHOLE.containsKey(settlement.kind()) && !cut()) {
                if (rings.size() <= ring) {
                    mark("清树");
                    rings.add(new Ring(level, footprints.get(ring), site == null ? 0 : site.ground(), bridge(), site != null));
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
            if (trunk(state) || natural(state)) {
                return pos.immutable();
            } else if (!state.isAir() && !state.canBeReplaced()) {
                return null;
            }
        }
        return null;
    }

    /** 树干；巨型蘑菇的菌柄、菌盖连成一体，和树干一样整棵认。 */
    static boolean trunk(BlockState state) {
        return state.is(BlockTags.LOGS) || fungus(state);
    }

    private static boolean fungus(BlockState state) {
        return state.is(Blocks.MUSHROOM_STEM) || state.is(Blocks.RED_MUSHROOM_BLOCK) || state.is(Blocks.BROWN_MUSHROOM_BLOCK);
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
        /** 这棵是巨型蘑菇：只顺着蘑菇找，不串到挨着的树上去。 */
        private final boolean mushroom;

        Feller(ServerLevel level, BlockPos at, Template own) {
            this.start = at.asLong();
            this.own = own;
            BlockState first = level.getBlockState(at);
            this.mushroom = fungus(first);
            if (trunk(first)) {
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
                                    && same(level.getBlockState(BlockPos.of(next)))) {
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

        private boolean same(BlockState state) {
            return mushroom ? fungus(state) : state.is(BlockTags.LOGS);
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
        if (trunk(state) || natural(state)) {
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), FLAGS);
            dropHangers(level, pos, own);
            if (state.is(BlockTags.LOGS)) {
                dropRootSoil(level, pos.below(), own);
            }
            bared(level, pos.getX(), pos.getZ());
        }
    }

    /**
     * 雪地里树冠清完了，底下那块没落过雪的地补上雪，不然白地里露出一片片树冠形状的绿草。占地里也补：地下的地点占地大半是露天的野地，
     * 比模板高的树这时才砍；露天的地面、屋面盖上雪，和世界生成收尾那一遍积雪一样。
     */
    private static void bared(ServerLevel level, int x, int z) {
        BlockPos above = new BlockPos(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z), z);
        if (wooded(level, x, z) || !level.getBiome(above).value().shouldSnow(level, above)) {
            return;
        }
        snow(level, x, above.getY() - 1, z, true);
    }

    /**
     * 原版的大树在坡边、崖边会给悬空的那几根树干脚下各垫一块土，树砍了就剩一小团土浮着：树干脚下这团土不挨着别的实心格子就一并清掉。
     * 四棵一组的树干一根根砍，砍到最后一根时才不挨着原木。
     */
    private static void dropRootSoil(ServerLevel level, BlockPos under, Template own) {
        if (!level.getBlockState(under).is(BlockTags.SUBSTRATE_OVERWORLD)) {
            return;
        }
        LongOpenHashSet clump = new LongOpenHashSet();
        LongArrayFIFOQueue open = new LongArrayFIFOQueue();
        clump.add(under.asLong());
        open.enqueue(under.asLong());
        while (!open.isEmpty()) {
            long at = open.dequeueLong();
            for (Direction side : Direction.values()) {
                long next = BlockPos.offset(at, side);
                BlockPos pos = BlockPos.of(next);
                if (clump.contains(next)) {
                    continue;
                }
                if (!has(level, pos.getX(), pos.getZ()) || own.inside(pos.getX(), pos.getY(), pos.getZ())) {
                    return;
                }
                BlockState state = level.getBlockState(pos);
                if (state.is(BlockTags.SUBSTRATE_OVERWORLD)) {
                    // 大过树根能垫出来的，是真地面。
                    if (clump.size() >= ROOT_SOIL) {
                        return;
                    }
                    clump.add(next);
                    open.enqueue(next);
                } else if (!state.isAir() && !state.canBeReplaced() && !natural(state)) {
                    return;
                }
            }
        }
        for (long at : clump) {
            BlockPos pos = BlockPos.of(at);
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), FLAGS);
            BlockState above = level.getBlockState(pos.above());
            // 土上长的草、积的雪跟着走；水不动。
            if (!above.isAir() && above.canBeReplaced() && above.getFluidState().isEmpty()) {
                level.setBlock(pos.above(), Blocks.AIR.defaultBlockState(), FLAGS);
            }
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
        /** 桥只收拾两头，两侧的河沟和岸不动：这是桥的走向；别的为 null，四面都收拾。 */
        private final Direction along;
        /** 独一处的地点：切进高坡的那几面再往外削，一格最多升一格。成村的不削，邻家屋脚会被挖空。 */
        private final boolean alone;
        private final LongOpenHashSet exits = new LongOpenHashSet();
        private final List<long[]> cells = new ArrayList<>();
        private int cursor;

        /** 找出口走到第几列（x）；布外圈走到第几圈。都分步做，每步查时间（12-10 整仓实测一次做完一刻 4.75 ms CPU）。 */
        private int exitColumn;
        private int laid;

        Ring(ServerLevel level, BoundingBox box, int ground, Direction along, boolean alone) {
            this.alone = alone;
            this.along = along;
            this.level = level;
            this.box = box;
            this.floor = box.minY() + ground;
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
            if (along != null && (along.getAxis() == Direction.Axis.X ? z < box.minZ() || z > box.maxZ() : x < box.minX() || x > box.maxX())) {
                return;
            }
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
            int reach = settings.apronDepth() + (alone ? Math.max(settings.edgeBlend(), settings.blendLimit()) : settings.edgeBlend());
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
                if (distance <= settings.apronDepth() + settings.edgeBlend()) {
                    crust(level, x, z);
                }
                if (cell[3] == 1) {
                    shape(level, x, z, floor, own, true);
                    continue;
                }
                // 出口正前方的平地外面从平地边起算，别处从占地边起算；接 edge_blend 格。
                int step = front(x, z) ? distance - settings.apronDepth() : distance;
                if (step < 1 || step > settings.edgeBlend() && !alone) {
                    continue;
                }
                int natural = ground(level, x, z);
                if (natural == Integer.MIN_VALUE || Math.abs(natural - floor) > settings.blendLimit()) {
                    continue;
                }
                int from = edge(x, z, natural);
                int target = step > settings.edgeBlend() ? natural : from + Math.round((natural - from) * (float) step / (settings.edgeBlend() + 1));
                if (alone && target > from + step) {
                    target = from + step;
                }
                // 清树的圈子外头只削露天的土坡，长着树的列留着，不然树冠悬空。
                if (step > settings.edgeBlend() && (target == natural || wooded(level, x, z))) {
                    continue;
                }
                shape(level, x, z, target, own, false);
            }
            return true;
        }

        /**
         * 接坡从多高起：一般是地基那层。有地下部分的，占地里比地基高的土留着没削，就从最近那格占地边上的土面起，
         * 不然占地外头削低了、里头还高着，沿边夹出一道沟。只在原地面也高的时候抬，不往上堆。
         */
        private int edge(int x, int z, int natural) {
            if (floor == box.minY() || natural <= floor) {
                return floor;
            }
            return Math.min(natural, banked(Math.clamp(x, box.minX(), box.maxX()), Math.clamp(z, box.minZ(), box.maxZ())));
        }

        /** 占地边上这一列从地基往上连着堆了多高的土石。屋檐、院墙不算土：照着它们抬，院子外头会围一圈直坎。 */
        private int banked(int x, int z) {
            int y = floor;
            if (has(level, x, z)) {
                BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
                while (y < level.getMaxY() && level.getBlockState(pos.set(x, y + 1, z)).is(BlockTags.OVERWORLD_CARVER_REPLACEABLES)) {
                    y++;
                }
            }
            return y;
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

    /** 这一列最高的一格是不是树。 */
    private static boolean wooded(ServerLevel level, int x, int z) {
        BlockState top = level.getBlockState(new BlockPos(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) - 1, z));
        return trunk(top) || top.is(BlockTags.LEAVES);
    }

    /** 岩浆池贴着屋子会把木头点着：外圈里露天的岩浆整列换成石头，池子别处不动。 */
    private static void crust(ServerLevel level, int x, int z) {
        if (!has(level, x, z)) {
            return;
        }
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
        while (y > level.getMinY() && level.getBlockState(pos.set(x, y, z)).is(Blocks.LAVA)) {
            put(level, pos, Blocks.STONE.defaultBlockState());
            y--;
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
            if (trunk(state) || state.is(BlockTags.LEAVES) || state.canBeReplaced()) {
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
        boolean snowy = level.getBlockState(pos.set(x, natural + 1, z)).is(Blocks.SNOW);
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
        snow(level, x, floor, z, snowy);
    }

    /**
     * 雪地里整过的一列把雪盖回去。草皮记着自己顶上有没有雪，记错了会画成没染色的灰草，跟着顶上那格改对。
     */
    private static void snow(ServerLevel level, int x, int floor, int z, boolean snowy) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, floor + 1, z);
        BlockState cover = Blocks.SNOW.defaultBlockState();
        if (snowy && level.getBlockState(pos).isAir() && cover.canSurvive(level, pos)) {
            put(level, pos, cover);
        }
        boolean covered = level.getBlockState(pos).is(BlockTags.SNOW);
        BlockState ground = level.getBlockState(pos.set(x, floor, z));
        if (ground.hasProperty(BlockStateProperties.SNOWY) && ground.getValue(BlockStateProperties.SNOWY) != covered) {
            put(level, pos, ground.setValue(BlockStateProperties.SNOWY, covered));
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
