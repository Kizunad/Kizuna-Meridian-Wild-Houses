package dev.kizuna.meridian.wildhouses.api;

import dev.kizuna.meridian.wildhouses.WildHousesMod;
import dev.kizuna.meridian.wildhouses.world.SettlementRegistry;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;

/**
 * 给别的仓用的只读查询：这里是哪座聚落、哪间屋、门在哪。聚落在生成落地时登记进所在维度的存档，只增不删。
 * 只在服务端主线程调用。尚未生成到的聚落查不到；要找远处的，先用原版 {@code /locate structure}。
 */
public final class WildSettlements {
    public static final Identifier CHAIJIA_VILLAGE = Identifier.fromNamespaceAndPath(WildHousesMod.MOD_ID, "chaijia_village");
    public static final Identifier YINMA_POST = Identifier.fromNamespaceAndPath(WildHousesMod.MOD_ID, "yinma_post");

    private WildSettlements() {}

    public static List<WildSettlement> all(ServerLevel level) {
        return SettlementRegistry.of(level).all();
    }

    public static Optional<WildSettlement> byId(ServerLevel level, String id) {
        return SettlementRegistry.of(level).byId(id);
    }

    /** pos 落在哪座聚落的范围里（含屋间土路）。 */
    public static Optional<WildSettlement> containing(ServerLevel level, BlockPos pos) {
        return all(level).stream().filter(settlement -> settlement.bounds().isInside(pos)).findFirst();
    }

    /** pos 落在哪座聚落的哪间屋里（含院子）。 */
    public static Optional<Located> houseAt(ServerLevel level, BlockPos pos) {
        for (WildSettlement settlement : all(level)) {
            if (settlement.bounds().isInside(pos)) {
                Optional<WildHouse> house = settlement.houseAt(pos);
                if (house.isPresent()) {
                    return Optional.of(new Located(settlement, house.get()));
                }
            }
        }
        return Optional.empty();
    }

    /** 离 pos 最近的已登记聚落；kind 传 null 时不分种类。按村心水平距离比。 */
    public static Optional<WildSettlement> nearest(ServerLevel level, BlockPos pos, Identifier kind) {
        return all(level).stream()
                .filter(settlement -> kind == null || settlement.kind().equals(kind))
                .min(Comparator.comparingDouble(settlement -> horizontal(settlement.center(), pos)));
    }

    private static double horizontal(BlockPos a, BlockPos b) {
        double dx = a.getX() - b.getX();
        double dz = a.getZ() - b.getZ();
        return dx * dx + dz * dz;
    }

    public record Located(WildSettlement settlement, WildHouse house) {}
}
