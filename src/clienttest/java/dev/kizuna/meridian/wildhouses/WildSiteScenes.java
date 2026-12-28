package dev.kizuna.meridian.wildhouses;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.kizuna.meridian.wildhouses.api.WildHouse;
import dev.kizuna.meridian.wildhouses.api.WildSettlement;
import dev.kizuna.meridian.wildhouses.api.WildSettlements;
import dev.kizuna.meridian.wildhouses.world.SettlementGroundwork;
import dev.kizuna.meridian.wildhouses.world.SiteStructure;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.configurations.FeatureConfiguration;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.slf4j.LoggerFactory;

/**
 * 野外地点实拍（{@code -PwildSites=} 列出名字才跑）：真实地形的世界里从出生点往外找最近一个放得下它的区块，
 * 像 {@code /place structure} 那样落下（稀少的几类靠定位要生成几万个区块），等它整完地，白天录一段（带 {@code -PwildSitesNight} 时夜里再录一段）：
 * 第三人称按着前进键从二十来格外沿着走得通的路走到最里头，再绕着它转一圈。洞里、地下的只录白天。帧存成 JPEG，相邻两帧差 {@link #EVERY} 刻。
 *
 * <p>普查（带 {@code -PwildSitesCensus}）：不走也不转，每处只拍两张截图；{@code -PwildSites=all} 是结构集里登记着的全部。
 * 出图目录里两张都有的跳过，中途停了照原样再跑一趟就接着拍。
 */
public final class WildSiteScenes implements FabricClientGameTest {
    static final String PROPERTY = "meridian.wildhouses.sites";
    private static final int WIDTH = 960;
    private static final int HEIGHT = 540;
    private static final int DISTANCE = 10;
    /** 大件的视距；开头从正面多远平视着走近到多近，走几帧。 */
    private static final int FAR = 15;
    private static final int VISTA_FROM = 170;
    private static final int VISTA_TO = 90;
    private static final int VISTA = 50;
    /** 从出生点往外一圈圈找，隔几个区块看一个，最远这么多圈；一回最多占服务端这么多毫秒。 */
    private static final int SEARCH = 100;
    private static final int STRIDE = 3;
    private static final int SLICE = 200;
    private static final int TIMEOUT = 2400;
    /** 从占地正面往外这么远起步，最多走这么多刻。 */
    private static final int APPROACH = 18;
    /** 走一格最多给这么多刻；这么多刻没往前就算卡住，挪到下一个路点并记一笔。 */
    private static final int PER_BLOCK = 8;
    private static final int STUCK = 40;
    private static final int ORBIT = 64;
    /** 每几刻拍一帧；成片每秒 20 / 这个数 帧，速度照常。 */
    private static final int EVERY = 2;

    private final StringBuilder report = new StringBuilder();
    /** 普查分几趟跑，各写各的报告。 */
    private final long began = System.currentTimeMillis() / 1000;
    /** 普查里先落的占了哪些地：后面的离它们远些，不叠在一起。 */
    private static final int APART = 14;
    private final List<ChunkPos> taken = new ArrayList<>();
    private final Path frames = Path.of(System.getProperty(PROPERTY + ".frames", "sites"));

