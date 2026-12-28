package dev.kizuna.meridian.wildhouses.world;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.kizuna.meridian.decor.prop.PropPlacement;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;

/**
 * 荒村结构 JSON 里的一间候选屋：模板、入口在模板里的位置（门的下半格，或无门屋入口的站立格）、朝外方向和屋里的摆件（模板坐标）。
 */
public record HouseSpec(String id, Identifier template, BlockPos entrance, Direction facing, boolean door, List<PropPlacement> props) {
    static final Codec<Direction> HORIZONTAL = Direction.CODEC.validate(direction -> direction.getAxis().isHorizontal()
            ? DataResult.success(direction)
            : DataResult.error(() -> "入口朝向必须是水平方向：" + direction));
    public static final Codec<HouseSpec> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.fieldOf("id").forGetter(HouseSpec::id),
            Identifier.CODEC.fieldOf("template").forGetter(HouseSpec::template),
            BlockPos.CODEC.fieldOf("entrance").forGetter(HouseSpec::entrance),
            HORIZONTAL.fieldOf("facing").forGetter(HouseSpec::facing),
            Codec.BOOL.optionalFieldOf("door", true).forGetter(HouseSpec::door),
            PropPlacement.CODEC.listOf().optionalFieldOf("props", List.of()).forGetter(HouseSpec::props)
    ).apply(instance, HouseSpec::new));
}
