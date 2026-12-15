package dev.kizuna.meridian.wildhouses.api;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.junit.Test;

/** 聚落登记的存档格式：0.1.1 存下的（没有锚点、城门）照读，新加的两项存了能读回来。 */
public class SettlementCodecTest {
    /** 0.1.1 存档里一座柴家村的样子（只留一间屋）。 */
    private static final String OLD = """
            {"id": "meridian_wild_houses:chaijia_village@120,68,-344", "kind": "meridian_wild_houses:chaijia_village",
             "center": [120, 68, -344], "bounds": [90, 60, -380, 150, 90, -310],
             "houses": [{"id": "house1", "bounds": [92, 66, -378, 108, 80, -359], "entrance": [98, 67, -359],
                         "facing": "south", "door": true}]}
            """;

    @Test
    public void oldSaveReadsWithoutAnchorsOrGates() {
        WildSettlement settlement = WildSettlement.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(OLD)).getOrThrow();
        assertEquals("house1", settlement.houses().getFirst().id());
        assertTrue(settlement.houses().getFirst().anchors().isEmpty());
        assertTrue(settlement.gates().isEmpty());
    }

    @Test
    public void anchorsAndGatesRoundTrip() {
        Identifier kind = Identifier.fromNamespaceAndPath("meridian_town", "border_town");
        WildHouse shop = new WildHouse("shop_cloth", new BoundingBox(0, 64, 0, 8, 72, 8), new BlockPos(4, 65, 8), Direction.SOUTH, true,
                List.of(new WildHouse.Anchor("counter", new BlockPos(4, 65, 3)), new WildHouse.Anchor("walk", new BlockPos(2, 65, 6)),
                        new WildHouse.Anchor("walk", new BlockPos(6, 65, 6))));
        WildSettlement town = new WildSettlement(WildSettlement.idOf(kind, new BlockPos(0, 64, 0)), kind, new BlockPos(0, 64, 0),
                new BoundingBox(-90, 60, -90, 90, 90, 90), List.of(shop), List.of(new BlockPos(0, 64, -93), new BlockPos(0, 64, 93)));
        JsonElement saved = WildSettlement.CODEC.encodeStart(JsonOps.INSTANCE, town).getOrThrow();
        WildSettlement read = WildSettlement.CODEC.parse(JsonOps.INSTANCE, saved).getOrThrow();
        assertEquals(town, read);
        assertEquals(new BlockPos(4, 65, 3), read.houses().getFirst().anchor("counter").orElseThrow());
        assertEquals(2, read.houses().getFirst().anchors("walk").size());
    }
}
