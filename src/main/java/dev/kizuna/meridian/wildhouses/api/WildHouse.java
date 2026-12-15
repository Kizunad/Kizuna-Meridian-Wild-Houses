package dev.kizuna.meridian.wildhouses.api;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.List;
import java.util.Optional;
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
 * @param anchors  屋里的功能锚点：模板里「数据」模式结构方块写的标记名（如 counter、board）和它落在世界里的格子；
 *                 柴家村、饮马驿站的模板没有标记，为空
 */
public record WildHouse(String id, BoundingBox bounds, BlockPos entrance, Direction facing, boolean door, List<Anchor> anchors) {
    public static final Codec<WildHouse> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.fieldOf("id").forGetter(WildHouse::id),
            BoundingBox.CODEC.fieldOf("bounds").forGetter(WildHouse::bounds),
            BlockPos.CODEC.fieldOf("entrance").forGetter(WildHouse::entrance),
            Direction.CODEC.fieldOf("facing").forGetter(WildHouse::facing),
            Codec.BOOL.fieldOf("door").forGetter(WildHouse::door),
            // 0.1.1 存档里的屋没有这一项，读成空。
            Anchor.CODEC.listOf().optionalFieldOf("anchors", List.of()).forGetter(WildHouse::anchors)
    ).apply(instance, WildHouse::new));

    public WildHouse {
        anchors = List.copyOf(anchors);
    }

    /** 没有锚点的屋（柴家村、饮马驿站）。 */
    public WildHouse(String id, BoundingBox bounds, BlockPos entrance, Direction facing, boolean door) {
        this(id, bounds, entrance, facing, door, List.of());
    }

    /** 入口外一格：在门外等人、刷人、摆东西用的站立处。 */
    public BlockPos outside() {
        return entrance.relative(facing);
    }

    public boolean contains(BlockPos pos) {
        return bounds.isInside(pos);
    }

    /** 叫这个名字的第一个锚点。 */
    public Optional<BlockPos> anchor(String name) {
        return anchors.stream().filter(anchor -> anchor.name().equals(name)).map(Anchor::pos).findFirst();
    }

    /** 叫这个名字的全部锚点，按模板里的顺序。 */
    public List<BlockPos> anchors(String name) {
        return anchors.stream().filter(anchor -> anchor.name().equals(name)).map(Anchor::pos).toList();
    }

    /** 一个功能锚点：标记名和世界坐标。 */
    public record Anchor(String name, BlockPos pos) {
        public static final Codec<Anchor> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.STRING.fieldOf("name").forGetter(Anchor::name),
                BlockPos.CODEC.fieldOf("pos").forGetter(Anchor::pos)
        ).apply(instance, Anchor::new));
    }
}
