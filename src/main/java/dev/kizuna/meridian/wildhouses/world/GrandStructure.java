package dev.kizuna.meridian.wildhouses.world;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.kizuna.meridian.decor.prop.PropPlacement;
import dev.kizuna.meridian.wildhouses.WildHousesMod;
import dev.kizuna.meridian.wildhouses.api.SiteFrame;
import dev.kizuna.meridian.wildhouses.api.WildHouse;
import dev.kizuna.meridian.wildhouses.api.WildSettlement;
import dev.kizuna.meridian.wildhouses.api.WildSites;
import dev.kizuna.meridian.wildhouses.api.WildWorldgen;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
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
 * 切成几块拼起来的大件奇观，立在平地上（{@link GrandSite}）。整座居中压着候选区块，边对齐区块，四个转向里挑脚下最平的。
 * 原版一座结构从起点往外最多八个区块：连接坡那一圈，占地最宽 240 格。
 * 登记成只有一间屋的聚落，坐标、锚点都按整座算；自己带接坡，不走 {@link SettlementGroundwork} 的整地，也不清轮廓外的野树。
 */
public final class GrandStructure extends Structure implements WildStructure {
    private static final int WIDEST = 240;
    /** 粗看、细看各隔这么远量一处；轮廓边上每隔这么多列量一处。 */
    private static final int COARSE = 32;
    private static final int FINE = 16;
    private static final int RIM = 6;
    /** 估计地表和真地表最多当它差这么多格。 */
    private static final int ROUGH = 5;
    /** 轮廓里头的地可以比地面层高这么多（各块自带的空气清得掉）、低这么多（垫得起来）。 */
    private static final int ABOVE = 16;
    private static final int BELOW = 20;