    @Override
    public void runTest(ClientGameTestContext context) {
        String wanted = System.getProperty(PROPERTY, "");
        if (wanted.isBlank()) {
            return;
        }
        try (var world = context.worldBuilder().setUseConsistentSettings(false)
                .adjustSettings(settings -> settings.setSeed(System.getProperty(PROPERTY + ".seed", "20261223"))).create()) {
            world.getConnection().waitForChunksRender();
            for (String command : List.of("gamerule spawn_mobs false", "gamerule spawn_monsters false", "gamerule advance_time false",
                    "gamerule advance_weather false", "weather clear")) {
                world.getServer().runCommand(command);
            }
            context.runOnClient(client -> {
                client.gui.setScreen(null);
                client.options.renderDistance().set(DISTANCE);
                client.options.autoJump().set(true);
                client.options.broadcastOptions();
                if (!client.gui.hud.isHidden()) {
                    client.gui.hud.toggle();
                }
            });
            boolean census = Boolean.getBoolean(PROPERTY + ".census");
            for (String name : wanted.equals("all") ? listed(world) : List.of(wanted.split(","))) {
                if (census) {
                    look(context, world, name.trim());
                } else {
                    visit(context, world, name.trim());
                }
                write();
            }
        }
        try {
            Files.writeString(Path.of("../clienttest-results.txt"), "success=true\n");
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    private void write() {
        try {
            Files.createDirectories(frames);
            Files.writeString(frames.resolve(Boolean.getBoolean(PROPERTY + ".census") ? "report-" + began + ".txt" : "report.txt"), report.toString());
            Files.writeString(frames.resolve("fps"), Integer.toString(20 / EVERY));
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    /** 结构集里登记着的野外地点，世界里长得出来的就是这些。 */
    private static List<String> listed(TestSingleplayerContext world) {
        return world.getServer().computeOnServer(server -> server.registryAccess().lookupOrThrow(Registries.STRUCTURE_SET).listElements()
                .flatMap(set -> set.value().structures().stream()).map(entry -> entry.structure())
                .filter(structure -> structure.value() instanceof SiteStructure)
                .map(structure -> structure.unwrapKey().orElseThrow().identifier().toString()).distinct().sorted().toList());
    }

    private void visit(ClientGameTestContext context, TestSingleplayerContext world, String name) {
        WildSettlement site = settle(context, world, name);
        if (site == null) {
            return;
        }
        var host = world.getServer();
        var kind = name.contains(":") ? Identifier.parse(name) : WildHousesMod.id(name);
        SiteStructure.Embed embed = embed(world, kind);
        // 占地过百格的大件：看得见全貌才拍得成。
        boolean grand = Math.max(site.bounds().getXSpan(), site.bounds().getZSpan()) > 100;
        context.runOnClient(client -> {
            client.options.renderDistance().set(grand ? FAR : DISTANCE);
            client.options.broadcastOptions();
        });
        boolean inside = embed != SiteStructure.Embed.FLAT && embed != SiteStructure.Embed.SHORE;
        for (boolean night : inside || !Boolean.getBoolean(PROPERTY + ".night") ? new boolean[] {false} : new boolean[] {false, true}) {
            host.runCommand("time set " + (night ? 18000 : 4000));
            film(context, world, kind.getPath() + (night ? "-night" : ""), site, embed);
        }
    }

    /** 找地方、落下、等整完地；没成写进报告，返回空。 */
    private WildSettlement settle(ClientGameTestContext context, TestSingleplayerContext world, String name) {
        // 别的仓放的野外地点写全编号。
        var kind = name.contains(":") ? Identifier.parse(name) : WildHousesMod.id(name);
        var host = world.getServer();
        Optional<BlockPos> located = search(world, kind);
        if (located.isEmpty()) {
            report.append(name).append("：出生点周围 ").append(SEARCH * STRIDE).append(" 个区块里没有放得下的\n");
            return null;
        }
        BlockPos start = located.get();
        host.runCommand("gamemode spectator @a");
        // 先落再过去：真玩时走到跟前结构早在区块里了。人在边上硬落，客户端收不到整块的天光，底下一片全黑。
        put(context, world, kind, start);
        host.runCommand("tp @a " + start.getX() + " 160 " + start.getZ());
        WildSettlement site = null;
        for (int tick = 0; tick < TIMEOUT && site == null; tick++) {
            site = host.computeOnServer(server -> WildSettlements.nearest(server.overworld(), start, kind)
                    .filter(one -> Math.abs(one.center().getX() - start.getX()) < 96 && Math.abs(one.center().getZ() - start.getZ()) < 96)
                    .filter(one -> SettlementGroundwork.done(server.overworld(), one.id()))).orElse(null);
            context.waitTick();
        }
        if (site == null) {
            report.append(name).append("：在 ").append(start.toShortString()).append(" 落下了，但 ").append(TIMEOUT).append(" 刻内没登记、没整完地\n");
            return null;
        }
        describe(world, name, site);
        return site;
    }

    private static SiteStructure.Embed embed(TestSingleplayerContext world, Identifier kind) {
        return world.getServer().computeOnServer(server ->
                structure(server.overworld(), kind).value() instanceof SiteStructure single ? single.embed() : SiteStructure.Embed.FLAT);
    }

    /**
     * 普查一处：第一张在正面斜上方，看它和四周的地接得好不好；第二张露天的在背面斜上方，洞里、地下的在最里头往入口看（给夜视，不然一片黑）。
     */
    private void look(ClientGameTestContext context, TestSingleplayerContext world, String name) {
        var kind = name.contains(":") ? Identifier.parse(name) : WildHousesMod.id(name);
        Path outside = frames.resolve(kind.getPath() + "-1.jpg");
        Path second = frames.resolve(kind.getPath() + "-2.jpg");
        if (Files.exists(outside) && Files.exists(second)) {
            return;
        }
        var host = world.getServer();
        host.runCommand("time set 4000");
        host.runCommand("effect clear @a");
        WildSettlement site = settle(context, world, name);
        if (site != null) {
            SiteStructure.Embed embed = embed(world, kind);
            WildHouse house = site.houses().getFirst();
            var box = site.bounds();
            double midX = (box.minX() + box.maxX() + 1) / 2.0;
            double midZ = (box.minZ() + box.maxZ() + 1) / 2.0;
            double radius = Math.max(box.getXSpan(), box.getZSpan()) * 0.75 + 7;
            double turn = Math.atan2(house.facing().getStepZ(), house.facing().getStepX());
            double eye = site.center().getY() + 4 + radius * 0.35;
            double aim = site.center().getY() + 2;
            context.runOnClient(client -> client.options.setCameraType(CameraType.FIRST_PERSON));
            Vec3 middle = new Vec3(midX, aim, midZ);
            Vec3 front = clearest(world, box, middle, turn + 0.5, radius, eye);
            still(context, world, outside, front.x, front.y, front.z, midX, aim, midZ);
            if (unlit(context, world, name, box, "拍的时候") > 0) {
                // 露天的地方没有天光：等一等再量、再拍一张，看是光还没传到还是一直不亮。
                context.waitTicks(200);
                unlit(context, world, name, box, "再等 200 刻");
                still(context, world, frames.resolve(kind.getPath() + "-lit.jpg"), front.x, front.y, front.z, midX, aim, midZ);
            }
            boolean inside = switch (embed) {
                case CLIFF, LEDGE, UNDER -> true;
                default -> false;
            };
            BlockPos deep = SiteRoute.goal(house);
            BlockPos door = house.entrance();
            if (inside) {
                // 里头一张：站在最里头能站人的地方，朝最空的那面看；入口外头再一张。
                host.runCommand("effect give @a minecraft:night_vision infinite 0 true");
                Vec3[] view = roomiest(world, house, deep, door);
                if (view == null) {
                    // 没有遮着顶的里头（背靠山的龛）：拍背面。
                    Vec3 back = clearest(world, box, middle, turn + Math.PI + 0.5, radius, eye);
                    still(context, world, second, back.x, back.y, back.z, midX, aim, midZ);
                } else {
                    still(context, world, second, view[0].x, view[0].y, view[0].z, view[1].x, view[1].y, view[1].z);
                }
                host.runCommand("effect clear @a");
                // 入口在地底下的（井底、斜道尽头），对着它正上方的地面拍。
                int surface = site.center().getY() + 1;
                if (door.getY() < surface) {
                    door = door.atY(surface);
                }
                Vec3 gate = Vec3.atCenterOf(door);
                BoundingBox near = new BoundingBox(door.getX() - 1, door.getY() - 1, door.getZ() - 1, door.getX() + 1, door.getY() + 2, door.getZ() + 1);
                Vec3 from = clearest(world, near, gate, turn, 8, door.getY() + 4);
                still(context, world, frames.resolve(kind.getPath() + "-3.jpg"), from.x, from.y, from.z, gate.x, gate.y, gate.z);
            } else {
                Vec3 back = clearest(world, box, middle, turn + Math.PI + 0.5, radius, eye);
                still(context, world, second, back.x, back.y, back.z, midX, aim, midZ);
                // 露天的也走近门口拍一张。
                Vec3 gate = Vec3.atCenterOf(door);
                BoundingBox near = new BoundingBox(door.getX() - 1, door.getY() - 1, door.getZ() - 1, door.getX() + 1, door.getY() + 2, door.getZ() + 1);
                Vec3 from = clearest(world, near, gate, turn, 7, door.getY() + 1.5);
                still(context, world, frames.resolve(kind.getPath() + "-3.jpg"), from.x, from.y, from.z, gate.x, gate.y, gate.z);
            }
        }
        // 一趟上百处，看完的区块放掉，不然越攒越多。
        host.runCommand("forceload remove all");
    }

    /**
     * 机位：绕着 aim 从 turn 那个方向左右各偏到六十度、高低三档里挑看得最全的。朝占地里九个点各拉一条线，
     * 叶子、方块都算挡；机位自己在方块里的不要。一样好的取离原方向最近的。
     */
    private static Vec3 clearest(TestSingleplayerContext world, BoundingBox box, Vec3 aim, double turn, double radius, double eye) {
        return world.getServer().computeOnServer(server -> {
            ServerLevel level = server.overworld();
            Vec3 best = null;
            int most = -1;
            for (double lift : new double[] {0, radius * 0.35, radius * 0.8}) {
                for (double off : new double[] {0, 0.25, -0.25, 0.5, -0.5, 0.75, -0.75, 1, -1}) {
                    Vec3 feet = new Vec3(aim.x + Math.cos(turn + off) * radius, eye + lift, aim.z + Math.sin(turn + off) * radius);
                    Vec3 lens = feet.add(0, 1.62, 0);
                    if (!open(level, lens) || lens.y <= level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, Mth.floor(lens.x), Mth.floor(lens.z))) {
                        continue;
                    }
                    int seen = 0;
                    for (double x : new double[] {box.minX() + 0.5, aim.x, box.maxX() + 0.5}) {
                        for (double z : new double[] {box.minZ() + 0.5, aim.z, box.maxZ() + 0.5}) {
                            Vec3 hit = sight(level, lens, new Vec3(x, aim.y, z));
                            // 打在占地里的东西上，看见的就是它自己。
                            seen += box.inflatedBy(1).isInside(BlockPos.containing(hit)) ? 1 : 0;
                        }
                    }
                    if (seen > most) {
                        most = seen;
                        best = feet;
                    }
                }
            }
            return best == null ? new Vec3(aim.x + Math.cos(turn) * radius, eye + radius, aim.z + Math.sin(turn) * radius) : best;
        });
    }

    /** 里头的机位和看的方向：最里头那格四周几格里能站人、镜头不贴墙的，八个方向里看得最远的；都不行返回空。 */
    private static Vec3[] roomiest(TestSingleplayerContext world, WildHouse house, BlockPos deep, BlockPos door) {
        return world.getServer().computeOnServer(server -> {
            ServerLevel level = server.overworld();
            Vec3[] best = {Vec3.atBottomCenterOf(deep).add(0, 0.6, 0), new Vec3(door.getX() + 0.5, deep.getY() + 1.6, door.getZ() + 0.5)};
            double farthest = 0;
            // 先在最里头四周几格找；那里没有遮着顶、站得住人的，就在整个占地里找。
            BoundingBox all = house.bounds();
            for (BoundingBox part : List.of(new BoundingBox(deep.getX() - 4, deep.getY() - 1, deep.getZ() - 4, deep.getX() + 4, deep.getY() + 1, deep.getZ() + 4), all)) {
                if (farthest > 0) {
                    break;
                }
                for (BlockPos at : BlockPos.betweenClosed(part.minX(), part.minY(), part.minZ(), part.maxX(), part.maxY(), part.maxZ())) {
                    Vec3 feet = Vec3.atBottomCenterOf(at);
                    Vec3 lens = feet.add(0, 1.62, 0);
                    if (!house.bounds().isInside(at) || level.canSeeSky(at.above()) || !level.getBlockState(at).getCollisionShape(level, at).isEmpty()
                            || level.getBlockState(at.below()).getCollisionShape(level, at.below()).isEmpty() || !open(level, lens)) {
                        continue;
                    }
                    for (int way = 0; way < 8; way++) {
                        double angle = Math.PI * way / 4;
                        double sum = 0;
                        for (double spread : new double[] {-0.4, 0, 0.4}) {
                            Vec3 to = lens.add(Math.cos(angle + spread) * 24, -2, Math.sin(angle + spread) * 24);
                            sum += Math.min(24, sight(level, lens, to).distanceTo(lens));
                        }
                        if (sum > farthest) {
                            farthest = sum;
                            best = new Vec3[] {feet, lens.add(Math.cos(angle) * 8, -1, Math.sin(angle) * 8)};
                        }
                    }
                }
            }
            return farthest > 0 ? best : null;
        });
    }

    /** 镜头四周半格里没有方块，近处不会切进墙里看穿地层。 */
    private static boolean open(ServerLevel level, Vec3 lens) {
        for (double x : new double[] {-0.4, 0.4}) {
            for (double y : new double[] {-0.3, 0.3}) {
                for (double z : new double[] {-0.4, 0.4}) {
                    BlockState state = level.getBlockState(BlockPos.containing(lens.add(x, y, z)));
                    if (!state.isAir() && !(state.canBeReplaced() && state.getFluidState().isEmpty())) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static Vec3 sight(ServerLevel level, Vec3 from, Vec3 to) {
        return level.clip(new ClipContext(from, to, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, CollisionContext.empty())).getLocation();
    }

    /** 占地连外圈十二格，每列地表上头那一格见天，天光该是满的；返回客户端不满的列数，两端的数都写进报告。 */
    private int unlit(ClientGameTestContext context, TestSingleplayerContext world, String name, BoundingBox box, String when) {
        int server = world.getServer().computeOnServer(host -> dark(host.overworld(), box));
        int client = context.computeOnClient(game -> dark(game.level, box));
        if (server + client > 0) {
            report.append(name).append("：").append(when).append("露天却没满天光的列 服务端 ").append(server).append("、客户端 ").append(client).append('\n');
        }
        return client;
    }

    private static int dark(net.minecraft.world.level.Level level, BoundingBox box) {
        int dark = 0;
        for (int x = box.minX() - 12; x <= box.maxX() + 12; x++) {
            for (int z = box.minZ() - 12; z <= box.maxZ() + 12; z++) {
                BlockPos top = new BlockPos(x, level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z), z);
                dark += level.getBrightness(net.minecraft.world.level.LightLayer.SKY, top) < 15 ? 1 : 0;
            }
        }
        return dark;
    }

    private static void still(ClientGameTestContext context, TestSingleplayerContext world, Path file, double x, double eye, double z,
            double atX, double atY, double atZ) {
        world.getServer().runCommand("gamemode spectator @a");
        world.getServer().runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f", x, eye, z));
        context.waitTicks(20);
        float yaw = (float) Math.toDegrees(Math.atan2(x - atX, atZ - z));
        float pitch = (float) Math.toDegrees(Math.atan2(eye + 1.62 - atY, Math.hypot(atX - x, atZ - z)));
        context.runOnClient(client -> {
            client.gui.setScreen(null);
            client.player.setDeltaMovement(0, 0, 0);
            client.player.snapTo(x, eye, z, yaw, pitch);
            client.player.setYHeadRot(yaw);
        });
        context.waitTicks(5);
        render(world);
        try {
            Files.createDirectories(file.getParent());
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
        context.runOnClient(client -> capture(client, file));
        context.waitTick();
    }

    private static Holder.Reference<Structure> structure(ServerLevel level, Identifier kind) {
        return level.registryAccess().lookupOrThrow(Registries.STRUCTURE).get(kind).orElseThrow();
    }

    private static StructureStart start(ServerLevel level, Identifier kind, ChunkPos chunk) {
        Holder.Reference<Structure> structure = structure(level, kind);
        ChunkGenerator generator = level.getChunkSource().getGenerator();
        return structure.value().generate(structure, level.dimension(), level.registryAccess(), generator, generator.getBiomeSource(),
                level.getChunkSource().randomState(), level.getStructureManager(), level.getSeed(), chunk, 0, level, structure.value().biomes()::contains);
    }

    /** 从出生点往外一圈圈找第一个放得下的区块，返回那个区块的中点。分成小段在服务端跑，不让它停太久。 */
    private Optional<BlockPos> search(TestSingleplayerContext world, Identifier kind) {
        ChunkPos middle = world.getServer().computeOnServer(server -> ChunkPos.containing(server.overworld().getRespawnData().globalPos().pos()));
        List<ChunkPos> order = new ArrayList<>();
        for (int ring = 1; ring <= SEARCH; ring++) {
            for (int x = -ring; x <= ring; x++) {
                for (int z = -ring; z <= ring; z += Math.abs(x) == ring ? 1 : 2 * ring) {
                    order.add(new ChunkPos(middle.x() + x * STRIDE, middle.z() + z * STRIDE));
                }
            }
        }
        int[] next = new int[1];
        long told = System.nanoTime();
        while (next[0] < order.size()) {
            // 找得久的隔一会儿报一声，不然像卡死了。
            if (System.nanoTime() - told > 60_000_000_000L) {
                told = System.nanoTime();
                System.out.println("普查找地方：" + kind + " 看过 " + next[0] + "/" + order.size());
            }
            Optional<BlockPos> found = world.getServer().computeOnServer(server -> {
                long until = System.nanoTime() + SLICE * 1_000_000L;
                while (next[0] < order.size() && System.nanoTime() < until) {
                    ChunkPos chunk = order.get(next[0]++);
                    if (taken.stream().noneMatch(other -> other.getChessboardDistance(chunk) < APART) && suits(server.overworld(), kind, chunk) && start(server.overworld(), kind, chunk).isValid()) {
                        taken.add(chunk);
                        return Optional.of(chunk.getMiddleBlockPosition(0));
                    }
                }
                return Optional.<BlockPos>empty();
            });
            if (found.isPresent()) {
                return found;
            }
        }
        return Optional.empty();
    }

    /** 先看群系再推地形：推一次地形要几毫秒，满世界的海和平原都推一遍就太久了。靠崖靠水的会挪几十格，四周也算。 */
    private static boolean suits(ServerLevel level, Identifier kind, ChunkPos chunk) {
        var biomes = structure(level, kind).value().biomes();
        var source = level.getChunkSource().getGenerator().getBiomeSource();
        var sampler = level.getChunkSource().randomState().sampler();
        BlockPos middle = chunk.getMiddleBlockPosition(80);
        for (int x = -48; x <= 48; x += 24) {
            for (int z = -48; z <= 48; z += 24) {
                if (biomes.contains(source.getNoiseBiome(middle.getX() + x >> 2, middle.getY() >> 2, middle.getZ() + z >> 2, sampler))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 把它落在那个区块：先把占到的区块一个个生成好，再照世界生成那样一个区块一个区块地落。 */
    private static void put(ClientGameTestContext context, TestSingleplayerContext world, Identifier kind, BlockPos at) {
        var host = world.getServer();
        BoundingBox box = host.computeOnServer(server -> start(server.overworld(), kind, ChunkPos.containing(at)).getBoundingBox());
        for (int x = box.minX() - 24 >> 4; x <= box.maxX() + 24 >> 4; x++) {
            for (int z = box.minZ() - 24 >> 4; z <= box.maxZ() + 24 >> 4; z++) {
                int chunkX = x;
                int chunkZ = z;
                host.runOnServer(server -> {
                    server.overworld().setChunkForced(chunkX, chunkZ, true);
                    server.overworld().getChunk(chunkX, chunkZ);
                });
                context.waitTick();
            }
        }
        host.runOnServer(server -> {
            ServerLevel level = server.overworld();
            StructureStart start = start(level, kind, ChunkPos.containing(at));
            List<ChunkPos> chunks = ChunkPos.rangeClosed(ChunkPos.containing(new BlockPos(box.minX(), 0, box.minZ())),
                    ChunkPos.containing(new BlockPos(box.maxX(), 0, box.maxZ()))).toList();
            chunks.forEach(chunk -> start.placeInChunk(level, level.structureManager(), level.getChunkSource().getGenerator(), level.getRandom(),
                            new BoundingBox(chunk.getMinBlockX(), level.getMinY(), chunk.getMinBlockZ(), chunk.getMaxBlockX(), level.getMaxY() + 1,
                                    chunk.getMaxBlockZ()), chunk));
            // 世界生成里结构落下以后还要过一遍结冰积雪；这里是区块生成好才落的，补上这一步，占地里才和真长出来的一样有雪。
            chunks.forEach(chunk -> Feature.FREEZE_TOP_LAYER.place(FeatureConfiguration.NONE, level, level.getChunkSource().getGenerator(),
                    level.getRandom(), new BlockPos(chunk.getMinBlockX(), 0, chunk.getMinBlockZ())));
        });
    }

    private void describe(TestSingleplayerContext world, String name, WildSettlement site) {
        String text = world.getServer().computeOnServer(server -> {
            ServerLevel level = server.overworld();
            var box = site.bounds();
            int low = Integer.MAX_VALUE;
            int high = Integer.MIN_VALUE;
            for (int x = box.minX() - 8; x <= box.maxX() + 8; x += 2) {
                for (int z = box.minZ() - 8; z <= box.maxZ() + 8; z += 2) {
                    if (!box.isInside(x, box.minY(), z)) {
                        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) - 1 - site.center().getY();
                        low = Math.min(low, y);
                        high = Math.max(high, y);
                    }
                }
            }
            // 旁边有没有世界自己长出来的结构：普查是硬落的，会撞上真生成时让得开的。
            java.util.Set<String> beside = new java.util.TreeSet<>();
            ChunkPos.rangeClosed(ChunkPos.containing(new BlockPos(box.minX() - 48, 0, box.minZ() - 48)), ChunkPos.containing(new BlockPos(box.maxX() + 48, 0, box.maxZ() + 48)))
                    .filter(chunk -> level.hasChunk(chunk.x(), chunk.z()))
                    .forEach(chunk -> level.structureManager().startsForStructure(chunk, structure -> true).forEach(start -> beside.add(
                            level.registryAccess().lookupOrThrow(Registries.STRUCTURE).getKey(start.getStructure()) + " " + start.getBoundingBox())));
            BlockPos spawn = level.getRespawnData().globalPos().pos();
            return name + "：" + site.id() + "，群系 " + level.getBiome(site.center()).unwrapKey().map(key -> key.identifier().getPath()).orElse("?")
                    + "，朝 " + site.houses().getFirst().facing() + "，离出生点 " + (int) Math.sqrt(site.center().atY(0).distSqr(spawn.atY(0)))
                    + " 格，外圈八格地面比地基 " + low + "–" + high
                    + (beside.isEmpty() ? "" : "，四十八格内的结构 " + beside) + "\n";
        });
        report.append(text);
    }

    private void film(ClientGameTestContext context, TestSingleplayerContext world, String name, WildSettlement site, SiteStructure.Embed embed) {
        var host = world.getServer();
        WildHouse house = site.houses().getFirst();
        var box = site.bounds();
        Path out = frames.resolve(name);
        try {
            Files.createDirectories(out);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
        double midX = (box.minX() + box.maxX() + 1) / 2.0;
        double midZ = (box.minZ() + box.maxZ() + 1) / 2.0;
        int stepX = house.facing().getStepX();
        int stepZ = house.facing().getStepZ();
        double toX = house.entrance().getX() + 0.5;
        double toZ = house.entrance().getZ() + 0.5;
        // 正对入口的那条线，从占地正面往外退 APPROACH 格。
        double fromX = stepX == 0 ? toX : (stepX > 0 ? box.maxX() + 1 : box.minX()) + stepX * APPROACH;
        double fromZ = stepZ == 0 ? toZ : (stepZ > 0 ? box.maxZ() + 1 : box.minZ()) + stepZ * APPROACH;
        double y = host.computeOnServer(server -> (double) server.overworld().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                (int) Math.floor(fromX), (int) Math.floor(fromZ)));
        // 用生存模式走，爬不上、过不去的才照得出来；摔着不算。
        host.runCommand("gamemode survival @a");
        host.runCommand("effect give @a minecraft:resistance infinite 4 true");
        host.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f facing %.2f %.2f %.2f", fromX, y, fromZ, midX, y + 1.2, midZ));
        context.waitTicks(40);
        render(world);
        context.runOnClient(client -> {
            client.gui.setScreen(null);
            client.player.getAbilities().flying = false;
            client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        });
        context.waitTicks(10);
        int frame = 0;
        boolean grand = Math.max(box.getXSpan(), box.getZSpan()) > 100;
        double aim = site.center().getY() + (grand ? box.maxY() - site.center().getY() : 0) * 0.4 + 2;
        if (grand) {
            frame = vista(context, world, out, site, midX, midZ, aim);
            host.runCommand("gamemode survival @a");
            host.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f facing %.2f %.2f %.2f", fromX, y, fromZ, midX, y + 1.2, midZ));
            context.waitTicks(20);
            context.runOnClient(client -> client.options.setCameraType(CameraType.THIRD_PERSON_BACK));
        }
        BlockPos from = BlockPos.containing(fromX, y, fromZ);
        // 桥要走到对岸，别处走到最里头那个功能点。
        BlockPos goal = embed == SiteStructure.Embed.SPAN
                ? house.entrance().relative(house.facing().getOpposite(), (stepX == 0 ? box.getZSpan() : box.getXSpan()) - 1) : SiteRoute.goal(house);
        // 先按平常一步一格找路，找不到再按轻功一跃两格找（拍的时候给跳跃加成）。
        List<BlockPos> route = host.computeOnServer(server -> SiteRoute.find(server.overworld(), from, goal, 1));
        boolean leaping = route.isEmpty();
        if (leaping) {
            route = host.computeOnServer(server -> SiteRoute.find(server.overworld(), from, goal, 2));
            host.runCommand("effect give @a minecraft:jump_boost 600 1 true");
        }
        List<BlockPos> path = route;
        host.runOnServer(server -> SiteRoute.openDoors(server.overworld(), path));
        int skipped = 0;
        int step = 1;
        int since = 0;
        int budget = path.size() * PER_BLOCK + STUCK;
        boolean jumping = false;
        context.getInput().holdKey(options -> options.keyUp);
        for (int i = 0; i < budget && step < path.size(); i++) {
            BlockPos next = path.get(step);
            boolean there = context.computeOnClient(client -> {
                var player = client.player;
                double dx = next.getX() + 0.5 - player.getX();
                double dz = next.getZ() + 0.5 - player.getZ();
                if (dx * dx + dz * dz > 0.02) {
                    float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
                    player.setYRot(player.getYRot() + net.minecraft.util.Mth.clamp(net.minecraft.util.Mth.wrapDegrees(yaw - player.getYRot()), -30, 30));
                    player.setXRot(12);
                }
                return dx * dx + dz * dz < 0.2 && Math.abs(player.getY() - next.getY()) < 1.1;
            });
            // 爬藤爬梯子：上头那格还没到就按住跳，到了松开。
            boolean up = !there && context.computeOnClient(client -> client.player.onClimbable() && next.getY() > client.player.getY() + 0.1);
            if (up != jumping) {
                if (up) {
                    // 正上方那格只管往上，再往前会从藤上走出去。
                    if (path.get(step - 1).atY(0).equals(next.atY(0))) {
                        context.getInput().releaseKey(options -> options.keyUp);
                    }
                    context.getInput().holdKey(options -> options.keyJump);
                } else {
                    context.getInput().releaseKey(options -> options.keyJump);
                    context.getInput().holdKey(options -> options.keyUp);
                }
                jumping = up;
            }
            if (there) {
                step++;
                since = 0;
            } else if (++since > STUCK) {
                skipped++;
                since = 0;
                host.runCommand("tp @a " + (next.getX() + 0.5) + " " + next.getY() + " " + (next.getZ() + 0.5));
            }
            if (i % EVERY == 0) {
                frame = snap(context, out, frame);
            } else {
                context.waitTick();
            }
        }
        context.getInput().releaseKey(options -> options.keyUp);
        if (jumping) {
            context.getInput().releaseKey(options -> options.keyJump);
        }
        for (int i = 0; i < 20 / EVERY; i++) {
            frame = snap(context, out, frame);
        }
        if (leaping) {
            host.runCommand("effect clear @a minecraft:jump_boost");
        }
        String stopped = path.isEmpty() ? "没有路，没走" : "走了 " + step + "/" + path.size() + " 个路点" + (leaping ? "（要一跃两格）" : "")
                + "，卡住挪了 " + skipped + " 次，停在 " + context.computeOnClient(client -> client.player.blockPosition().toShortString())
                + "，目标 " + goal.toShortString();
        context.runOnClient(client -> client.options.setCameraType(CameraType.FIRST_PERSON));
        host.runCommand("gamemode spectator @a");
        context.waitTicks(5);
        double radius = Math.max(box.getXSpan(), box.getZSpan()) * (grand ? 0.65 : 0.75) + 7;
        int floor = site.center().getY();
        // 靠着山的只在门前半圈转，转到背后就进山里了。
        double sweep = embed == SiteStructure.Embed.CLIFF || embed == SiteStructure.Embed.LEDGE ? Math.PI * 0.8 : Math.TAU;
        double turn = Math.atan2(stepZ, stepX);
        // 水边的再贴着水面转一圈。
        int turns = embed == SiteStructure.Embed.SHORE ? 2 : 1;
        for (int i = 0; i < ORBIT * turns; i++) {
            double eye = i < ORBIT ? floor + 4 + radius * 0.35 : floor + 0.6;
            double part = (double) (i % ORBIT) / ORBIT;
            double angle = turn + (sweep == Math.TAU ? part : part - 0.5) * sweep;
            double x = midX + Math.cos(angle) * radius;
            double z = midZ + Math.sin(angle) * radius;
            float yaw = (float) Math.toDegrees(Math.atan2(x - midX, midZ - z));
            float pitch = (float) Math.toDegrees(Math.atan2(eye + 1.62 - aim, radius));
            context.runOnClient(client -> {
                client.player.setDeltaMovement(0, 0, 0);
                client.player.snapTo(x, eye, z, yaw, pitch);
                client.player.setYHeadRot(yaw);
            });
            if (i == 0) {
                context.waitTicks(10);
                render(world);
            }
            frame = snap(context, out, frame);
        }
        report.append("  ").append(name).append(' ').append(frame).append(" 帧，").append(stopped).append('\n');
        cut(out);
    }

    /** 大件的全貌：在正面远处贴着地平视，慢慢走近。 */
    private int vista(ClientGameTestContext context, TestSingleplayerContext world, Path out, WildSettlement site, double midX, double midZ, double aim) {
        var host = world.getServer();
        var facing = site.houses().getFirst().facing();
        var box = site.bounds();
        double half = (facing.getStepX() == 0 ? box.getZSpan() : box.getXSpan()) / 2.0;
        host.runCommand("gamemode spectator @a");
        context.runOnClient(client -> client.options.setCameraType(CameraType.FIRST_PERSON));
        int frame = 0;
        double eye = Double.NaN;
        for (int i = 0; i < VISTA; i++) {
            double away = half + VISTA_FROM - half / 2 + (VISTA_TO - VISTA_FROM) * (double) i / VISTA;
            double x = midX + facing.getStepX() * away;
            double z = midZ + facing.getStepZ() * away;
            double ground = host.computeOnServer(server -> (double) server.overworld().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    (int) Math.floor(x), (int) Math.floor(z)));
            // 地面高低不平，镜头慢慢跟，不跳。
            eye = Double.isNaN(eye) ? ground + 3 : eye + (ground + 3 - eye) * 0.1;
            double at = eye;
            float yaw = (float) Math.toDegrees(Math.atan2(x - midX, midZ - z));
            float pitch = (float) Math.toDegrees(Math.atan2(at + 1.62 - aim, away));
            context.runOnClient(client -> {
                client.player.setDeltaMovement(0, 0, 0);
                client.player.snapTo(x, at, z, yaw, pitch);
                client.player.setYHeadRot(yaw);
            });
            if (i == 0) {
                context.waitTicks(40);
                render(world);
            }
            frame = snap(context, out, frame);
        }
        return frame;
    }

    /** 一段拍完交给外头的脚本压成片子（{@code -Dmeridian.wildhouses.sites.cut=脚本}），后台跑，不等它；没给就只留帧。 */
    private static void cut(Path out) {
        String script = System.getProperty("meridian.wildhouses.sites.cut", "");
        if (script.isEmpty()) {
            return;
        }
        try {
            new ProcessBuilder("setsid", script, out.toAbsolutePath().toString()).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    private static int snap(ClientGameTestContext context, Path out, int frame) {
        Path file = out.resolve(String.format(Locale.ROOT, "frame-%05d.jpg", frame));
        context.runOnClient(client -> capture(client, file));
        context.waitTick();
        return frame + 1;
    }

    private static void render(TestSingleplayerContext world) {
        try {
            world.getConnection().waitForChunksRender(200);
        } catch (AssertionError timeout) {
            LoggerFactory.getLogger(WildHousesMod.MOD_ID).warn("等区块渲染超时，照拍：{}", timeout.getMessage());
        }
    }

    /** 按指定尺寸把当前画面重画一遍再存，世界不多走一刻。 */
    private static void capture(Minecraft client, Path path) {
        var renderer = client.gameRenderer;
        var window = client.getWindow();
        int shownWidth = window.getWidth();
        int shownHeight = window.getHeight();
        var target = renderer.mainRenderTarget();
        try {
            window.setWidth(WIDTH);
            window.setHeight(HEIGHT);
            target.resize(WIDTH, HEIGHT);
            renderer.update(DeltaTracker.ONE);
            renderer.extract(DeltaTracker.ONE, true);
            renderer.render(DeltaTracker.ONE, true);
            RenderSystem.getDevice().createCommandEncoder().submit();
            Screenshot.takeScreenshot(target, image -> {
                try (image) {
                    BufferedImage copy = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_RGB);
                    copy.setRGB(0, 0, image.getWidth(), image.getHeight(), image.getPixels(), 0, image.getWidth());
                    ImageIO.write(copy, "jpg", path.toFile());
                } catch (IOException error) {
                    throw new UncheckedIOException(error);
                }
            });
        } finally {
            window.setWidth(shownWidth);
            window.setHeight(shownHeight);
            target.resize(shownWidth, shownHeight);
        }
    }
}
