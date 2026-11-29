package dev.kizuna.meridian.wildhouses.api;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * 世界里登记的一座野外聚落。
 * @param id     本维度内唯一且不变的编号，形如 {@code meridian_wild_houses:chaijia_village@120,68,-344}
 * @param kind   聚落种类，见 {@link WildSettlements#CHAIJIA_VILLAGE}、{@link WildSettlements#YINMA_POST}
 * @param center 村心（荒村的晒场中心）或驿站中心，y 是地表
 * @param bounds 整座聚落（含土路）占的范围
 * @param houses 各屋，顺序即生成顺序
 */
public record WildSettlement(String id, Identifier kind, BlockPos center, BoundingBox bounds, List<WildHouse> houses) {
    public static final Codec<WildSettlement> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.fieldOf("id").forGetter(WildSettlement::id),
            Identifier.CODEC.fieldOf("kind").forGetter(WildSettlement::kind),
            BlockPos.CODEC.fieldOf("center").forGetter(WildSettlement::center),
            BoundingBox.CODEC.fieldOf("bounds").forGetter(WildSettlement::bounds),
            WildHouse.CODEC.listOf().fieldOf("houses").forGetter(WildSettlement::houses)
    ).apply(instance, WildSettlement::new));

    public WildSettlement {
        houses = List.copyOf(houses);
    }

    public static String idOf(Identifier kind, BlockPos center) {
        return kind + "@" + center.getX() + "," + center.getY() + "," + center.getZ();
    }

    public Optional<WildHouse> house(String houseId) {
        return houses.stream().filter(house -> house.id().equals(houseId)).findFirst();
    }

    public Optional<WildHouse> houseAt(BlockPos pos) {
        return houses.stream().filter(house -> house.contains(pos)).findFirst();
    }
}
