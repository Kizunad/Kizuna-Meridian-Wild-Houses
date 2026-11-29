package dev.kizuna.meridian.wildhouses.world;

import dev.kizuna.meridian.wildhouses.api.WildSettlement;
import java.util.List;
import java.util.Optional;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;

/** 本仓的聚落结构：能从一组已生成的结构块还原出要登记的聚落，也能说出某个区块为什么放不下（分布统计用）。 */
public interface WildStructure {
    Optional<WildSettlement> describe(List<StructurePiece> pieces);

    Verdict check(Structure.GenerationContext context);

    /**
     * 一次起点判定的结果。
     * @param reason 放得下是 {@code ok}，否则是卡住的那一条：biome、route、clearance、water、slope、layout
     * @param relief 算到占地时的地表高差，没算到是 -1
     */
    record Verdict(Optional<Structure.GenerationStub> stub, String reason, int relief) {
        static Verdict no(String reason) {
            return new Verdict(Optional.empty(), reason, -1);
        }
    }
}
