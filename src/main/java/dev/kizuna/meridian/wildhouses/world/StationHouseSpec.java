package dev.kizuna.meridian.wildhouses.world;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;

/**
 * 整座模板里的一间屋：offset/size 圈出它在整座模板里的范围，entrance 是入口在整座模板里的位置。坐标都是未转向的模板坐标。
 */
public record StationHouseSpec(String id, BlockPos offset, Vec3i size, BlockPos entrance, Direction facing, boolean door) {
    public static final Codec<StationHouseSpec> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.fieldOf("id").forGetter(StationHouseSpec::id),
            BlockPos.CODEC.fieldOf("offset").forGetter(StationHouseSpec::offset),
            Vec3i.CODEC.fieldOf("size").forGetter(StationHouseSpec::size),
            BlockPos.CODEC.fieldOf("entrance").forGetter(StationHouseSpec::entrance),
            HouseSpec.HORIZONTAL.fieldOf("facing").forGetter(StationHouseSpec::facing),
            Codec.BOOL.optionalFieldOf("door", true).forGetter(StationHouseSpec::door)
    ).apply(instance, StationHouseSpec::new));
}
