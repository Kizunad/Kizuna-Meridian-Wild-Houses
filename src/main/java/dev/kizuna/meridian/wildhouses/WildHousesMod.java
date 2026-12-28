package dev.kizuna.meridian.wildhouses;

import com.mojang.serialization.MapCodec;
import dev.kizuna.meridian.wildhouses.world.ForeignLeaves;
import dev.kizuna.meridian.wildhouses.world.GrandGround;
import dev.kizuna.meridian.wildhouses.world.GrandPart;
import dev.kizuna.meridian.wildhouses.world.GrandStructure;
import dev.kizuna.meridian.wildhouses.world.HamletStructure;
import dev.kizuna.meridian.wildhouses.world.HousePiece;
import dev.kizuna.meridian.wildhouses.world.PathPiece;
import dev.kizuna.meridian.wildhouses.world.SiteHill;
import dev.kizuna.meridian.wildhouses.world.SettlementGroundwork;
import dev.kizuna.meridian.wildhouses.world.SettlementRegistry;
import dev.kizuna.meridian.wildhouses.world.SiteStructure;
import dev.kizuna.meridian.wildhouses.world.StationStructure;
import dev.kizuna.meridian.wildhouses.world.TemplatePreload;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType;

/** 「经脉 - 野外房屋结构」：柴家村、饮马驿站两种野外聚落和路边小景的结构、世界生成和位置登记。 */
public final class WildHousesMod implements ModInitializer {
    public static final String MOD_ID = "meridian_wild_houses";
    public static final StructureType<HamletStructure> HAMLET = structure("hamlet", HamletStructure.CODEC);
    public static final StructureType<StationStructure> STATION = structure("station", StationStructure.CODEC);
    public static final StructureType<SiteStructure> SITE = structure("site", SiteStructure.CODEC);
    public static final StructureType<GrandStructure> GRAND = structure("grand", GrandStructure.CODEC);
    public static final StructurePieceType HOUSE_PIECE = Registry.register(BuiltInRegistries.STRUCTURE_PIECE, id("house"),
            (StructurePieceType.StructureTemplateType) HousePiece::new);
    public static final StructurePieceType PATH_PIECE = Registry.register(BuiltInRegistries.STRUCTURE_PIECE, id("path"),
            (StructurePieceType.ContextlessType) PathPiece::new);
    public static final StructurePieceType HILL_PIECE = Registry.register(BuiltInRegistries.STRUCTURE_PIECE, id("hill"),
            (StructurePieceType.ContextlessType) SiteHill::new);
    public static final StructurePieceType PART_PIECE = Registry.register(BuiltInRegistries.STRUCTURE_PIECE, id("part"),
            (StructurePieceType.ContextlessType) dev.kizuna.meridian.wildhouses.world.SitePart::new);

    public static final StructurePieceType GRAND_PART_PIECE = Registry.register(BuiltInRegistries.STRUCTURE_PIECE, id("grand_part"),
            (StructurePieceType.ContextlessType) GrandPart::new);
    public static final StructurePieceType GRAND_GROUND_PIECE = Registry.register(BuiltInRegistries.STRUCTURE_PIECE, id("grand_ground"),
            (StructurePieceType.ContextlessType) GrandGround::new);

    public static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(MOD_ID, path);
    }

    private static <S extends Structure> StructureType<S> structure(String path, MapCodec<S> codec) {
        return Registry.register(BuiltInRegistries.STRUCTURE_TYPE, id(path), () -> codec);
    }

    @Override
    public void onInitialize() {
        TemplatePreload.register();
        dev.kizuna.meridian.wildhouses.api.SitePlacement.register();
        // 定点聚落（镇）的候选点：主世界载入时（生成出生点之前）定下老存档里哪些作废，关服时清掉发布的结论。
        // 其余聚落和野外地点落的时候各自看占地，要先知道有哪些维度。
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents.LOAD.register((server, level) -> {
            dev.kizuna.meridian.wildhouses.world.OldGround.opened(level);
            dev.kizuna.meridian.wildhouses.world.SiteLedger.decide(level);
        });
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            dev.kizuna.meridian.wildhouses.world.SiteLedger.forget();
            dev.kizuna.meridian.wildhouses.world.OldGround.forget();
        });
        // 起点区块载入时补登，防止生成后、主线程登记前关服漏记；新生成的区块顺带清掉邻区块的树伸进聚落的野树叶。
        ServerChunkEvents.CHUNK_LOAD.register((level, chunk, generated) -> {
            SettlementRegistry.recordLoaded(level, chunk.getAllStarts());
            if (generated) {
                ForeignLeaves.queue(level, chunk.getPos());
            }
            SettlementGroundwork.chunkLoaded(level, chunk.getPos());
        });
        ServerTickEvents.END_LEVEL_TICK.register(ForeignLeaves::drain);
        // 聚落整片区块都载入后，按时间限清整树、整出口平地和边上接坡（世界生成时一个区块够不着邻区块）。
        ServerTickEvents.END_SERVER_TICK.register(SettlementGroundwork::tick);
        // 整地设置开服时读好，别让头一刻整地去读资源文件。
        ServerLifecycleEvents.SERVER_STARTING.register(server -> {
            dev.kizuna.meridian.wildhouses.world.GroundSettings.current();
            // 整地要走的类在后台先定义好，主线程开工时不再头一回载类。
            dev.kizuna.meridian.wildhouses.world.ClassWarmup.start();
        });
        ServerLifecycleEvents.SERVER_STARTED.register(SettlementGroundwork::rehearseLight);
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            SettlementGroundwork.clear();
            GrandPart.forgetRead();
        });
        ServerLifecycleEvents.END_DATA_PACK_RELOAD.register((server, resources, success) -> GrandPart.forgetRead());
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> WildHousesCommand.register(dispatcher));
    }
}
