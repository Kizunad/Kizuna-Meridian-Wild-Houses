package dev.kizuna.meridian.wildhouses.api;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

/**
 * 一份模板落在世界里的位置和转向：按模板坐标写的数据（箱子、摆件、神兵、人站哪儿）用它换成世界坐标。
 * 切成几块拼的大件用整座的坐标，不分块。
 * @param site     哪一处：野外地点是聚落种类（{@code meridian_wild_houses:frost_cave}）
 * @param origin   模板 (0,0,0) 落在哪一格
 * @param rotation 模板转了多少；没转时正面朝北
 */
public record SiteFrame(Identifier site, BlockPos origin, Rotation rotation) {
    /** 一座只有一间屋的聚落（野外地点都是）的位置和转向。 */
    public static SiteFrame of(WildSettlement settlement) {
        if (settlement.houses().size() != 1) {
            throw new IllegalArgumentException(settlement.id() + " 有 " + settlement.houses().size() + " 间屋，逐屋用 of(kind, house)");
        }
        return of(settlement.kind(), settlement.houses().getFirst());
    }

    /** 一间屋的模板的位置和转向：屋的占地就是模板的占地，朝向是模板的正面。 */
    public static SiteFrame of(Identifier site, WildHouse house) {
        Rotation rotation = switch (house.facing()) {
            case EAST -> Rotation.CLOCKWISE_90;
            case SOUTH -> Rotation.CLOCKWISE_180;
            case WEST -> Rotation.COUNTERCLOCKWISE_90;
            default -> Rotation.NONE;
        };
        return new SiteFrame(site, corner(house.bounds(), rotation), rotation);
    }

    /** 占地是 box、转了 rotation 的模板，(0,0,0) 在哪个角。 */
    public static BlockPos corner(BoundingBox box, Rotation rotation) {
        return new BlockPos(rotation == Rotation.CLOCKWISE_90 || rotation == Rotation.CLOCKWISE_180 ? box.maxX() : box.minX(), box.minY(),
                rotation == Rotation.CLOCKWISE_180 || rotation == Rotation.COUNTERCLOCKWISE_90 ? box.maxZ() : box.minZ());
    }

    /** 模板里的一格换成世界坐标。 */
    public BlockPos toWorld(BlockPos local) {
        return StructureTemplate.transform(local, Mirror.NONE, rotation, BlockPos.ZERO).offset(origin);
    }

    /** 模板里的朝向换成世界里的。 */
    public Direction toWorld(Direction local) {
        return rotation.rotate(local);
    }

    /** 世界里的一格是模板里的哪一格。 */
    public BlockPos toLocal(BlockPos world) {
        Rotation back = switch (rotation) {
            case CLOCKWISE_90 -> Rotation.COUNTERCLOCKWISE_90;
            case COUNTERCLOCKWISE_90 -> Rotation.CLOCKWISE_90;
            default -> rotation;
        };
        return StructureTemplate.transform(world.subtract(origin), Mirror.NONE, back, BlockPos.ZERO);
    }
}
