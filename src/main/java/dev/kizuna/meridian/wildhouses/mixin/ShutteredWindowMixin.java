package dev.kizuna.meridian.wildhouses.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.npc.villager.AbstractVillager;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.NodeEvaluator;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.PathfindingContext;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 村民不翻窗。屋里的窗是窗台上立着打开的活板门：原版寻路当活板门都过得去，窗又比绕正门近，
 * 人就一直往窗洞里跳，身子卡在板上进不去。
 */
@Mixin(WalkNodeEvaluator.class)
abstract class ShutteredWindowMixin extends NodeEvaluator {
    @Inject(method = "getPathType(Lnet/minecraft/world/level/pathfinder/PathfindingContext;III)Lnet/minecraft/world/level/pathfinder/PathType;",
            at = @At("RETURN"), cancellable = true)
    private void meridian$shutterIsNoDoorway(PathfindingContext context, int x, int y, int z, CallbackInfoReturnable<PathType> result) {
        if (result.getReturnValue() != PathType.TRAPDOOR || !(mob instanceof AbstractVillager)) {
            return;
        }
        BlockPos at = new BlockPos(x, y, z);
        BlockState state = context.getBlockState(at);
        // 只管窗台上立着的：梯口、坑口打开的盖板下面是空的，平地上开着的活板门两边和脚下一样高，都照原版算。
        if (state.is(BlockTags.TRAPDOORS) && state.getValue(TrapDoorBlock.OPEN) && meridian$sill(context, at.below(), state.getValue(TrapDoorBlock.FACING))) {
            // 按栅栏算：过不去，也不去试着跳上去。
            result.setReturnValue(PathType.FENCE);
        }
    }

    /** 这一格是不是窗台：顶面实心，窗里窗外至少有一边比它矮。 */
    @Unique
    private static boolean meridian$sill(PathfindingContext context, BlockPos at, Direction facing) {
        return meridian$floor(context, at) && !(meridian$floor(context, at.relative(facing)) && meridian$floor(context, at.relative(facing.getOpposite())));
    }

    @Unique
    private static boolean meridian$floor(PathfindingContext context, BlockPos at) {
        return context.getBlockState(at).isFaceSturdy(context.level(), at, Direction.UP);
    }
}
