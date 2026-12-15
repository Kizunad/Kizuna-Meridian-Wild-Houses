package dev.kizuna.meridian.wildhouses.api;

import java.util.List;
import java.util.Optional;
import net.minecraft.world.level.levelgen.structure.StructurePiece;

/**
 * 能登记成聚落的结构：从一组已生成的结构块还原出要登记的那座聚落。别的仓的聚落结构实现它，
 * 在 {@code Structure.afterPlace} 里调 {@link WildWorldgen#recordPlaced}，起点区块载入时本仓也会按它补登。
 * describe 在世界生成线程上调，只能读结构块，不能碰世界。
 */
public interface SettlementSource {
    Optional<WildSettlement> describe(List<StructurePiece> pieces);
}
