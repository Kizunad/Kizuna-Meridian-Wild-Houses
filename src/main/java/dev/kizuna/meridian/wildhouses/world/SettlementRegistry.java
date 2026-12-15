package dev.kizuna.meridian.wildhouses.world;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.kizuna.meridian.wildhouses.WildHousesMod;
import dev.kizuna.meridian.wildhouses.api.SettlementSource;
import dev.kizuna.meridian.wildhouses.api.WildSettlement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/**
 * 每个维度一份的聚落登记，存在该维度的存档里。聚落落地（{@code Structure.afterPlace}）时登记，起点区块载入时补登，同一编号只记一次。
 * 只在服务端主线程读写；世界生成线程经 {@link #recordLater} 转到主线程。
 */
public final class SettlementRegistry extends SavedData {
    static final Codec<SettlementRegistry> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            WildSettlement.CODEC.listOf().fieldOf("settlements").forGetter(SettlementRegistry::all)
    ).apply(instance, SettlementRegistry::new));
    static final SavedDataType<SettlementRegistry> TYPE = new SavedDataType<>(
            Identifier.fromNamespaceAndPath(WildHousesMod.MOD_ID, "settlements"), SettlementRegistry::new, CODEC, null);
    private final Map<String, WildSettlement> byId = new LinkedHashMap<>();

    private SettlementRegistry() {}

    private SettlementRegistry(List<WildSettlement> saved) {
        for (WildSettlement settlement : saved) {
            byId.put(settlement.id(), settlement);
        }
    }

    public static SettlementRegistry of(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(TYPE);
    }

    public List<WildSettlement> all() {
        return List.copyOf(byId.values());
    }

    public Optional<WildSettlement> byId(String id) {
        return Optional.ofNullable(byId.get(id));
    }

    /** 记下一座聚落；已记过同一编号的不覆盖，返回是否新记。 */
    public boolean record(WildSettlement settlement) {
        if (byId.putIfAbsent(settlement.id(), settlement) != null) {
            return false;
        }
        setDirty();
        return true;
    }

    /** 登记并清掉范围里已载入区块上的野树叶（区块可能先于登记载入）。 */
    private static void recordAndTidy(ServerLevel level, WildSettlement settlement) {
        if (of(level).record(settlement)) {
            ForeignLeaves.queueSettlement(level, settlement);
            SettlementGroundwork.waitFor(level, settlement);
        }
    }

    /** 从世界生成或 /place 放下的结构块登记。生成线程上转交主线程。 */
    public static void recordLater(WorldGenLevel level, SettlementSource structure, List<StructurePiece> pieces) {
        Optional<WildSettlement> settlement = structure.describe(pieces);
        if (settlement.isEmpty()) {
            return;
        }
        ServerLevel server = level.getLevel();
        if (server.getServer().isSameThread()) {
            recordAndTidy(server, settlement.get());
        } else {
            server.getServer().execute(() -> recordAndTidy(server, settlement.get()));
        }
    }

    /** 起点区块载入时补登：生成后、主线程登记前服务器就关了的聚落，下次载入时补上。 */
    public static void recordLoaded(ServerLevel level, Map<?, StructureStart> starts) {
        for (StructureStart start : starts.values()) {
            if (start.isValid() && start.getStructure() instanceof SettlementSource structure) {
                structure.describe(start.getPieces()).ifPresent(settlement -> recordAndTidy(level, settlement));
            }
        }
    }
}
