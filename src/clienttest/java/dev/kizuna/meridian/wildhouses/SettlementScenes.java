package dev.kizuna.meridian.wildhouses;

import dev.kizuna.meridian.wildhouses.api.WildHouse;
import dev.kizuna.meridian.wildhouses.api.WildSettlement;
import dev.kizuna.meridian.wildhouses.api.WildSettlements;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * 真实地形实拍：新建一个普通世界，用原版定位找最近的柴家村和饮马驿站，飞过去等它们按正式世界生成落地、登记，
 * 从空中、侧面和一扇门前各拍一张，并把登记内容、群系和周围地形起伏写进报告。
 */
public final class SettlementScenes implements FabricClientGameTest {
    private static final long SEED = 20261129L;
    private static final int SEARCH_CHUNKS = 160;
    private static final int REGISTER_TIMEOUT = 2400;
    private static final int SETTLE = 60;
    private static final int RELIEF = 48;
    private static final int ROOM_REACH = 14;
    private static final int CHUNK_TIMEOUT = 1200;

    @Override
    public void runTest(ClientGameTestContext context) {
        if (!System.getProperty(BuildgenSurvey.PROPERTY, "").isBlank() || !System.getProperty(WildSiteScenes.PROPERTY, "").isBlank()) {
            return;
        }
        try (var world = context.worldBuilder().setUseConsistentSettings(false)
                .adjustSettings(settings -> settings.setSeed(Long.toString(SEED))).create()) {
            world.getConnection().waitForChunksRender();
            var host = world.getServer();
            host.runCommand("gamerule spawn_monsters false");
            host.runCommand("time set noon");
            host.runCommand("weather clear");
            host.runCommand("gamemode spectator @a");
            context.runOnClient(client -> {
                client.gui.setScreen(null);
                if (!client.gui.hud.isHidden()) {
                    client.gui.hud.toggle();
                }
            });
            StringBuilder report = new StringBuilder("种子 " + SEED + "\n");
            for (Identifier kind : List.of(WildSettlements.CHAIJIA_VILLAGE, WildSettlements.YINMA_POST)) {
                report.append(visit(context, world, kind));
            }
            Files.writeString(Path.of("settlements.txt"), report.toString());
            Files.writeString(Path.of("../clienttest-results.txt"), "success=true\n");
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    private static String visit(ClientGameTestContext context, TestSingleplayerContext world, Identifier kind) {
        var host = world.getServer();
        Optional<BlockPos> located = host.computeOnServer(server -> locate(server, kind));
        if (located.isEmpty()) {
            return kind + "：出生点 " + SEARCH_CHUNKS + " 区块内没有\n";
        }
        BlockPos start = located.get();
        // 先飞到起点上空，让周围区块生成落地；登记在落地时写入。
        host.runCommand("tp @a " + start.getX() + " 160 " + start.getZ());
        WildSettlement settlement = null;
        for (int tick = 0; tick < REGISTER_TIMEOUT && settlement == null; tick++) {
            settlement = host.computeOnServer(server -> nearby(server, kind, start)).orElse(null);
            context.waitTick();
        }
        if (settlement == null) {
            throw new AssertionError(kind + " 在 " + start.toShortString() + " 定位到了，" + REGISTER_TIMEOUT + " 刻内没有登记");
        }
        String name = kind.getPath();
        BlockPos center = settlement.center();
        // 机位按聚落实际范围定：俯瞰从短边一侧看长边，侧看从长边正前方平视，离开的距离随范围放大。
        int extentX = settlement.bounds().getXSpan();
        int extentZ = settlement.bounds().getZSpan();
        int reach = Math.max(extentX, extentZ) * 3 / 4 + 16;
        Direction side = extentX >= extentZ ? Direction.SOUTH : Direction.EAST;
        BlockPos aerial = center.relative(side, reach * 3 / 4).above(reach * 3 / 4);
        BlockPos flank = center.relative(side, reach * 2 / 3).above(reach / 4);
        shoot(context, world, name + "-aerial", aerial, center, yawToward(side.getOpposite()), 42);
        shoot(context, world, name + "-flank", flank, center, yawToward(side.getOpposite()), 16);
        WildHouse house = settlement.houses().getFirst();
        BlockPos eye = house.outside().relative(house.facing(), 7).above(3);
        shoot(context, world, name + "-door-" + house.id(), eye, house.entrance(), yawToward(house.facing().getOpposite()), 12);
        // 进门往屋里看，摆件齐不齐；夜里再看一遍灯。
        for (String time : List.of("noon", "midnight")) {
            host.runCommand("time set " + time);
            for (WildHouse inside : settlement.houses()) {
                String shot = name + "-in-" + time + "-" + inside.id();
                int inward = yawToward(inside.facing().getOpposite());
                List<BlockPos> room = host.computeOnServer(server -> room(server.overworld(), inside));
                BlockPos near = room.getFirst();
                BlockPos far = room.getLast();
                shoot(context, world, shot, near, near, inward, 14);
                if (!far.equals(near)) {
                    shoot(context, world, shot + "-back", far, near, yawBetween(far, near), 14);
                }
                if (time.equals("noon")) {
                    shoot(context, world, shot + "-roof", near, near, inward, -40);
                }
            }
        }
        host.runCommand("time set noon");
        WildSettlement found = settlement;
        return host.computeOnServer(server -> describe(server, found)) + "\n";
    }

    /**
     * 屋里走得到、眼前没有东西挡着的站位，由门边到最里头。门板占着门那一格，镜头站进去只拍得到门板，所以从门里一格起算；
     * 不往门外走，也不走出屋顶盖着的地方。没有门的棚子、井亭从入口起算。
     */
    private static List<BlockPos> room(ServerLevel level, WildHouse house) {
        BlockPos door = house.entrance();
        Direction inward = house.facing().getOpposite();
        BlockPos first = house.door() ? door.relative(inward) : door;
        List<BlockPos> reached = new ArrayList<>(List.of(first));
        for (int i = 0; i < reached.size(); i++) {
            for (Direction step : Direction.Plane.HORIZONTAL) {
                BlockPos next = reached.get(i).relative(step);
                int depth = (next.getX() - door.getX()) * inward.getStepX() + (next.getZ() - door.getZ()) * inward.getStepZ();
                if (depth >= 1 && next.distManhattan(first) <= ROOM_REACH && !reached.contains(next)
                        && level.getBlockState(next).getCollisionShape(level, next).isEmpty()
                        && level.getBlockState(next.above()).isAir() && !level.canSeeSky(next)) {
                    reached.add(next);
                }
            }
        }
        return reached;
    }

    private static int yawBetween(BlockPos from, BlockPos to) {
        return (int) Math.round(Math.toDegrees(Math.atan2(from.getX() - to.getX(), to.getZ() - from.getZ())));
    }

    /** 远距离传送后先等客户端收到机位和被拍处的区块，再等渲染，否则第一张常是一片天。 */
    private static void shoot(ClientGameTestContext context, TestSingleplayerContext world, String name, BlockPos eye,
                              BlockPos subject, int yaw, int pitch) {
        world.getServer().runCommand("tp @a " + eye.getX() + " " + eye.getY() + " " + eye.getZ() + " " + yaw + " " + pitch);
        context.waitFor(client -> client.level != null
                && client.level.getChunkSource().hasChunk(eye.getX() >> 4, eye.getZ() >> 4)
                && client.level.getChunkSource().hasChunk(subject.getX() >> 4, subject.getZ() >> 4), CHUNK_TIMEOUT);
        context.waitTicks(SETTLE);
        world.getConnection().waitForChunksRender();
        context.takeScreenshot(name);
    }

    /** 原版定位（和 /locate structure 同一套），返回起点区块的定位点。 */
    private static Optional<BlockPos> locate(MinecraftServer server, Identifier kind) {
        ServerLevel level = server.overworld();
        var structure = level.registryAccess().lookupOrThrow(Registries.STRUCTURE).get(kind).orElseThrow();
        BlockPos spawn = level.getRespawnData().globalPos().pos();
        var found = level.getChunkSource().getGenerator().findNearestMapStructure(level, HolderSet.direct(structure), spawn,
                SEARCH_CHUNKS, false);
        return found == null ? Optional.empty() : Optional.of(found.getFirst());
    }

    private static Optional<WildSettlement> nearby(MinecraftServer server, Identifier kind, BlockPos start) {
        return WildSettlements.nearest(server.overworld(), start, kind)
                .filter(settlement -> horizontal(settlement.center(), start) < 96);
    }

    private static double horizontal(BlockPos a, BlockPos b) {
        return Math.sqrt(Math.pow(a.getX() - b.getX(), 2) + Math.pow(a.getZ() - b.getZ(), 2));
    }

    private static int yawToward(Direction direction) {
        return switch (direction) {
            case SOUTH -> 0;
            case WEST -> 90;
            case NORTH -> 180;
            default -> -90;
        };
    }

    private static String describe(MinecraftServer server, WildSettlement settlement) {
        // 登记内容、村心群系、周围地形起伏：证明是落在真实地形上、且门位登记对得上。
        ServerLevel level = server.overworld();
        BlockPos center = settlement.center();
        String biome = level.getBiome(center).unwrapKey().map(key -> key.identifier().toString()).orElse("?");
        int low = Integer.MAX_VALUE;
        int high = Integer.MIN_VALUE;
        for (int dx = -RELIEF; dx <= RELIEF; dx += 4) {
            for (int dz = -RELIEF; dz <= RELIEF; dz += 4) {
                int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, center.getX() + dx, center.getZ() + dz);
                low = Math.min(low, y);
                high = Math.max(high, y);
            }
        }
        StringBuilder text = new StringBuilder(settlement.id() + "\n  群系 " + biome + "，村心周围 ±" + RELIEF + " 格地表 y "
                + low + "–" + high + "\n  范围 " + settlement.bounds() + "\n");
        for (WildHouse house : settlement.houses()) {
            text.append("  ").append(house.id()).append(house.door() ? " 门 " : " 入口 ").append(house.entrance().toShortString())
                    .append(" 朝").append(house.facing().getSerializedName()).append(" 实际方块 ")
                    .append(level.getBlockState(house.entrance()).getBlock().getDescriptionId()).append('\n');
        }
        return text.toString();
    }
}