    public static final MapCodec<GrandStructure> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            settingsCodec(instance),
            Identifier.CODEC.fieldOf("settlement").forGetter(structure -> structure.settlement),
            GrandSite.CODEC.fieldOf("site").forGetter(structure -> structure.site),
            Codec.intRange(0, 64).fieldOf("ground").forGetter(structure -> structure.ground),
            BlockPos.CODEC.fieldOf("entrance").forGetter(structure -> structure.entrance),
            WildHouse.Anchor.CODEC.listOf().optionalFieldOf("anchors", List.of()).forGetter(structure -> structure.anchors),
            PropPlacement.CODEC.listOf().optionalFieldOf("props", List.of()).forGetter(structure -> structure.props),
            Codec.intRange(0, 14).optionalFieldOf("max_slope", 10).forGetter(structure -> structure.maxSlope),
            Codec.intRange(0, 32).optionalFieldOf("clearance_chunks", 13).forGetter(structure -> structure.clearance),
            Codec.intRange(0, 32).optionalFieldOf("village_clearance_chunks", 15).forGetter(structure -> structure.villageClearance)
    ).apply(instance, GrandStructure::new));

    private final Identifier settlement;
    private final GrandSite site;
    private final int ground;
    private final BlockPos entrance;
    private final List<WildHouse.Anchor> anchors;
    private final List<PropPlacement> props;
    private final int maxSlope;
    private final int clearance;
    private final int villageClearance;

    private GrandStructure(StructureSettings settings, Identifier settlement, GrandSite site, int ground, BlockPos entrance,
                           List<WildHouse.Anchor> anchors, List<PropPlacement> props, int maxSlope, int clearance, int villageClearance) {
        super(settings);
        this.settlement = settlement;
        this.site = site;
        this.ground = ground;
        this.entrance = entrance;
        this.anchors = List.copyOf(anchors);
        this.props = List.copyOf(props);
        this.maxSlope = maxSlope;
        this.clearance = clearance;
        this.villageClearance = villageClearance;
        if (site.size().getX() > WIDEST || site.size().getZ() > WIDEST) {
            throw new IllegalArgumentException(settlement + " 占地 " + site.size().toShortString() + "，一座最宽 " + WIDEST);
        }
    }

    GrandSite site() {
        return site;
    }

    int ground() {
        return ground;
    }

    List<WildHouse.Anchor> anchors() {
        return anchors;
    }

    List<PropPlacement> props() {
        return props;
    }

    /** 这种聚落的大件结构；不是大件的为空。 */
    static Optional<GrandStructure> of(ServerLevel level, Identifier settlement) {
        return level.registryAccess().lookupOrThrow(Registries.STRUCTURE).getValue(settlement) instanceof GrandStructure grand
                ? Optional.of(grand) : Optional.empty();
    }

    @Override
    protected Optional<GenerationStub> findGenerationPoint(GenerationContext context) {
        return OldGround.keepOff(context, this, check(context).stub());
    }

    @Override
    public Verdict check(GenerationContext context) {
        if (!Neighbours.biomeAtCenter(context)) {
            return Verdict.no("biome");
        }
        if (!Neighbours.clear(context, this, clearance, villageClearance)) {
            return Verdict.no("clearance");
        }
        GeneratorTerrain terrain = GeneratorTerrain.of(context);
        Spot best = null;
        Spot nearest = null;
        for (Rotation rotation : Rotation.getShuffled(context.random())) {
            Spot spot = measure(terrain, SiteFrame.corner(footprint(context.chunkPos(), rotation, 0), rotation), rotation);
            if (spot == null) {
                continue;
            }
            nearest = nearest == null || spot.relief() < nearest.relief() ? spot : nearest;
            if (spot.relief() <= maxSlope && (best == null || spot.relief() < best.relief())) {
                best = spot;
            }
        }
        if (best == null) {
            return nearest == null ? Verdict.no("water") : new Verdict(Optional.empty(), "slope", nearest.relief());
        }
        Rotation rotation = best.rotation();
        BoundingBox box = footprint(context.chunkPos(), rotation, best.floor() - ground);
        if (box.minY() < context.heightAccessor().getMinY() || box.maxY() > context.heightAccessor().getMaxY()) {
            return Verdict.no("height");
        }
        if (WildWorldgen.reserved(context.seed(), box)) {
            return Verdict.no("reserved");
        }
        int floor = best.floor();
        return new Verdict(Optional.of(new GenerationStub(new BlockPos(context.chunkPos().getMiddleBlockX(), floor,
                context.chunkPos().getMiddleBlockZ()), builder -> pieces(context.chunkPos(), rotation, floor).forEach(builder::addPiece))), "ok", best.relief());
    }

    /** 居中压着 center、地面层在 floor 的整座：先是脚下的地，再是各块。 */
    List<StructurePiece> pieces(ChunkPos center, Rotation rotation, int floor) {
        BoundingBox box = footprint(center, rotation, floor - ground);
        BlockPos origin = SiteFrame.corner(box, rotation);
        List<StructurePiece> pieces = new ArrayList<>();
        pieces.add(new GrandGround(settlement, box, origin, rotation));
        site.parts().forEach(part -> pieces.add(new GrandPart(part, origin, rotation)));
        return pieces;
    }

    private record Spot(Rotation rotation, int floor, int relief) {}

    /** 居中压着 center 区块、边对齐区块的占地；底在 y。 */
    private BoundingBox footprint(ChunkPos center, Rotation rotation, int y) {
        boolean turned = rotation == Rotation.CLOCKWISE_90 || rotation == Rotation.COUNTERCLOCKWISE_90;
        int wide = turned ? site.size().getZ() : site.size().getX();
        int deep = turned ? site.size().getX() : site.size().getZ();
        int minX = center.getMinBlockX() - ((wide >> 4) - 1) / 2 * 16;
        int minZ = center.getMinBlockZ() - ((deep >> 4) - 1) / 2 * 16;
        return new BoundingBox(minX, y, minZ, minX + wide - 1, y + site.size().getY() - 1, minZ + deep - 1);
    }

    /** 量脚下这片地：轮廓里有水的为 null；地面层取轮廓边上的平均高，起伏是边上离它最远的一处（里头太高太低的也算进来）。 */
    private Spot measure(GeneratorTerrain terrain, BlockPos origin, Rotation rotation) {
        int low = Integer.MAX_VALUE;
        int high = Integer.MIN_VALUE;
        for (int x = COARSE / 2; x < site.size().getX(); x += COARSE) {
            for (int z = COARSE / 2; z < site.size().getZ(); z += COARSE) {
                if (site.inside(x, z)) {
                    BlockPos at = HousePiece.toWorld(new BlockPos(x, 0, z), rotation, origin);
                    int y = terrain.rough(at.getX(), at.getZ());
                    low = Math.min(low, y);
                    high = Math.max(high, y);
                }
            }
        }
        // 估出来都远不够平的，不必实量。
        if (high - low > ABOVE + BELOW + 2 * ROUGH) {
            return new Spot(rotation, 0, high - low);
        }
        long sum = 0;
        int count = 0;
        low = Integer.MAX_VALUE;
        high = Integer.MIN_VALUE;
        for (int i = 0; i < site.rim().size(); i += RIM) {
            BlockPos at = HousePiece.toWorld(site.rim().get(i), rotation, origin);
            if (terrain.water(at.getX(), at.getZ())) {
                return null;
            }
            int y = terrain.surface(at.getX(), at.getZ());
            low = Math.min(low, y);
            high = Math.max(high, y);
            sum += y;
            count++;
        }
        int floor = (int) Math.round((double) sum / count);
        int relief = Math.max(high - floor, floor - low);
        for (int x = FINE / 2; x < site.size().getX(); x += FINE) {
            for (int z = FINE / 2; z < site.size().getZ(); z += FINE) {
                if (!site.inside(x, z)) {
                    continue;
                }
                BlockPos at = HousePiece.toWorld(new BlockPos(x, 0, z), rotation, origin);
                if (terrain.water(at.getX(), at.getZ())) {
                    return null;
                }
                int over = terrain.surface(at.getX(), at.getZ()) - floor;
                if (over > ABOVE || over < -BELOW) {
                    relief = Math.max(relief, Math.abs(over));
                }
            }
        }
        return new Spot(rotation, floor, relief);
    }

    private Optional<GrandGround> ground(List<StructurePiece> pieces) {
        return pieces.stream().filter(GrandGround.class::isInstance).map(GrandGround.class::cast).findFirst();
    }

    @Override
    public Optional<WildSettlement> describe(List<StructurePiece> pieces) {
        return ground(pieces).map(piece -> {
            BoundingBox box = piece.footprint();
            SiteFrame frame = new SiteFrame(settlement, piece.origin(), piece.rotation());
            BlockPos center = new BlockPos((box.minX() + box.maxX()) / 2, piece.origin().getY() + ground, (box.minZ() + box.maxZ()) / 2);
            WildHouse house = new WildHouse(settlement.getPath(), box, frame.toWorld(entrance), frame.toWorld(Direction.NORTH), false,
                    anchors.stream().map(anchor -> new WildHouse.Anchor(anchor.name(), frame.toWorld(anchor.pos()))).toList());
            return new WildSettlement(WildSettlement.idOf(settlement, center), settlement, center, box, List.of(house));
        });
    }

    @Override
    public void afterPlace(WorldGenLevel level, StructureManager structureManager, ChunkGenerator generator, RandomSource random,
                           BoundingBox chunkBB, ChunkPos chunkPos, PiecesContainer pieces) {
        ground(pieces.pieces()).ifPresent(piece -> {
            WildWorldgen.placeProps(level, chunkBB, piece.origin(), piece.rotation(), props);
            WildSites.furnishing(level, new SiteFrame(settlement, piece.origin(), piece.rotation()), chunkBB);
        });
        SettlementRegistry.recordLater(level, this, pieces.pieces());
    }

    @Override
    public StructureType<?> type() {
        return WildHousesMod.GRAND;
    }
}
