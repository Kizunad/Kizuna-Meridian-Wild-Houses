package dev.kizuna.meridian.wildhouses;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import org.junit.Test;

/** 结构 JSON 与模板文件对得上：门位确是朝外的门，驿站各屋圈的范围就是那间屋，方块实体数没丢，牛家村字样已清干净。 */
public class TemplateCatalogTest {
    static final Path DATA = Path.of("src/main/resources/data/meridian_wild_houses");
    static final Map<String, Integer> CHAIJIA_BLOCK_ENTITIES = Map.of("house1", 6, "house2", 8, "house3", 5, "house4", 6,
            "house5", 8, "house6", 5);
    /** 驿站各屋与单屋模板的对应：用途名 → 原导出编号。 */
    static final Map<String, String> STATION_HOUSES = Map.of("post_house", "house1", "stable", "house2", "smithy", "house3",
            "inn", "house4", "tea_stall", "house5", "general_store", "house6", "stele_watch", "house7", "well", "house8");

    record Block(String name, CompoundTag properties, boolean entity) {}

    record Template(int[] size, Map<List<Integer>, Block> blocks, CompoundTag root) {
        Block at(int x, int y, int z) {
            return blocks.get(List.of(x, y, z));
        }

        long entities() {
            return blocks.values().stream().filter(Block::entity).count();
        }
    }

    static Template template(String path) throws IOException {
        CompoundTag root = NbtIo.readCompressed(DATA.resolve("structure").resolve(path + ".nbt"), NbtAccounter.unlimitedHeap());
        ListTag size = root.getListOrEmpty("size");
        ListTag palette = root.getListOrEmpty("palette");
        ListTag list = root.getListOrEmpty("blocks");
        Map<List<Integer>, Block> blocks = new HashMap<>();
        for (int index = 0; index < list.size(); index++) {
            CompoundTag block = list.getCompoundOrEmpty(index);
            ListTag pos = block.getListOrEmpty("pos");
            CompoundTag state = palette.getCompoundOrEmpty(block.getIntOr("state", -1));
            blocks.put(List.of(pos.getIntOr(0, 0), pos.getIntOr(1, 0), pos.getIntOr(2, 0)),
                    new Block(state.getStringOr("Name", ""), state.getCompoundOrEmpty("Properties"), block.contains("nbt")));
        }
        return new Template(new int[] {size.getIntOr(0, 0), size.getIntOr(1, 0), size.getIntOr(2, 0)}, blocks, root);
    }

    static JsonObject json(String path) throws IOException {
        return JsonParser.parseString(Files.readString(DATA.resolve(path))).getAsJsonObject();
    }

    static int[] ints(JsonElement element) {
        JsonArray array = element.getAsJsonArray();
        return new int[] {array.get(0).getAsInt(), array.get(1).getAsInt(), array.get(2).getAsInt()};
    }

    static void assertDoor(String what, Template template, int[] entrance, String facing) {
        Block block = template.at(entrance[0], entrance[1], entrance[2]);
        assertTrue(what + " 入口不是门：" + block, block != null && block.name().endsWith("_door"));
        assertEquals(what + " 不是门的下半", "lower", block.properties().getStringOr("half", ""));
        assertEquals(what + " 门朝向", facing, block.properties().getStringOr("facing", ""));
    }

    static boolean open(Block block) {
        return block == null || block.name().equals("minecraft:air") || block.name().endsWith("_carpet");
    }

    @Test
    public void chaijiaEntrancesAreOutwardDoorsAndBlockEntitiesSurvive() throws IOException {
        JsonObject structure = json("worldgen/structure/chaijia_village.json");
        JsonArray houses = structure.getAsJsonArray("houses");
        assertEquals(6, houses.size());
        for (JsonElement element : houses) {
            JsonObject house = element.getAsJsonObject();
            String id = house.get("id").getAsString();
            String path = house.get("template").getAsString().substring("meridian_wild_houses:".length());
            assertEquals("chaijia_village/" + id, path);
            Template template = template(path);
            int[] entrance = ints(house.get("entrance"));
            String facing = house.get("facing").getAsString();
            assertDoor(id, template, entrance, facing);
            // 门外一格还在模板里时是空的（院里或门口），门内侧也通：朝向没写反。
            int dx = switch (facing) { case "east" -> 1; case "west" -> -1; default -> 0; };
            int dz = switch (facing) { case "south" -> 1; case "north" -> -1; default -> 0; };
            int outX = entrance[0] + dx;
            int outZ = entrance[2] + dz;
            if (outX >= 0 && outZ >= 0 && outX < template.size()[0] && outZ < template.size()[2]) {
                assertTrue(id + " 门外被堵", open(template.at(outX, entrance[1], outZ)));
            }
            assertEquals(id + " 方块实体数", (long) CHAIJIA_BLOCK_ENTITIES.get(id), template.entities());
            // 每间的 y=0 都是整层实心地面，没有基岩。
            for (int x = 0; x < template.size()[0]; x++) {
                for (int z = 0; z < template.size()[2]; z++) {
                    Block ground = template.at(x, 0, z);
                    assertTrue(id + " 地面有洞 " + x + "," + z, ground != null && !ground.name().equals("minecraft:air"));
                }
            }
            assertFalse(id + " 有基岩", template.blocks().values().stream().anyMatch(block -> block.name().equals("minecraft:bedrock")));
        }
    }

