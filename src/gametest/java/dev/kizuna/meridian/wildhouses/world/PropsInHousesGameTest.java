package dev.kizuna.meridian.wildhouses.world;

import dev.kizuna.meridian.decor.prop.PropBlock;
import dev.kizuna.meridian.decor.prop.PropPlacement;
import dev.kizuna.meridian.decor.prop.Props;
import dev.kizuna.meridian.wildhouses.api.WildWorldgen;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/** 屋里的摆件：一个区块一个区块地落，跨区块边的也是整件；各结构表里写的方块都有。 */
public final class PropsInHousesGameTest {
    private static final String STELE = "turtle_stele";

    /** 龟趺碑横竖占五格，头那格压在区块角上，四个转向都有几格在邻区块。 */
    @GameTest(maxTicks = 200)
    public void propsAcrossChunkEdgesAreWhole(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        PropBlock stele = Props.block(STELE);
        ChunkPos base = ChunkPos.containing(test.absolutePos(BlockPos.ZERO));
        List<PropPlacement> props = List.of(placement(new BlockPos(3, 1, 5), 1, Optional.empty()));
        for (Rotation rotation : Rotation.values()) {
            // 四个转向各占一处，头那格都落在区块的西北角。
            ChunkPos corner = new ChunkPos(base.x() + 200 + rotation.ordinal() * 4, base.z());
            BlockPos head = new BlockPos(corner.getMinBlockX(), 80, corner.getMinBlockZ());
            BlockPos origin = head.subtract(HousePiece.toWorld(new BlockPos(3, 1, 5), rotation, BlockPos.ZERO));
            clear(level, corner, head);
            each(corner, chunk -> WildWorldgen.placeProps(level, chunk, origin, rotation, props));
            BlockState at = level.getBlockState(head);
            test.assertTrue(at.is(stele), rotation + " 转向，头那格是 " + at);
            test.assertTrue(at.getValue(PropBlock.FACING) == rotation.rotate(Direction.EAST), rotation + " 转向，朝向是 " + at);
            List<BlockPos> cells = stele.cells(head, at);
            for (int i = 0; i < cells.size(); i++) {
                BlockState cell = level.getBlockState(cells.get(i));
                test.assertTrue(cell.is(stele) && stele.part(cell) == i, rotation + " 转向，第 " + i + " 格是 " + cell);
            }
            test.assertTrue(count(level, head) == cells.size(), rotation + " 转向，多落了格子");
        }
        test.succeed();
    }

    /** 抽签的几件：同一座在各区块抽到的一样，落出来没有半件；换个地方会抽到别的。 */
    @GameTest(maxTicks = 200)
    public void everyChunkDrawsTheSameLots(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        PropBlock stele = Props.block(STELE);
        ChunkPos base = ChunkPos.containing(test.absolutePos(BlockPos.ZERO));
        List<PropPlacement> props = List.of(
                placement(new BlockPos(0, 0, 0), 0.5F, Optional.empty()),
                placement(new BlockPos(0, 4, 0), 1, Optional.of("one")),
                placement(new BlockPos(0, 8, 0), 1, Optional.of("one")));
        java.util.Set<List<Integer>> looks = new java.util.HashSet<>();
        for (int i = 0; i < 12; i++) {
            ChunkPos corner = new ChunkPos(base.x() + 200 + i * 4, base.z() + 6);
            BlockPos origin = new BlockPos(corner.getMinBlockX(), 80, corner.getMinBlockZ());
            clear(level, corner, origin);
            each(corner, chunk -> WildWorldgen.placeProps(level, chunk, origin, Rotation.NONE, props));
            List<Integer> found = new ArrayList<>();
            int cells = 0;
            for (PropPlacement prop : props) {
                BlockState at = level.getBlockState(origin.offset(prop.pos()));
                if (at.is(stele)) {
                    found.add(prop.pos().getY());
                    cells += stele.cells(origin, at).size();
                }
            }
            test.assertTrue(found.contains(4) != found.contains(8), "一组里抽一件，落了 " + found);
            test.assertTrue(count(level, origin) == cells, "有半件：落了 " + count(level, origin) + " 格，该有 " + cells);
            looks.add(found);
        }
        test.assertTrue(looks.size() > 1, "十二处抽出来都一样：" + looks);
        test.succeed();
    }

    /** 生成时遇到没有的只记日志，所以在这里拦。 */
    @GameTest
    public void tablesOnlyNameRegisteredProps(GameTestHelper test) {
        List<String> problems = new ArrayList<>();
        test.getLevel().registryAccess().lookupOrThrow(Registries.STRUCTURE).listElements().forEach(entry -> {
            Stream<PropPlacement> props = switch (entry.value()) {
                case HamletStructure hamlet -> hamlet.houses().stream().flatMap(house -> house.props().stream());
                case StationStructure station -> station.props().stream();
                case SiteStructure site -> site.props().stream();
                case GrandStructure grand -> grand.props().stream();
                default -> Stream.empty();
            };
            props.filter(prop -> !BuiltInRegistries.BLOCK.containsKey(prop.id()))
                    .forEach(prop -> problems.add(entry.getRegisteredName() + " 的 " + prop.id()));
        });
        test.assertTrue(problems.isEmpty(), "没有这些方块：" + String.join("、", problems));
        test.succeed();
    }

    private static PropPlacement placement(BlockPos pos, float chance, Optional<String> group) {
        return new PropPlacement(BuiltInRegistries.BLOCK.getKey(Props.block(STELE)), pos, Direction.EAST, chance, group, 1, java.util.Map.of());
    }

    /** 以 corner 的西北角为中心的四个区块，照世界生成那样各来一回。 */
    private static void each(ChunkPos corner, java.util.function.Consumer<BoundingBox> work) {
        for (int x = -1; x <= 0; x++) {
            for (int z = -1; z <= 0; z++) {
                ChunkPos chunk = new ChunkPos(corner.x() + x, corner.z() + z);
                work.accept(new BoundingBox(chunk.getMinBlockX(), 0, chunk.getMinBlockZ(), chunk.getMaxBlockX(), 200, chunk.getMaxBlockZ()));
            }
        }
    }

    private static void clear(ServerLevel level, ChunkPos corner, BlockPos middle) {
        for (int x = -1; x <= 0; x++) {
            for (int z = -1; z <= 0; z++) {
                level.setChunkForced(corner.x() + x, corner.z() + z, true);
                level.getChunk(corner.x() + x, corner.z() + z);
            }
        }
        around(middle).forEach(cell -> level.setBlock(cell, Blocks.AIR.defaultBlockState(), 2));
    }

    private static int count(ServerLevel level, BlockPos middle) {
        return (int) around(middle).filter(cell -> level.getBlockState(cell).getBlock() instanceof PropBlock).count();
    }

    private static Stream<BlockPos> around(BlockPos middle) {
        return BlockPos.betweenClosedStream(middle.offset(-4, -4, -4), middle.offset(4, 14, 4));
    }
}
