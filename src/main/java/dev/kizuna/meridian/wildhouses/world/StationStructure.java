package dev.kizuna.meridian.wildhouses.world;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.kizuna.meridian.decor.prop.PropPlacement;
import dev.kizuna.meridian.wildhouses.WildHousesMod;
import dev.kizuna.meridian.wildhouses.api.WildHouse;
import dev.kizuna.meridian.wildhouses.api.WildSettlement;
import dev.kizuna.meridian.wildhouses.api.WildWorldgen;
import dev.kizuna.meridian.wildhouses.layout.HamletLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;

/**
 * 整座放下的聚落（饮马驿站）：一份大模板压在开阔平地上，随机转向；各屋在整座模板里的范围和入口写在结构 JSON 里。
 * 优先落在两座村子之间的路上（village_route），不在路上的按几率放行。
 */
public final class StationStructure extends Structure implements WildStructure {
    /** 地形按这个步长在占地上打格取样（含四边）。 */
    static final int SAMPLE_STEP = 8;
    static final String PIECE = "station";
    public static final MapCodec<StationStructure> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            settingsCodec(instance),
            Identifier.CODEC.fieldOf("settlement").forGetter(structure -> structure.settlement),
            Identifier.CODEC.fieldOf("template").forGetter(structure -> structure.template),
            StationHouseSpec.CODEC.listOf(1, 64).fieldOf("houses").forGetter(structure -> structure.houses),
            PropPlacement.CODEC.listOf().optionalFieldOf("props", List.of()).forGetter(structure -> structure.props),
            Codec.intRange(0, 32).optionalFieldOf("max_slope", 6).forGetter(structure -> structure.maxSlope),
            Codec.intRange(0, 64).optionalFieldOf("max_water_samples", 0).forGetter(structure -> structure.maxWater),
            Codec.intRange(0, 16).optionalFieldOf("clearance_chunks", 5).forGetter(structure -> structure.clearance),
            Codec.intRange(0, 32).optionalFieldOf("village_clearance_chunks", 9).forGetter(structure -> structure.villageClearance),
            Neighbours.Route.CODEC.optionalFieldOf("village_route").forGetter(structure -> structure.route)
    ).apply(instance, StationStructure::new));

    private final Identifier settlement;
    private final Identifier template;
    private final List<StationHouseSpec> houses;
    /** 整座模板坐标。 */
    private final List<PropPlacement> props;
    private final int maxSlope;
    private final int maxWater;
    private final int clearance;
    private final int villageClearance;
    private final Optional<Neighbours.Route> route;

    public StationStructure(StructureSettings settings, Identifier settlement, Identifier template, List<StationHouseSpec> houses,
                            List<PropPlacement> props, int maxSlope, int maxWater, int clearance, int villageClearance, Optional<Neighbours.Route> route) {
        super(settings);
        this.settlement = settlement;
        this.template = template;
        this.houses = List.copyOf(houses);
        this.props = List.copyOf(props);
        this.maxSlope = maxSlope;
        this.maxWater = maxWater;
        this.clearance = clearance;
        this.villageClearance = villageClearance;
        this.route = route;
    }

    public Identifier settlement() {
        return settlement;
    }

    public Identifier template() {
        return template;
    }

    public List<StationHouseSpec> houses() {
        return houses;
    }

    List<PropPlacement> props() {
        return props;
    }

    @Override
    protected Optional<GenerationStub> findGenerationPoint(GenerationContext context) {
        return OldGround.keepOff(context, this, check(context).stub());
    }

    /** 本区块为什么能或不能放驿站：分布统计用，和真正生成走同一套判定、同一条随机序列。 */
    @Override
    public Verdict check(GenerationContext context) {
        // 读取：便宜的在前。群系、路线（不在路上的按几率放行）、邻居。
        if (!Neighbours.biomeAtCenter(context)) {
            return Verdict.no("biome");
        }
        if (route.isPresent() && !Neighbours.onVillageRoute(context, route.get())
                && context.random().nextFloat() >= route.get().offRouteChance()) {
            return Verdict.no("route");
        }
        if (!Neighbours.clear(context, this, clearance, villageClearance)) {
            return Verdict.no("clearance");
        }
        ChunkPos chunk = context.chunkPos();
        Rotation rotation = Rotation.getRandom(context.random());
        Vec3i size = context.structureTemplateManager().getOrCreate(template).getSize();
        HamletLayout.Placement footprint = HamletLayout.at(new HamletLayout.Candidate(PIECE, size.getX(), size.getZ(), 0, 0,
                HamletLayout.Side.NORTH), rotation.ordinal(), chunk.getMiddleBlockX(), chunk.getMiddleBlockZ(), 0);

        // 计算：整片占地落水的取样点不超过 max_water_samples（驿站本就傍水饮马，小河沟由 terrain_adaptation 在地形噪声阶段填平），
        // 陆地取样的高差不超限，地基取陆地取样均值。坡地上的起伏同样由 terrain_adaptation 抹平。
        GeneratorTerrain terrain = new GeneratorTerrain(context);
        int low = Integer.MAX_VALUE;
        int high = Integer.MIN_VALUE;
        long sum = 0;
        int count = 0;
        int wet = 0;
        for (int x = footprint.minX(); ; x = Math.min(x + SAMPLE_STEP, footprint.maxX())) {
            for (int z = footprint.minZ(); ; z = Math.min(z + SAMPLE_STEP, footprint.maxZ())) {
                if (terrain.water(x, z)) {
                    if (++wet > maxWater) {
                        return Verdict.no("water");
                    }
                    if (z == footprint.maxZ()) {
                        break;
                    }
                    continue;
                }
                int y = terrain.surface(x, z);
                low = Math.min(low, y);
                high = Math.max(high, y);
                sum += y;
                count++;
                if (z == footprint.maxZ()) {
                    break;
                }
            }
            if (x == footprint.maxX()) {
                break;
            }
        }
        if (high - low > maxSlope) {
            return new Verdict(Optional.empty(), "slope", high - low);
        }
        int baseY = (int) Math.round((double) sum / count);
        BlockPos origin = new BlockPos(footprint.originX(), baseY, footprint.originZ());
        BlockPos center = new BlockPos((footprint.minX() + footprint.maxX()) / 2, baseY, (footprint.minZ() + footprint.maxZ()) / 2);
        return new Verdict(Optional.of(new GenerationStub(center, builder -> builder.addPiece(
                new HousePiece(context.structureTemplateManager(), template, PIECE, origin, rotation)))), "ok", high - low);
    }

    @Override
    public Optional<WildSettlement> describe(List<StructurePiece> pieces) {
        for (StructurePiece piece : pieces) {
            if (piece instanceof HousePiece station && PIECE.equals(station.house())) {
                List<WildHouse> found = new ArrayList<>();
                for (StationHouseSpec house : houses) {
                    BlockPos far = house.offset().offset(house.size()).offset(-1, -1, -1);
                    BoundingBox bounds = BoundingBox.fromCorners(station.toWorld(house.offset()), station.toWorld(far));
                    found.add(new WildHouse(house.id(), bounds, station.toWorld(house.entrance()),
                            station.rotation().rotate(house.facing()), house.door()));
                }
                BoundingBox box = station.getBoundingBox();
                BlockPos center = new BlockPos((box.minX() + box.maxX()) / 2, station.origin().getY(), (box.minZ() + box.maxZ()) / 2);
                return Optional.of(new WildSettlement(WildSettlement.idOf(settlement, center), settlement, center, box, found));
            }
        }
        return Optional.empty();
    }

    @Override
    public void afterPlace(WorldGenLevel level, StructureManager structureManager, ChunkGenerator generator, RandomSource random,
                           BoundingBox chunkBB, ChunkPos chunkPos, PiecesContainer pieces) {
        for (StructurePiece piece : pieces.pieces()) {
            if (piece instanceof HousePiece station && PIECE.equals(station.house())) {
                WildWorldgen.placeProps(level, chunkBB, station, props);
            }
        }
        SettlementRegistry.recordLater(level, this, pieces.pieces());
    }

    @Override
    public StructureType<?> type() {
        return WildHousesMod.STATION;
    }
}