    @Test
    public void chaijiaPathChancesLiveInStructureJson() throws IOException {
        // 本仓约定：生成几率写在 worldgen JSON，不在代码里写死。
        JsonObject structure = json("worldgen/structure/chaijia_village.json");
        for (String field : new String[] {"overgrown_percent", "exit_trail", "exit_trail_fade_percent"}) {
            assertTrue("柴家村结构 JSON 缺 " + field, structure.has(field));
        }
        assertEquals(15, structure.get("overgrown_percent").getAsInt());
        assertEquals(10, structure.get("exit_trail").getAsInt());
        assertEquals(60, structure.get("exit_trail_fade_percent").getAsInt());
    }

    @Test
    public void stationHousesMatchTheirSingleTemplatesAndEntrances() throws IOException {
        JsonObject structure = json("worldgen/structure/yinma_post.json");
        Template station = template("yinma_post/station");
        assertEquals(75, station.entities());
        JsonArray houses = structure.getAsJsonArray("houses");
        assertEquals(STATION_HOUSES.size(), houses.size());
        for (JsonElement element : houses) {
            JsonObject house = element.getAsJsonObject();
            String id = house.get("id").getAsString();
            int[] offset = ints(house.get("offset"));
            int[] size = ints(house.get("size"));
            int[] entrance = ints(house.get("entrance"));
            Template single = template("yinma_post/" + STATION_HOUSES.get(id));
            assertEquals(id + " 尺寸", List.of(single.size()[0], single.size()[1], single.size()[2]), List.of(size[0], size[1], size[2]));
            // 单屋模板的每个非空气方块都在整座模板对应位置上，连方块实体一起。
            for (Map.Entry<List<Integer>, Block> entry : single.blocks().entrySet()) {
                if (entry.getValue().name().equals("minecraft:air")) {
                    continue;
                }
                List<Integer> pos = entry.getKey();
                Block there = station.at(pos.get(0) + offset[0], pos.get(1) + offset[1], pos.get(2) + offset[2]);
                assertEquals(id + " 在 " + pos + " 对不上", entry.getValue(), there);
            }
            assertTrue(id + " 入口不在屋的范围里", entrance[0] >= offset[0] && entrance[0] < offset[0] + size[0]
                    && entrance[2] >= offset[2] && entrance[2] < offset[2] + size[2]);
            if (house.get("door").getAsBoolean()) {
                assertDoor(id, station, entrance, house.get("facing").getAsString());
            } else {
                Block floor = station.at(entrance[0], entrance[1] - 1, entrance[2]);
                assertTrue(id + " 入口脚下空", floor != null && !floor.name().equals("minecraft:air"));
                assertTrue(id + " 入口站不下人", open(station.at(entrance[0], entrance[1], entrance[2]))
                        && open(station.at(entrance[0], entrance[1] + 1, entrance[2])));
            }
        }
    }

    @Test
    public void stationBottomLayerKeepsNoAirAndSignNamesChaijia() throws IOException {
        Template station = template("yinma_post/station");
        assertFalse("底层空气没去掉", station.blocks().entrySet().stream()
                .anyMatch(entry -> entry.getKey().get(1) == 0 && entry.getValue().name().equals("minecraft:air")));
        String text = station.root().toString();
        assertTrue("路牌没写柴家村", text.contains("东通柴家村"));
    }

    @Test
    public void noNiujiaLeftInNamesOrContents() throws IOException {
        // 只查发行内容；本测试自己的断言文字不算。
        try (Stream<Path> files = Files.walk(Path.of("src/main"))) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                String name = file.toString().toLowerCase();
                assertFalse("文件名里还有 niu：" + file, name.contains("niu"));
                if (name.endsWith(".png")) {
                    // 图标等图片不是文字内容，只查文件名。
                    continue;
                }
                String content = file.toString().endsWith(".nbt")
                        ? NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap()).toString()
                        : Files.readString(file);
                assertFalse("内容里还有牛家：" + file, content.contains("牛家"));
                assertFalse("内容里还有 niu_jia / niujia：" + file, content.toLowerCase().contains("niujia")
                        || content.toLowerCase().contains("niu_jia"));
            }
        }
    }
}
