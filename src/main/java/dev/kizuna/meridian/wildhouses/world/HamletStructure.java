package dev.kizuna.meridian.wildhouses.world;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.kizuna.meridian.wildhouses.WildHousesMod;
import dev.kizuna.meridian.wildhouses.api.WildHouse;
import dev.kizuna.meridian.wildhouses.api.WildSettlement;
import dev.kizuna.meridian.wildhouses.api.WildWorldgen;
import dev.kizuna.meridian.wildhouses.layout.HamletLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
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
import net.minecraft.world.level.levelgen.structure.pieces.StructurePiecesBuilder;

/**
 * 荒村：从候选屋里挑几间，按地形散摆在区块中心的晒场周围，屋间铺土路。屋数、坡度、半径、间距和避让范围都在结构 JSON 里。
 */
public final class HamletStructure extends Structure implements WildStructure {
    public static final MapCodec<HamletStructure> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            settingsCodec(instance),
            Identifier.CODEC.fieldOf("settlement").forGetter(structure -> structure.settlement),
            HouseSpec.CODEC.listOf(1, 32).fieldOf("houses").forGetter(structure -> structure.houses),
            Codec.intRange(1, 32).optionalFieldOf("min_houses", 3).forGetter(structure -> structure.layout.minHouses()),
            Codec.intRange(1, 32).optionalFieldOf("max_houses", 6).forGetter(structure -> structure.layout.maxHouses()),
            Codec.intRange(0, 32).optionalFieldOf("max_slope", 4).forGetter(structure -> structure.layout.maxSlope()),
            Codec.intRange(8, 96).optionalFieldOf("radius", 28).forGetter(structure -> structure.layout.radius()),
            Codec.intRange(0, 16).optionalFieldOf("gap", 4).forGetter(structure -> structure.layout.gap()),
            Codec.intRange(1, 128).optionalFieldOf("attempts", 24).forGetter(structure -> structure.layout.attempts()),
            Codec.intRange(0, 100).fieldOf("overgrown_percent").forGetter(structure -> structure.layout.overgrownPercent()),
            Codec.intRange(0, 64).fieldOf("exit_trail").forGetter(structure -> structure.layout.exitTrail()),
            Codec.intRange(0, 100).fieldOf("exit_trail_fade_percent").forGetter(structure -> structure.layout.exitFadePercent()),
            Codec.intRange(0, 16).optionalFieldOf("clearance_chunks", 4).forGetter(structure -> structure.clearance),
            Codec.intRange(0, 32).optionalFieldOf("village_clearance_chunks", 8).forGetter(structure -> structure.villageClearance)
    ).apply(instance, HamletStructure::new));

    private final Identifier settlement;
    private final List<HouseSpec> houses;
    private final HamletLayout.Settings layout;
    private final int clearance;
    private final int villageClearance;
    private final Map<String, HouseSpec> byId;

    public HamletStructure(StructureSettings settings, Identifier settlement, List<HouseSpec> houses, int minHouses, int maxHouses,
                           int maxSlope, int radius, int gap, int attempts, int overgrownPercent, int exitTrail,
                           int exitFadePercent, int clearance, int villageClearance) {
        super(settings);
        this.settlement = settlement;
        this.houses = List.copyOf(houses);
        this.layout = new HamletLayout.Settings(minHouses, maxHouses, maxSlope, radius, gap, attempts,
                overgrownPercent, exitTrail, exitFadePercent);
        this.clearance = clearance;
        this.villageClearance = villageClearance;
        this.byId = this.houses.stream().collect(Collectors.toUnmodifiableMap(HouseSpec::id, Function.identity()));
    }

    public Identifier settlement() {
        return settlement;
    }

    public List<HouseSpec> houses() {
        return houses;
    }

    @Override
    protected Optional<GenerationStub> findGenerationPoint(GenerationContext context) {
        return OldGround.keepOff(context, this, check(context).stub());
    }

    /** 本区块为什么能或不能放荒村：分布统计用，和真正生成走同一套判定、同一条随机序列。 */
    @Override
    public Verdict check(GenerationContext context) {
        // 读取：群系、邻居先筛，再按候选屋的模板尺寸排布。
        if (!Neighbours.biomeAtCenter(context)) {
            return Verdict.no("biome");
        }
        if (!Neighbours.clear(context, this, clearance, villageClearance)) {
            return Verdict.no("clearance");
        }
        ChunkPos chunk = context.chunkPos();
        int centerX = chunk.getMiddleBlockX();
        int centerZ = chunk.getMiddleBlockZ();
        GeneratorTerrain terrain = new GeneratorTerrain(context);
        List<HamletLayout.Candidate> candidates = new ArrayList<>();
        for (HouseSpec house : houses) {
            Vec3i size = context.structureTemplateManager().getOrCreate(house.template()).getSize();
            candidates.add(new HamletLayout.Candidate(house.id(), size.getX(), size.getZ(), house.entrance().getX(),
                    house.entrance().getZ(), side(house)));
        }

        // 计算：排不下最少屋数、村心落水都不生成。
        RandomSource random = context.random();
        Optional<HamletLayout.Plan> plan = HamletLayout.plan(candidates, layout, terrain, random::nextInt, centerX, centerZ);
        if (plan.isEmpty()) {
            return Verdict.no(terrain.water(centerX, centerZ) ? "water" : "layout");
        }
        int centerY = terrain.surface(centerX, centerZ);
        BlockPos center = new BlockPos(centerX, centerY, centerZ);
        return new Verdict(Optional.of(new GenerationStub(center, builder -> build(builder, context, plan.get(), center))), "ok", -1);
    }

    private void build(StructurePiecesBuilder builder, GenerationContext context, HamletLayout.Plan plan, BlockPos center) {
        int minY = center.getY();
        int maxY = center.getY();
        for (HamletLayout.Placement placement : plan.houses()) {
            HouseSpec house = byId.get(placement.house().id());
            BlockPos origin = new BlockPos(placement.originX(), placement.baseY(), placement.originZ());
            builder.addPiece(new HousePiece(context.structureTemplateManager(), house.template(), house.id(), origin,
                    Rotation.values()[placement.quarters()]));
            minY = Math.min(minY, placement.baseY());
            maxY = Math.max(maxY, placement.baseY());
        }
        // 土路最后铺：落地时读的是屋子放下后的地表。
        builder.addPiece(new PathPiece(center, plan.path(), minY, maxY));
    }

    private static HamletLayout.Side side(HouseSpec house) {
        return switch (house.facing()) {
            case NORTH -> HamletLayout.Side.NORTH;
            case EAST -> HamletLayout.Side.EAST;
            case SOUTH -> HamletLayout.Side.SOUTH;
            default -> HamletLayout.Side.WEST;
        };
    }

    @Override
    public Optional<WildSettlement> describe(List<StructurePiece> pieces) {
        BlockPos center = null;
        List<WildHouse> found = new ArrayList<>();
        for (StructurePiece piece : pieces) {
            if (piece instanceof PathPiece path) {
                center = path.center();
            } else if (piece instanceof HousePiece house && byId.containsKey(house.house())) {
                HouseSpec spec = byId.get(house.house());
                found.add(new WildHouse(spec.id(), house.getBoundingBox(), house.toWorld(spec.entrance()),
                        house.rotation().rotate(spec.facing()), spec.door()));
            }
        }
        if (center == null || found.isEmpty()) {
            return Optional.empty();
        }
        BoundingBox bounds = StructurePiece.createBoundingBox(pieces.stream());
        return Optional.of(new WildSettlement(WildSettlement.idOf(settlement, center), settlement, center, bounds, found));
    }

    @Override
    public void afterPlace(WorldGenLevel level, StructureManager structureManager, ChunkGenerator generator, RandomSource random,
                           BoundingBox chunkBB, ChunkPos chunkPos, PiecesContainer pieces) {
        for (StructurePiece piece : pieces.pieces()) {
            if (piece instanceof HousePiece house && byId.containsKey(house.house())) {
                WildWorldgen.placeProps(level, chunkBB, house, byId.get(house.house()).props());
            }
        }
        SettlementRegistry.recordLater(level, this, pieces.pieces());
    }

    @Override
    public StructureType<?> type() {
        return WildHousesMod.HAMLET;
    }
}
