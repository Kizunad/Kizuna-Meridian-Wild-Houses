package dev.kizuna.meridian.wildhouses.world;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import dev.kizuna.meridian.wildhouses.api.WildHouse;
import dev.kizuna.meridian.wildhouses.api.WildSettlement;
import dev.kizuna.meridian.wildhouses.api.WildSettlements;
import java.io.InputStream;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.junit.Test;

/**
 * 0.1.1 玩家存档里的聚落登记照读。夹具 release011/settlements.dat 不是手写的：用 0.1.1 发布的
 * kizuna-meridian-wild-houses-0.1.0.jar（639393a）自己的 SettlementRegistry.CODEC 编出来
 * （生成器见 handoff/i5-c4-c8-work/town-range/release011/Gen011.java）。新加的锚点、城门两项读成空。
 */
public class Release011SaveTest {
    @Test
    public void settlementsSavedByRelease011ReadBackUnchanged() throws Exception {
        CompoundTag file;
        try (InputStream in = Release011SaveTest.class.getResourceAsStream("/release011/settlements.dat")) {
            file = NbtIo.readCompressed(in, NbtAccounter.unlimitedHeap());
        }
        SettlementRegistry registry = SettlementRegistry.CODEC.parse(NbtOps.INSTANCE, file.get("data")).getOrThrow();
        BlockPos vc = new BlockPos(120, 68, -344);
        WildSettlement village = new WildSettlement(WildSettlement.idOf(WildSettlements.CHAIJIA_VILLAGE, vc),
                WildSettlements.CHAIJIA_VILLAGE, vc, new BoundingBox(90, 60, -380, 150, 90, -310), List.of(
                        new WildHouse("house1", new BoundingBox(92, 66, -378, 108, 80, -359), new BlockPos(98, 67, -359), Direction.SOUTH, true),
                        new WildHouse("barn", new BoundingBox(112, 66, -370, 130, 79, -352), new BlockPos(121, 67, -352), Direction.EAST, true),
                        new WildHouse("well", new BoundingBox(116, 66, -348, 124, 72, -340), new BlockPos(120, 67, -340), Direction.NORTH, false)));
        BlockPos pc = new BlockPos(-1504, 71, 2210);
        WildSettlement post = new WildSettlement(WildSettlement.idOf(WildSettlements.YINMA_POST, pc),
                WildSettlements.YINMA_POST, pc, new BoundingBox(-1540, 64, 2180, -1470, 95, 2240), List.of(
                        new WildHouse("post_house", new BoundingBox(-1530, 70, 2185, -1500, 85, 2200), new BlockPos(-1515, 71, 2200), Direction.SOUTH, true),
                        new WildHouse("inn", new BoundingBox(-1528, 70, 2220, -1490, 88, 2236), new BlockPos(-1509, 71, 2220), Direction.NORTH, true)));
        assertEquals(List.of(village, post), registry.all());
        for (WildSettlement settlement : registry.all()) {
            assertTrue(settlement.gates().isEmpty());
            settlement.houses().forEach(house -> assertTrue(house.anchors().isEmpty()));
        }
        assertEquals(village, registry.byId(village.id()).orElseThrow());
        // 再存一遍、再读回来，还是这两座（0.1.2 存过一次以后照样读）。
        var again = SettlementRegistry.CODEC.parse(NbtOps.INSTANCE,
                SettlementRegistry.CODEC.encodeStart(NbtOps.INSTANCE, registry).getOrThrow()).getOrThrow();
        assertEquals(registry.all(), again.all());
    }
}
