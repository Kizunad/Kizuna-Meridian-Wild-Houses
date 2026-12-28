package dev.kizuna.meridian.wildhouses;

import dev.kizuna.meridian.wildhouses.api.WildHouse;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.state.BlockState;

/** 实拍用的找路：人能走的格子上从外头走到最里头那个功能点，一步上一格（或两格）、往下最多三格，梯子和藤能爬，门当开着。 */
final class SiteRoute {
    private static final int CAP = 200_000;
    private static final int DROP = 3;
    /** 从里往外：先挑这些功能点当终点。 */
    private static final List<String> DEEPEST = List.of("boss", "stele", "chest", "altar", "stage", "bed", "work", "counter", "seat", "ore");

    private SiteRoute() {}

    static BlockPos goal(WildHouse house) {
        // 底下拼了密道的下到密道里去：密道的功能点排在主模板的后面。
        if (house.anchor("tunnel").isPresent()) {
            return house.anchors().stream().filter(anchor -> anchor.name().equals("bed")).reduce((one, other) -> other).orElseThrow().pos();
        }
        return DEEPEST.stream().flatMap(name -> house.anchor(name).stream()).findFirst().orElse(house.entrance());
    }

    /** 走到终点身边一格内为止的路，从起点排起；走不到为空。 */
    static List<BlockPos> find(ServerLevel level, BlockPos from, BlockPos to, int rise) {
        BlockPos start = from;
        for (int up = -2; up <= 2 && !stands(level, start); up++) {
            start = from.above(up);
        }
        Map<BlockPos, BlockPos> came = new HashMap<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        came.put(start, start);
        queue.add(start);
        while (!queue.isEmpty() && came.size() < CAP) {
            BlockPos at = queue.remove();
            if (at.distManhattan(to) <= 1) {
                List<BlockPos> path = new ArrayList<>();
                for (BlockPos back = at; !back.equals(came.get(back)); back = came.get(back)) {
                    path.add(back);
                }
                path.add(start);
                Collections.reverse(path);
                return path;
            }
            for (BlockPos next : steps(level, at, rise)) {
                if (next.closerThan(to, 160) && came.putIfAbsent(next, at) == null) {
                    queue.add(next);
                }
            }
        }
        return List.of();
    }

    private static List<BlockPos> steps(ServerLevel level, BlockPos at, int rise) {
        List<BlockPos> steps = new ArrayList<>();
        if (climb(level, at) && passes(level, at.above()) && passes(level, at.above(2))) {
            steps.add(at.above());
        }
        if (climb(level, at.below()) && passes(level, at.below())) {
            steps.add(at.below());
        }
        for (Direction way : Direction.Plane.HORIZONTAL) {
            BlockPos side = at.relative(way);
            for (int up = 0; up <= rise; up++) {
                if (up > 0 && !passes(level, at.above(up + 1))) {
                    break;
                }
                if (stands(level, side.above(up))) {
                    steps.add(side.above(up));
                    break;
                }
            }
            for (int down = 1; down <= DROP && passes(level, side.above()) && passes(level, side.below(down - 1)); down++) {
                if (stands(level, side.below(down))) {
                    steps.add(side.below(down));
                    break;
                }
            }
        }
        return steps;
    }

    private static boolean stands(ServerLevel level, BlockPos at) {
        if (!passes(level, at) || !passes(level, at.above())) {
            return false;
        }
        double floor = height(level, at.below());
        return height(level, at) > 0 || floor >= 0.5 && floor <= 1 || climb(level, at) || !level.getFluidState(at).isEmpty();
    }

    /** 身子过得去：空的、半格以下的（毯子、台阶），或是能推开的门。 */
    private static boolean passes(ServerLevel level, BlockPos at) {
        BlockState state = level.getBlockState(at);
        return door(state) || height(level, at) <= 0.5;
    }

    private static double height(ServerLevel level, BlockPos at) {
        BlockState state = level.getBlockState(at);
        var shape = door(state) ? net.minecraft.world.phys.shapes.Shapes.empty() : state.getCollisionShape(level, at);
        return shape.isEmpty() ? 0 : shape.max(Direction.Axis.Y);
    }

    private static boolean climb(ServerLevel level, BlockPos at) {
        return level.getBlockState(at).is(BlockTags.CLIMBABLE);
    }

    private static boolean door(BlockState state) {
        return state.is(BlockTags.WOODEN_DOORS) || state.is(BlockTags.FENCE_GATES);
    }

    /** 路上的门和栅栏门先推开。 */
    static void openDoors(ServerLevel level, List<BlockPos> path) {
        for (BlockPos step : path) {
            for (BlockPos at : List.of(step, step.above())) {
                BlockState state = level.getBlockState(at);
                if (state.getBlock() instanceof DoorBlock) {
                    level.setBlock(at, state.setValue(DoorBlock.OPEN, true), 2);
                } else if (state.getBlock() instanceof FenceGateBlock) {
                    level.setBlock(at, state.setValue(FenceGateBlock.OPEN, true), 2);
                }
            }
        }
    }
}
