package dev.kizuna.meridian.wildhouses;

import java.util.function.Consumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.level.PathNavigationRegion;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;

/** 窗是窗台上立着的活板门：村民绕门走，不去翻窗；别的活板门（平地上的、坑口梯口的）照原版。 */
public final class ShutteredWindowGameTest {
    private static final BlockPos OUTSIDE = new BlockPos(2, 1, 1);
    private static final BlockPos INSIDE = new BlockPos(2, 1, 6);
    private static final int WALL = 4;

    /** 一堵横墙把场地隔成两半，正对着人的地方是一扇窗。 */
    private static Villager wall(GameTestHelper test) {
        for (int x = 0; x < 8; x++) {
            for (int z = 0; z < 8; z++) {
                test.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
            }
            for (int y = 1; y <= 4; y++) {
                test.setBlock(new BlockPos(x, y, WALL), Blocks.STONE_BRICKS);
            }
        }
        var shutter = Blocks.SPRUCE_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.FACING, Direction.SOUTH).setValue(TrapDoorBlock.OPEN, true);
        test.setBlock(new BlockPos(2, 2, WALL), shutter.setValue(TrapDoorBlock.HALF, Half.BOTTOM));
        test.setBlock(new BlockPos(2, 3, WALL), shutter.setValue(TrapDoorBlock.HALF, Half.TOP));
        Villager villager = test.spawn(EntityTypes.VILLAGER, OUTSIDE);
        villager.getBrain().removeAllBehaviors();
        villager.setOnGround(true);
        villager.getNavigation().setCanOpenDoors(true);
        return villager;
    }

    private static Path path(GameTestHelper test, Villager villager) {
        return villager.getNavigation().createPath(test.absolutePos(INSIDE), 0);
    }

    /** 只有窗没有门：进不去就是进不去，别说到得了。 */
    @GameTest
    public void windowAloneIsNoWayIn(GameTestHelper test) {
        Path path = path(test, wall(test));
        test.assertTrue(path == null || !path.canReach(), "没有门，寻路说能从窗里进去：" + path);
        test.succeed();
    }

    /** 远处有门：人真从门里走进去。 */
    @GameTest(maxTicks = 400)
    public void villagerTakesTheDoorNotTheNearerWindow(GameTestHelper test) {
        Villager villager = wall(test);
        BlockPos door = new BlockPos(6, 1, WALL);
        var leaf = Blocks.SPRUCE_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.SOUTH).setValue(DoorBlock.OPEN, true);
        test.setBlock(door, leaf);
        test.setBlock(door.above(), leaf.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
        BlockPos goal = test.absolutePos(INSIDE);
        test.onEachTick(() -> {
            if (villager.getNavigation().isDone()) {
                villager.getNavigation().moveTo(path(test, villager), 0.6);
            }
        });
        test.succeedWhen(() -> test.assertTrue(villager.blockPosition().distManhattan(goal) <= 1, "还没进屋，在 " + villager.position()));
    }

    /** 远处没有门，墙上开一个贴地的口子，按 gap 摆好里头那块活板门：人真从口子里走过去。 */
    private static void walksThroughGap(GameTestHelper test, Consumer<BlockPos> gap) {
        Villager villager = wall(test);
        BlockPos at = new BlockPos(5, 1, WALL);
        test.setBlock(at, Blocks.AIR);
        test.setBlock(at.above(), Blocks.AIR);
        gap.accept(at);
        BlockPos goal = test.absolutePos(INSIDE);
        test.onEachTick(() -> {
            if (villager.getNavigation().isDone()) {
                villager.getNavigation().moveTo(path(test, villager), 0.6);
            }
        });
        test.succeedWhen(() -> test.assertTrue(villager.blockPosition().distManhattan(goal) <= 1, "没走过去，在 " + villager.position()));
    }

    /** 平地上开着的活板门（板子贴在口子一侧，不挡路）：照样走过去。 */
    @GameTest(maxTicks = 400)
    public void villagerWalksPastOpenTrapdoorOnFlatGround(GameTestHelper test) {
        walksThroughGap(test, at -> test.setBlock(at, Blocks.SPRUCE_TRAPDOOR.defaultBlockState()
                .setValue(TrapDoorBlock.FACING, Direction.EAST).setValue(TrapDoorBlock.OPEN, true)));
    }

    /** 坑口上关着的盖板：照样从板上走过去。 */
    @GameTest(maxTicks = 400)
    public void villagerWalksOverClosedHatch(GameTestHelper test) {
        walksThroughGap(test, at -> {
            BlockPos lid = at.below();
            test.setBlock(lid, Blocks.SPRUCE_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.HALF, Half.TOP));
        });
    }

    /** 各种摆法在村民眼里各算什么：只有窗台上立着的算过不去，别的都和原版一样。 */
    @GameTest
    public void onlySillShuttersAreBlocked(GameTestHelper test) {
        Villager villager = wall(test);
        BlockPos window = new BlockPos(2, 2, WALL);
        BlockPos sill = window.below();
        test.assertValueEqual(type(test, villager, window), PathType.FENCE, "窗台上的窗");
        test.setBlock(sill, Blocks.AIR);
        test.assertValueEqual(type(test, villager, window), PathType.TRAPDOOR, "坑口上开着的盖板");
        test.setBlock(sill, Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, Direction.EAST));
        test.assertValueEqual(type(test, villager, window), PathType.TRAPDOOR, "梯子口上开着的盖板");
        test.setBlock(sill, Blocks.STONE);
        test.setBlock(sill.north(), Blocks.STONE);
        test.setBlock(sill.south(), Blocks.STONE);
        test.assertValueEqual(type(test, villager, window), PathType.TRAPDOOR, "平地上开着的活板门");
        test.succeed();
    }

    private static PathType type(GameTestHelper test, Villager villager, BlockPos at) {
        var evaluator = new WalkNodeEvaluator();
        BlockPos world = test.absolutePos(at);
        evaluator.prepare(new PathNavigationRegion(test.getLevel(), world.offset(-8, -8, -8), world.offset(8, 8, 8)), villager);
        PathType type = evaluator.getPathType(villager, world);
        evaluator.done();
        return type;
    }
}
