package dev.kizuna.meridian.wildhouses.api;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * 聚落里的一间屋（世界坐标）。
 * @param id       屋在本聚落里的名字：柴家村是 house1–house6，饮马驿站按用途取名（inn、tea_stall……）
 * @param bounds   屋（含院子）占的方块范围
 * @param entrance 入口：有门时是门的下半格，无门的棚亭是入口处的站立格
 * @param facing   入口朝外的方向
 * @param door     入口是否是一扇门
 */
public record WildHouse(String id, BoundingBox bounds, BlockPos entrance, Direction facing, boolean door) {
    public static final Codec<WildHouse> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.fieldOf("id").forGetter(WildHouse::id),
            BoundingBox.CODEC.fieldOf("bounds").forGetter(WildHouse::bounds),
            BlockPos.CODEC.fieldOf("entrance").forGetter(WildHouse::entrance),
            Direction.CODEC.fieldOf("facing").forGetter(WildHouse::facing),
            Codec.BOOL.fieldOf("door").forGetter(WildHouse::door)
    ).apply(instance, WildHouse::new));

    /** 入口外一格：在门外等人、刷人、摆东西用的站立处。 */
    public BlockPos outside() {
        return entrance.relative(facing);
    }

    public boolean contains(BlockPos pos) {
        return bounds.isInside(pos);
    }
}
