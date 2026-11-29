package dev.kizuna.meridian.wildhouses;

import com.mojang.serialization.MapCodec;
import dev.kizuna.meridian.wildhouses.world.ForeignLeaves;
import dev.kizuna.meridian.wildhouses.world.HamletStructure;
import dev.kizuna.meridian.wildhouses.world.HousePiece;
import dev.kizuna.meridian.wildhouses.world.PathPiece;
import dev.kizuna.meridian.wildhouses.world.SettlementRegistry;
import dev.kizuna.meridian.wildhouses.world.StationStructure;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType;

/** 「经脉 - 野外房屋结构」：柴家村、饮马驿站两种野外聚落的结构、世界生成和位置登记。 */
public final class WildHousesMod implements ModInitializer {
    public static final String MOD_ID = "meridian_wild_houses";
    public static final StructureType<HamletStructure> HAMLET = structure("hamlet", HamletStructure.CODEC);
    public static final StructureType<StationStructure> STATION = structure("station", StationStructure.CODEC);
    public static final StructurePieceType HOUSE_PIECE = Registry.register(BuiltInRegistries.STRUCTURE_PIECE, id("house"),
            (StructurePieceType.StructureTemplateType) HousePiece::new);
    public static final StructurePieceType PATH_PIECE = Registry.register(BuiltInRegistries.STRUCTURE_PIECE, id("path"),
            (StructurePieceType.ContextlessType) PathPiece::new);

    public static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(MOD_ID, path);
    }

    private static <S extends Structure> StructureType<S> structure(String path, MapCodec<S> codec) {
        return Registry.register(BuiltInRegistries.STRUCTURE_TYPE, id(path), () -> codec);
    }

    @Override
    public void onInitialize() {
        // 起点区块载入时补登，防止生成后、主线程登记前关服漏记；新生成的区块顺带清掉邻区块的树伸进聚落的野树叶。
        ServerChunkEvents.CHUNK_LOAD.register((level, chunk, generated) -> {
            SettlementRegistry.recordLoaded(level, chunk.getAllStarts());
            if (generated) {
                ForeignLeaves.queue(level, chunk.getPos());
            }
        });
        ServerTickEvents.END_LEVEL_TICK.register(ForeignLeaves::drain);
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> WildHousesCommand.register(dispatcher));
    }
}
