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
import dev.kizuna.meridian.wildhouses.layout.HamletLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;

/**
 * 野外地点：一份模板就是一处（茶棚、渡口、碑林……），登记成只有一间屋的聚落，功能锚点写在结构 JSON 里。
 * 在候选区块附近按 {@link Embed} 挑地方：平地类挑高差最小的一处；水边类挑正面踩岸、背面全是水的一处，
 * 模板的水面层对齐世界的水面；桥挑两岸一样高、中间一条河或一道沟的一处；崖壁类挑门前平、背后山高的一处；贴崖类挑一面陡坡；峰顶类挑附近最高的山头；地下类挑一片平地。
 */
public final class SiteStructure extends Structure implements WildStructure {
    static final String PIECE = "site";
    /** 平地类在候选区块中心周围这么多格里挑，挑这么多次。 */
    private static final int SPREAD = 24;
    private static final int TRIES = 16;
    /** 起伏不超过这么多就不再往下挑。 */
    private static final int FLAT = 1;
    private static final int STEP = 4;
    /** 占地外再看这么多格：边上就是坎或水的不要。 */
    private static final int MARGIN = 2;
    /** 水边类往外找这么远；模板外头再往外这么多格还得是水。 */
    private static final int SHORE_SPREAD = 32;
    private static final int OPEN_WATER = 4;
    /** 水边类正面外头这么多格得是旱地。 */
    private static final int FRONT = 8;

    /** 桥：两头外面这么多格还得是能走的地，和桥头最多差这么多格；桥两侧这么远的地方也得是河。 */
    private static final int BRIDGE_ROAD = 3;
    private static final int BRIDGE_STEP = 2;
    private static final int BRIDGE_SIDE = 8;
    /** 桥头那片陆地至少连着这么多处（一处 STEP×STEP 格，合两百多格地）。 */
    private static final int BRIDGE_LAND = 16;

    /** 崖壁、贴崖类往外找这么远；门前往外再看这么多格，起伏不超过这么多。 */
    private static final int CLIFF_SPREAD = 48;
    private static final int FORECOURT = 8;
    private static final int FORECOURT_SLOPE = 3;
    /** 附近高低差不到这么多就没有崖，不细找。 */
    private static final int CLIFF_LEAST = 8;
    /** 估计地表和真地表最多当它差这么多格。 */
    private static final int ROUGH = 5;
    /** 贴崖：台面离崖脚这么高；崖顶至少再高出台面这么多。 */
    private static final int LEDGE_RISE = 8;
    private static final int LEDGE_BACK = 5;

    /** 峰顶：占地外这么远的八个方向里，至少这么多个比山头低这么多格，才算孤峰。 */
    private static final int PEAK_OUT = 12;
    private static final int PEAK_SIDES = 6;
    private static final int PEAK_FALL = 8;

    /** 跨涧：正中和前后两侧比桥头至少低这么多格；两头最多差几格；桥头外的山最多比桥头高几格（再高就把桥面埋了）。 */
    private static final int GORGE_DEEP = 10;
    private static final int GORGE_ENDS = 7;
    private static final int GORGE_BURY = 3;
    private static final int GORGE_SIDE = 8;
    /** 桥头从模板两边往里量这么多格。 */
    private static final int GORGE_BANK = 5;

    /** 怎么嵌进地形。 */
    public enum Embed implements StringRepresentable {
        FLAT, SHORE, SPAN, CLIFF, LEDGE, PEAK, GORGE, UNDER;
        public static final Codec<Embed> CODEC = StringRepresentable.fromEnum(Embed::values);

        @Override
        public String getSerializedName() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    /**
     * 桥跨过去的那条河或沟。
     * @param gap      河沟的宽允许 [最窄, 最宽]，整个落在悬空那一段里
     * @param waterY   水面允许在模板的第几层 [最低, 最高]
     * @param endsDiff 两岸最多差几格
     * @param dry      没有水的干沟，沟底比桥头低这么多格也算；0 是只跨水
     */
    public record Span(List<Integer> gap, List<Integer> waterY, int endsDiff, int dry) {
        static final Codec<Span> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.INT.listOf(2, 2).fieldOf("gap").forGetter(Span::gap),
                Codec.INT.listOf(2, 2).fieldOf("water_y").forGetter(Span::waterY),
                Codec.INT.optionalFieldOf("ends_diff", 1).forGetter(Span::endsDiff),
                Codec.INT.optionalFieldOf("dry", 0).forGetter(Span::dry)
        ).apply(instance, Span::new));
    }

    /** 水面、地面会不会结冰积雪。 */
    public enum Climate implements StringRepresentable {
        ANY, THAWED, FROZEN;
        static final Codec<Climate> CODEC = StringRepresentable.fromEnum(Climate::values);

        @Override
        public String getSerializedName() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    /**
     * 对四周的挑剔。
     * @param climate 占地正中和往外 reach 格的八个方向，都得是不结冰的，或都得是下雪的
     * @param wooded  八个方向里至少 {@link #WOODED} 处的群系也在本结构的名单里（伐木场周围得有林子）
     * @param mixed   模板沿边自带的土石掺成当地的地皮
     */
    public record Setting(Climate climate, int reach, boolean wooded, boolean mixed) {
        static final Setting ANY = new Setting(Climate.ANY, 16, false, false);
        static final Codec<Setting> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Climate.CODEC.optionalFieldOf("climate", Climate.ANY).forGetter(Setting::climate),
                Codec.intRange(1, 48).optionalFieldOf("reach", 16).forGetter(Setting::reach),
                Codec.BOOL.optionalFieldOf("wooded", false).forGetter(Setting::wooded),
                Codec.BOOL.optionalFieldOf("mixed", false).forGetter(Setting::mixed)
        ).apply(instance, Setting::new));
    }

    /**
     * 占地要多平、离别处多远；在 JSON 里和其余各项写在同一层。
     * @param maxSlope         占地上最多高低差几格
     * @param clearance        离别的聚落几个区块
     * @param villageClearance 离村子几个区块
     */
    public record Room(int maxSlope, int clearance, int villageClearance) {
        static final MapCodec<Room> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
                Codec.intRange(0, 32).optionalFieldOf("max_slope", 5).forGetter(Room::maxSlope),
                Codec.intRange(0, 16).optionalFieldOf("clearance_chunks", 5).forGetter(Room::clearance),
                Codec.intRange(0, 32).optionalFieldOf("village_clearance_chunks", 7).forGetter(Room::villageClearance)
        ).apply(instance, Room::new));
    }

    private static final int WOODED = 6;

    private static final Codec<SiteHill.Shape> SHAPE = RecordCodecBuilder.create(instance -> instance.group(
            Codec.INT.fieldOf("front").forGetter(SiteHill.Shape::front),
            Codec.INT.listOf().optionalFieldOf("open_x", List.of()).forGetter(SiteHill.Shape::openX),
            Codec.INT.listOf().fieldOf("roof").forGetter(SiteHill.Shape::roof)
    ).apply(instance, SiteHill.Shape::new));

    public static final MapCodec<SiteStructure> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            settingsCodec(instance),
            Identifier.CODEC.fieldOf("settlement").forGetter(structure -> structure.settlement),
            Identifier.CODEC.fieldOf("template").forGetter(structure -> structure.template),
            BlockPos.CODEC.fieldOf("entrance").forGetter(structure -> structure.entrance),
            Codec.BOOL.optionalFieldOf("door", false).forGetter(structure -> structure.door),
            WildHouse.Anchor.CODEC.listOf().optionalFieldOf("anchors", List.of()).forGetter(structure -> structure.anchors),
            HousePiece.Water.CODEC.optionalFieldOf("water").forGetter(structure -> structure.water),
            Span.CODEC.optionalFieldOf("span").forGetter(structure -> structure.span),
            Embed.CODEC.optionalFieldOf("embed", Embed.FLAT).forGetter(structure -> structure.embed),
            Codec.intRange(0, 64).optionalFieldOf("ground", 0).forGetter(structure -> structure.ground),
            SHAPE.optionalFieldOf("hill").forGetter(structure -> structure.hill),
            SitePart.Joined.CODEC.optionalFieldOf("joined").forGetter(structure -> structure.joined),
            PropPlacement.CODEC.listOf().optionalFieldOf("props", List.of()).forGetter(structure -> structure.props),
            Room.CODEC.forGetter(structure -> structure.room),
            Setting.CODEC.optionalFieldOf("setting", Setting.ANY).forGetter(structure -> structure.setting)
    ).apply(instance, SiteStructure::new));

    private final Identifier settlement;
    private final Identifier template;
    private final BlockPos entrance;
    private final boolean door;
    private final List<WildHouse.Anchor> anchors;
    private final Optional<HousePiece.Water> water;
    private final Optional<Span> span;
    private final Embed embed;
    private final int ground;
    private final Optional<SiteHill.Shape> hill;
    private final Optional<SitePart.Joined> joined;
    /** 主模板坐标；拼上去的那份的摆件也换算进来了。 */
    private final List<PropPlacement> props;
    private final Room room;
    private final Setting setting;

    public SiteStructure(StructureSettings settings, Identifier settlement, Identifier template, BlockPos entrance, boolean door,
                         List<WildHouse.Anchor> anchors, Optional<HousePiece.Water> water, Optional<Span> span, Embed embed, int ground,
                         Optional<SiteHill.Shape> hill,
                         Optional<SitePart.Joined> joined, List<PropPlacement> props, Room room, Setting setting) {
        super(settings);
        this.settlement = settlement;
        this.template = template;
        this.entrance = entrance;
        this.door = door;
        this.anchors = List.copyOf(anchors);
        this.water = water;
        this.span = span;
        this.embed = embed;
        this.ground = ground;
        this.hill = hill;
        this.joined = joined;
        this.props = List.copyOf(props);
        if (water.isPresent() != (embed == Embed.SHORE || embed == Embed.SPAN) || span.isPresent() != (embed == Embed.SPAN)
                || hill.isPresent() != (embed == Embed.CLIFF || embed == Embed.LEDGE || embed == Embed.PEAK || embed == Embed.GORGE)) {
            throw new IllegalArgumentException(template + " 的 embed 是 " + embed.getSerializedName() + "，water、span 或 hill 和它对不上");
        }
        if (joined.isPresent() && embed != Embed.FLAT) {
            throw new IllegalArgumentException(template + " 拼了 " + joined.get().template() + "，只有平地类能拼");
        }
        this.room = room;
        this.setting = setting;
    }

    public Identifier settlement() {
        return settlement;
    }

    public Identifier template() {
        return template;
    }

    public List<WildHouse.Anchor> anchors() {
        return anchors;
    }

    List<PropPlacement> props() {
        return props;
    }

    public Embed embed() {
        return embed;
    }

    public Optional<HousePiece.Water> water() {
        return water;
    }

    public Optional<Span> span() {
        return span;
    }

    /** 模板沿边的土石掺不掺成当地的地皮。 */
    boolean mixed() {
        return setting.mixed();
    }

    /** 地面层在模板里的 y。 */
    public int ground() {
        return ground;
    }

    /** 山从模板的哪一排起；不嵌在崖里的是 0。 */
    int front() {
        return hill.map(SiteHill.Shape::front).orElse(0);
    }

    /** 这种聚落的野外地点结构；不是野外地点的为空。 */
    static Optional<SiteStructure> of(net.minecraft.server.level.ServerLevel level, Identifier settlement) {
        return level.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.STRUCTURE).getValue(settlement)
                instanceof SiteStructure site ? Optional.of(site) : Optional.empty();
    }

    @Override
    protected Optional<GenerationStub> findGenerationPoint(GenerationContext context) {
        return OldGround.keepOff(context, this, check(context).stub());
    }

    @Override
    public Verdict check(GenerationContext context) {
        // 便宜的在前。水边、崖壁类不一定落在区块中心，先粗看附近有没有合适的群系，挑到的每一处再按落点核。
        boolean near = embed == Embed.FLAT || embed == Embed.UNDER;
        if (near ? !Neighbours.biomeAtCenter(context) : !Neighbours.biomeAround(context, CLIFF_SPREAD + STEP * STEP)) {
            return Verdict.no("biome");
        }
        if (!Neighbours.clear(context, this, room.clearance(), room.villageClearance())) {
            return Verdict.no("clearance");
        }
        Vec3i alone = context.structureTemplateManager().getOrCreate(template).getSize();
        Vec3i size = joined.map(part -> part.reach(alone)).orElse(alone);
        GeneratorTerrain terrain = GeneratorTerrain.of(context);
        Spot best = switch (embed) {
            case SHORE -> shore(context, terrain, size, water.orElseThrow());
            case SPAN -> bridge(context, terrain, size, water.orElseThrow(), span.orElseThrow());
            case CLIFF -> cliff(context, terrain, size);
            case LEDGE -> ledge(context, terrain, size);
            case PEAK -> peak(context, terrain, size);
            case GORGE -> gorge(context, terrain, size);
            // 地下的按最低处算：别处高出来的土留着，洞顶不会露出地面。
            case UNDER -> Optional.ofNullable(flat(context, terrain, size))
                    .map(spot -> new Spot(spot.footprint(), spot.rotation(), spot.low(), spot.low(), spot.relief())).orElse(null);
            case FLAT -> flat(context, terrain, size);
        };
        if (best == null) {
            return Verdict.no(hill.isPresent() ? "cliff" : "water");
        }
        if (best.relief() > room.maxSlope()) {
            return new Verdict(Optional.empty(), "slope", best.relief());
        }
        if (!suits(context, terrain, best.center())) {
            return Verdict.no("setting");
        }
        HamletLayout.Placement footprint = best.footprint();
        if (WildWorldgen.reserved(context.seed(), new BoundingBox(footprint.minX(), best.baseY(), footprint.minZ(),
                footprint.maxX(), best.baseY() + size.getY(), footprint.maxZ()))) {
            return Verdict.no("reserved");
        }
        Rotation rotation = best.rotation();
        BlockPos origin = new BlockPos(footprint.originX(), best.baseY() - ground, footprint.originZ());
        BlockPos center = best.center();
        return new Verdict(Optional.of(new GenerationStub(center, builder ->
                pieces(context.structureTemplateManager(), origin, rotation).forEach(builder::addPiece))), "ok", best.relief());
    }

    /** 落点和四周合不合 {@link Setting}。 */
    private boolean suits(GenerationContext context, GeneratorTerrain terrain, BlockPos center) {
        if (setting.climate() == Climate.ANY && !setting.wooded()) {
            return true;
        }
        int sea = context.chunkGenerator().getSeaLevel();
        int like = 0;
        for (int side = -1; side < 8; side++) {
            double angle = Math.PI * side / 4;
            int x = center.getX() + (side < 0 ? 0 : (int) Math.round(Math.cos(angle) * setting.reach()));
            int z = center.getZ() + (side < 0 ? 0 : (int) Math.round(Math.sin(angle) * setting.reach()));
            BlockPos at = new BlockPos(x, terrain.surface(x, z) + 1, z);
            Holder<Biome> biome = terrain.biome(at.getX(), at.getY(), at.getZ());
            if (setting.climate() != Climate.ANY && biome.value().coldEnoughToSnow(at, sea) != (setting.climate() == Climate.FROZEN)) {
                return false;
            }
            like += side >= 0 && context.validBiome().test(biome) ? 1 : 0;
        }
        return !setting.wooded() || like >= WOODED;
    }

    Optional<SitePart.Joined> joined() {
        return joined;
    }

    /** 落在 origin 的结构块：要盖山的先盖山，再落模板，最后落拼上去的。 */
    List<StructurePiece> pieces(StructureTemplateManager templates, BlockPos origin, Rotation rotation) {
        List<StructurePiece> pieces = new ArrayList<>();
        hill.ifPresent(shape -> pieces.add(new SiteHill(origin, rotation, templates.getOrCreate(template).getSize(), ground, shape)));
        HousePiece main = new HousePiece(templates, template, PIECE, origin, rotation, water, ground,
                embed == Embed.LEDGE || embed == Embed.PEAK || embed == Embed.GORGE, setting.mixed(), embed == Embed.UNDER);
        pieces.add(main);
        joined.ifPresent(part -> pieces.add(new SitePart(part, origin, rotation, origin.getY() + ground, main.getBoundingBox())));
        return pieces;
    }

    /** 挑中的一处：占地、转向、地面层的高、占地里最低处、起伏（崖壁类是山体最多差几格盖不住洞顶）。 */
    private record Spot(HamletLayout.Placement footprint, Rotation rotation, int baseY, int low, int relief) {
        BlockPos center() {
            return new BlockPos((footprint.minX() + footprint.maxX()) / 2, baseY, (footprint.minZ() + footprint.maxZ()) / 2);
        }

        /** 占地正中的群系合不合适；原版最后就按这一处核。 */
        boolean fits(GenerationContext context, GeneratorTerrain terrain) {
            BlockPos at = center();
            return context.validBiome().test(terrain.biome(at.getX(), at.getY(), at.getZ()));
        }
    }

    private static HamletLayout.Placement at(Vec3i size, Rotation rotation, int x, int z) {
        return HamletLayout.at(new HamletLayout.Candidate(PIECE, size.getX(), size.getZ(), 0, 0, HamletLayout.Side.NORTH),
                rotation.ordinal(), x, z, 0);
    }

    /** 候选区块附近没有水、起伏最小的一处；处处有水时为 null。 */
    private static Spot flat(GenerationContext context, GeneratorTerrain terrain, Vec3i size) {
        RandomSource random = context.random();
        Rotation rotation = Rotation.getRandom(random);
        Spot best = null;
        for (int attempt = 0; attempt < TRIES && (best == null || best.relief() > FLAT); attempt++) {
            int x = context.chunkPos().getMiddleBlockX() + (attempt == 0 ? 0 : random.nextInt(2 * SPREAD + 1) - SPREAD);
            int z = context.chunkPos().getMiddleBlockZ() + (attempt == 0 ? 0 : random.nextInt(2 * SPREAD + 1) - SPREAD);
            Spot spot = level(terrain, at(size, rotation, x, z), rotation);
            if (spot != null && (best == null || spot.relief() < best.relief()) && spot.fits(context, terrain)) {
                best = spot;
            }
        }
        return best;
    }

    /** 量一块占地（连外圈）：有水为 null。 */
    private static Spot level(GeneratorTerrain terrain, HamletLayout.Placement footprint, Rotation rotation) {
        int low = Integer.MAX_VALUE;
        int high = Integer.MIN_VALUE;
        long sum = 0;
        int count = 0;
        int maxX = footprint.maxX() + MARGIN;
        int maxZ = footprint.maxZ() + MARGIN;
        for (int x = footprint.minX() - MARGIN; x < maxX + STEP; x += STEP) {
            for (int z = footprint.minZ() - MARGIN; z < maxZ + STEP; z += STEP) {
                int atX = Math.min(x, maxX);
                int atZ = Math.min(z, maxZ);
                if (terrain.water(atX, atZ)) {
                    return null;
                }
                int y = terrain.surface(atX, atZ);
                low = Math.min(low, y);
                high = Math.max(high, y);
                sum += y;
                count++;
            }
        }
        return new Spot(footprint, rotation, (int) Math.round((double) sum / count), low, high - low);
    }

    /** 附近粗看一遍，高低差不到 least 就不用细找。 */
    private static boolean gentle(GenerationContext context, GeneratorTerrain terrain, int least) {
        // 估计地表差几格：估出来都远不够的，不必实量。
        return spread(context, terrain::rough) < least - ROUGH || spread(context, terrain::surface) < least;
    }

    private static int spread(GenerationContext context, java.util.function.IntBinaryOperator surface) {
        int low = Integer.MAX_VALUE;
        int high = Integer.MIN_VALUE;
        for (int x = -CLIFF_SPREAD; x <= CLIFF_SPREAD; x += 3 * STEP) {
            for (int z = -CLIFF_SPREAD; z <= CLIFF_SPREAD; z += 3 * STEP) {
                int y = surface.applyAsInt(context.chunkPos().getMiddleBlockX() + x, context.chunkPos().getMiddleBlockZ() + z);
                low = Math.min(low, y);
                high = Math.max(high, y);
            }
        }
        return high - low;
    }

    /** 候选区块附近门前平、背后山最能盖住洞壳的一处；没有山时为 null。 */
    private Spot cliff(GenerationContext context, GeneratorTerrain terrain, Vec3i size) {
        if (gentle(context, terrain, CLIFF_LEAST)) {
            return null;
        }
        Spot best = null;
        for (Rotation rotation : Rotation.getShuffled(context.random())) {
            for (int x = -CLIFF_SPREAD; x <= CLIFF_SPREAD; x += STEP) {
                for (int z = -CLIFF_SPREAD; z <= CLIFF_SPREAD; z += STEP) {
                    Spot spot = face(terrain, at(size, rotation, context.chunkPos().getMiddleBlockX() + x,
                            context.chunkPos().getMiddleBlockZ() + z), rotation, size, best == null ? room.maxSlope() : best.relief() - 1);
                    if (spot != null && spot.fits(context, terrain)) {
                        best = spot;
                        if (best.relief() <= FLAT) {
                            return best;
                        }
                    }
                }
            }
        }
        return best;
    }

    /** 量一处崖：门前（往外 {@link #FORECOURT} 格）没水、平；洞壳每一格上头的山最多差 most 格盖不住。 */
    private Spot face(GeneratorTerrain terrain, HamletLayout.Placement footprint, Rotation rotation, Vec3i size, int most) {
        SiteHill.Shape shape = hill.orElseThrow();
        BlockPos origin = new BlockPos(footprint.originX(), 0, footprint.originZ());
        int low = Integer.MAX_VALUE;
        int high = Integer.MIN_VALUE;
        for (int z = -FORECOURT; z < shape.front(); z += STEP) {
            for (int x = shape.openX().getFirst(); x < shape.openX().getLast() + STEP; x += STEP) {
                BlockPos at = HousePiece.toWorld(new BlockPos(Math.min(x, shape.openX().getLast()), 0, z), rotation, origin);
                if (terrain.water(at.getX(), at.getZ())) {
                    return null;
                }
                int y = terrain.surface(at.getX(), at.getZ());
                low = Math.min(low, y);
                high = Math.max(high, y);
                if (high - low > FORECOURT_SLOPE) {
                    return null;
                }
            }
        }
        int baseY = (low + high) / 2;
        int across = Mth.positiveCeilDiv(size.getX(), SiteHill.CELL);
        int lack = 0;
        for (int cell = 0; cell < shape.roof().size(); cell++) {
            int roof = shape.roof().get(cell);
            int z = cell / across * SiteHill.CELL + SiteHill.CELL / 2;
            if (roof < 0 || z < shape.front()) {
                continue;
            }
            BlockPos at = HousePiece.toWorld(new BlockPos(Math.min(cell % across * SiteHill.CELL + SiteHill.CELL / 2, size.getX() - 1), 0,
                    Math.min(z, size.getZ() - 1)), rotation, origin);
            if (terrain.water(at.getX(), at.getZ())) {
                return null;
            }
            lack = Math.max(lack, baseY - ground + roof + 1 - terrain.surface(at.getX(), at.getZ()));
            if (lack > most) {
                return null;
            }
        }
        return new Spot(footprint, rotation, baseY, low, lack);
    }

    /** 候选区块附近最陡的一面坡，台子贴在离坡脚 {@link #LEDGE_RISE} 格高的地方；没有够高的坡时为 null。 */
    private Spot ledge(GenerationContext context, GeneratorTerrain terrain, Vec3i size) {
        int least = LEDGE_RISE + LEDGE_BACK;
        if (gentle(context, terrain, least)) {
            return null;
        }
        Spot best = null;
        int steepest = least - 1;
        for (Rotation rotation : Rotation.getShuffled(context.random())) {
            for (int x = -CLIFF_SPREAD; x <= CLIFF_SPREAD; x += STEP) {
                for (int z = -CLIFF_SPREAD; z <= CLIFF_SPREAD; z += STEP) {
                    HamletLayout.Placement footprint = at(size, rotation, context.chunkPos().getMiddleBlockX() + x,
                            context.chunkPos().getMiddleBlockZ() + z);
                    BlockPos origin = new BlockPos(footprint.originX(), 0, footprint.originZ());
                    int foot = Integer.MIN_VALUE;
                    int back = Integer.MAX_VALUE;
                    boolean wet = false;
                    for (int across : new int[] {0, size.getX() / 2, size.getX() - 1}) {
                        BlockPos front = HousePiece.toWorld(new BlockPos(across, 0, 0), rotation, origin);
                        BlockPos rear = HousePiece.toWorld(new BlockPos(across, 0, size.getZ() - 1), rotation, origin);
                        wet |= terrain.water(front.getX(), front.getZ());
                        foot = Math.max(foot, terrain.surface(front.getX(), front.getZ()));
                        back = Math.min(back, terrain.surface(rear.getX(), rear.getZ()));
                    }
                    Spot spot = new Spot(footprint, rotation, foot + LEDGE_RISE, foot, 0);
                    if (!wet && back - foot > steepest && spot.fits(context, terrain)) {
                        steepest = back - foot;
                        best = spot;
                    }
                }
            }
        }
        return best;
    }

    /** 候选区块附近最高的山头；四面不够低、占地里有水时为 null。起伏是占地里最低处比地面层低几格，低的由代码垫成山坡。 */
    private static Spot peak(GenerationContext context, GeneratorTerrain terrain, Vec3i size) {
        if (gentle(context, terrain, PEAK_FALL)) {
            return null;
        }
        int summitX = 0;
        int summitZ = 0;
        int summit = Integer.MIN_VALUE;
        for (int x = -CLIFF_SPREAD; x <= CLIFF_SPREAD; x += STEP) {
            for (int z = -CLIFF_SPREAD; z <= CLIFF_SPREAD; z += STEP) {
                int y = terrain.surface(context.chunkPos().getMiddleBlockX() + x, context.chunkPos().getMiddleBlockZ() + z);
                if (y > summit) {
                    summit = y;
                    summitX = context.chunkPos().getMiddleBlockX() + x;
                    summitZ = context.chunkPos().getMiddleBlockZ() + z;
                }
            }
        }
        Rotation rotation = Rotation.getRandom(context.random());
        Spot spot = level(terrain, at(size, rotation, summitX, summitZ), rotation);
        if (spot == null) {
            return null;
        }
        int baseY = (spot.baseY() + summit) / 2;
        int out = Math.max(size.getX(), size.getZ()) / 2 + PEAK_OUT;
        int below = 0;
        for (int side = 0; side < 8; side++) {
            double angle = Math.PI * side / 4;
            below += baseY - terrain.surface(summitX + (int) Math.round(Math.cos(angle) * out), summitZ + (int) Math.round(Math.sin(angle) * out))
                    >= PEAK_FALL ? 1 : 0;
        }
        return below < PEAK_SIDES ? null : new Spot(spot.footprint(), rotation, baseY, spot.low(), baseY - spot.low());
    }

    /** 候选区块附近两头高、当中一道深涧的一处，挑两头最齐的；没有时为 null。起伏是两头差几格，低的那头由代码垫成山坡。 */
    private static Spot gorge(GenerationContext context, GeneratorTerrain terrain, Vec3i size) {
        if (gentle(context, terrain, GORGE_DEEP)) {
            return null;
        }
        Spot best = null;
        for (Rotation rotation : Rotation.getShuffled(context.random())) {
            for (int x = -CLIFF_SPREAD; x <= CLIFF_SPREAD; x += STEP) {
                for (int z = -CLIFF_SPREAD; z <= CLIFF_SPREAD; z += STEP) {
                    Spot spot = chasm(terrain, at(size, rotation, context.chunkPos().getMiddleBlockX() + x,
                            context.chunkPos().getMiddleBlockZ() + z), rotation, size);
                    if (spot != null && (best == null || spot.relief() < best.relief()) && spot.fits(context, terrain)) {
                        best = spot;
                        if (best.relief() <= FLAT) {
                            return best;
                        }
                    }
                }
            }
        }
        return best;
    }

    /** 量一道涧：桥沿模板的 x 架。两头各看三处，当中一条线从桥前到桥后都够深，涧是通的，不是一个坑。 */
    private static Spot chasm(GeneratorTerrain terrain, HamletLayout.Placement footprint, Rotation rotation, Vec3i size) {
        BlockPos origin = new BlockPos(footprint.originX(), 0, footprint.originZ());
        int middle = size.getZ() / 2;
        int[] ends = new int[2];
        int high = Integer.MIN_VALUE;
        for (int side = 0; side < 2; side++) {
            int x = side == 0 ? GORGE_BANK : size.getX() - 1 - GORGE_BANK;
            for (int z : new int[] {middle, 0, size.getZ() - 1}) {
                BlockPos at = HousePiece.toWorld(new BlockPos(x, 0, z), rotation, origin);
                if (terrain.water(at.getX(), at.getZ())) {
                    return null;
                }
                int y = terrain.surface(at.getX(), at.getZ());
                ends[side] = z == middle ? y : ends[side];
                high = Math.max(high, y);
            }
        }
        int baseY = Math.max(ends[0], ends[1]);
        int uneven = baseY - Math.min(ends[0], ends[1]);
        if (uneven > GORGE_ENDS || high > baseY + GORGE_BURY) {
            return null;
        }
        int low = Integer.MAX_VALUE;
        for (int z : new int[] {middle, -GORGE_SIDE, size.getZ() - 1 + GORGE_SIDE}) {
            BlockPos at = HousePiece.toWorld(new BlockPos(size.getX() / 2, 0, z), rotation, origin);
            int y = terrain.surface(at.getX(), at.getZ());
            if (baseY - y < GORGE_DEEP) {
                return null;
            }
            low = Math.min(low, y);
        }
        return new Spot(footprint, rotation, baseY, low, uneven);
    }

    /** 候选区块附近架得起这座桥的一处，挑桥最正对着河、两岸最齐的；没有时为 null。 */
    private Spot bridge(GenerationContext context, GeneratorTerrain terrain, Vec3i size, HousePiece.Water water, Span span) {
        int midX = context.chunkPos().getMiddleBlockX();
        int midZ = context.chunkPos().getMiddleBlockZ();
        boolean wet = false;
        boolean dry = false;
        for (int x = -SHORE_SPREAD; x <= SHORE_SPREAD; x += 2 * STEP) {
            for (int z = -SHORE_SPREAD; z <= SHORE_SPREAD; z += 2 * STEP) {
                boolean here = terrain.water(midX + x, midZ + z);
                wet |= here;
                dry |= !here;
            }
        }
        if (!dry || !wet && (span.dry() == 0 || gentle(context, terrain, span.dry()))) {
            return null;
        }
        Spot best = null;
        for (Rotation rotation : Rotation.getShuffled(context.random())) {
            for (int x = -SHORE_SPREAD; x <= SHORE_SPREAD; x += STEP) {
                for (int z = -SHORE_SPREAD; z <= SHORE_SPREAD; z += STEP) {
                    Spot spot = crossing(terrain, at(size, rotation, midX + x, midZ + z), rotation, size, water, span);
                    if (spot != null && (best == null || spot.relief() < best.relief()) && spot.fits(context, terrain)) {
                        best = spot;
                        if (best.relief() <= FLAT) {
                            return best;
                        }
                    }
                }
            }
        }
        return best;
    }

    /**
     * 量一处桥位：桥头和桥头外几步都是差不多高的旱地；桥身三条线（两侧和正中）上，河沟是连着的一段，宽窄合适、整个在悬空那一段里；
     * 桥两侧再远一点也还是河沟，不架在水湾的尖上。桥头按两岸里高的那边落，低的那边由垫地基补上。起伏记两岸差几格、三条线歪几格里大的。
     */
    private static Spot crossing(GeneratorTerrain terrain, HamletLayout.Placement footprint, Rotation rotation, Vec3i size,
                                 HousePiece.Water water, Span span) {
        BlockPos origin = new BlockPos(footprint.originX(), 0, footprint.originZ());
        int last = size.getZ() - 1;
        int low = Integer.MAX_VALUE;
        int high = Integer.MIN_VALUE;
        for (int z : new int[] {0, last}) {
            for (int x : new int[] {0, size.getX() - 1}) {
                BlockPos at = HousePiece.toWorld(new BlockPos(x, 0, z), rotation, origin);
                if (terrain.water(at.getX(), at.getZ())) {
                    return null;
                }
                int y = terrain.surface(at.getX(), at.getZ());
                low = Math.min(low, y);
                high = Math.max(high, y);
                if (high - low > span.endsDiff()) {
                    return null;
                }
            }
        }
        for (int z : new int[] {-BRIDGE_ROAD, last + BRIDGE_ROAD}) {
            BlockPos at = HousePiece.toWorld(new BlockPos(size.getX() / 2, 0, z), rotation, origin);
            if (terrain.water(at.getX(), at.getZ()) || Math.abs(terrain.surface(at.getX(), at.getZ()) - high) > BRIDGE_STEP) {
                return null;
            }
        }
        int askew = 0;
        int middle = 0;
        int widest = 0;
        int first = Integer.MAX_VALUE;
        int farthest = Integer.MIN_VALUE;
        for (int x : new int[] {size.getX() / 2, 0, size.getX() - 1}) {
            int from = -1;
            int to = -1;
            for (int z = 0; z <= last; z++) {
                if (sunk(terrain, HousePiece.toWorld(new BlockPos(x, 0, z), rotation, origin), high, span)) {
                    if (from < 0) {
                        from = z;
                    } else if (to != z - 1) {
                        return null;
                    }
                    to = z;
                }
            }
            int width = to - from + 1;
            if (from < water.from().getZ() || to > water.to().getZ() || width < span.gap().getFirst() || width > span.gap().getLast()) {
                return null;
            }
            middle = x == size.getX() / 2 ? (from + to) / 2 : middle;
            widest = Math.max(widest, width);
            first = Math.min(first, from);
            farthest = Math.max(farthest, from);
            askew = farthest - first;
        }
        for (int x : new int[] {-BRIDGE_SIDE, size.getX() - 1 + BRIDGE_SIDE}) {
            if (!sunk(terrain, HousePiece.toWorld(new BlockPos(x, 0, middle), rotation, origin), high, span)) {
                return null;
            }
        }
        // 河面越宽看得越远：两侧河宽那么远的地方还得有河（河会拐弯，前后放宽几格），不然架在水湾口上，两头是同一岸。
        for (int x : new int[] {-widest, size.getX() - 1 + widest}) {
            boolean flows = widest <= BRIDGE_SIDE;
            for (int bend = -BRIDGE_SIDE; bend <= BRIDGE_SIDE && !flows; bend += STEP) {
                flows = sunk(terrain, HousePiece.toWorld(new BlockPos(x, 0, middle + bend), rotation, origin), high, span);
            }
            if (!flows) {
                return null;
            }
        }
        for (int z : new int[] {-BRIDGE_ROAD, last + BRIDGE_ROAD}) {
            if (!landed(terrain, HousePiece.toWorld(new BlockPos(size.getX() / 2, 0, z), rotation, origin))) {
                return null;
            }
        }
        return new Spot(footprint, rotation, high, low, Math.max(high - low, askew / STEP));
    }

    /** 桥头落脚的这片陆地够不够大（每 {@link #STEP} 格量一处，连着的旱地）：太小的是水里一个小岛，桥过去哪儿也去不了。 */
    private static boolean landed(GeneratorTerrain terrain, BlockPos from) {
        java.util.Set<Long> seen = new java.util.HashSet<>();
        java.util.ArrayDeque<BlockPos> open = new java.util.ArrayDeque<>();
        open.add(from);
        seen.add(from.asLong());
        while (!open.isEmpty() && seen.size() < BRIDGE_LAND) {
            BlockPos at = open.poll();
            for (Direction side : Direction.Plane.HORIZONTAL) {
                BlockPos next = at.relative(side, STEP);
                if (!terrain.water(next.getX(), next.getZ()) && seen.add(next.asLong())) {
                    open.add(next);
                }
            }
        }
        return seen.size() >= BRIDGE_LAND;
    }

    /** 这一列是桥要跨过去的：水面高低合适的水，或够深的干沟。 */
    private static boolean sunk(GeneratorTerrain terrain, BlockPos at, int floor, Span span) {
        int drop = terrain.surface(at.getX(), at.getZ()) - floor;
        return terrain.water(at.getX(), at.getZ()) ? drop >= span.waterY().getFirst() && drop <= span.waterY().getLast()
                : span.dry() > 0 && drop <= -span.dry() && drop >= span.waterY().getFirst();
    }

    /** 候选区块附近正面踩岸、背面全是水的一处，挑岸最平的；没有岸时为 null。 */
    private Spot shore(GenerationContext context, GeneratorTerrain terrain, Vec3i size, HousePiece.Water water) {
        int midX = context.chunkPos().getMiddleBlockX();
        int midZ = context.chunkPos().getMiddleBlockZ();
        // 先粗看一遍：附近全是陆地或全是水就不细找。
        boolean wet = false;
        boolean dry = false;
        for (int x = -SHORE_SPREAD; x <= SHORE_SPREAD; x += 2 * STEP) {
            for (int z = -SHORE_SPREAD; z <= SHORE_SPREAD; z += 2 * STEP) {
                boolean here = terrain.water(midX + x, midZ + z);
                wet |= here;
                dry |= !here;
            }
        }
        if (!wet || !dry) {
            return null;
        }
        Spot best = null;
        for (Rotation rotation : Rotation.getShuffled(context.random())) {
            for (int x = -SHORE_SPREAD; x <= SHORE_SPREAD; x += STEP) {
                for (int z = -SHORE_SPREAD; z <= SHORE_SPREAD; z += STEP) {
                    Spot spot = bank(terrain, at(size, rotation, midX + x, midZ + z), rotation, size, water, ground);
                    if (spot != null && (best == null || spot.relief() < best.relief()) && spot.fits(context, terrain)
                            && !mangrove(terrain, spot)) {
                        best = spot;
                        if (best.relief() <= FLAT) {
                            return best;
                        }
                    }
                }
            }
        }
        return best;
    }

    /** 占地四角外几格有没有红树林沼泽：那里和水面齐的地会被生成器零碎地挖成水洼，量地形时看不出来，岸就碎成几片。 */
    private static boolean mangrove(GeneratorTerrain terrain, Spot spot) {
        HamletLayout.Placement land = spot.footprint();
        for (int x : new int[] {land.minX() - FRONT, land.maxX() + FRONT}) {
            for (int z : new int[] {land.minZ() - FRONT, land.maxZ() + FRONT}) {
                if (terrain.biome(x, spot.baseY(), z).is(Biomes.MANGROVE_SWAMP)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 临水的模板摆在这块占地上，模板 y=0 该落在多高；不是一处合用的岸时为空。判法和水边的野外地点一样。 */
    public static OptionalInt bankLevel(HamletLayout.Terrain terrain, HamletLayout.Placement footprint, Rotation rotation, Vec3i size,
                                        HousePiece.Water water) {
        Spot spot = bank(terrain, footprint, rotation, size, water, 0);
        return spot == null ? OptionalInt.empty() : OptionalInt.of(spot.baseY());
    }

    /** 量一处岸：陆地那半（留出靠水的两排给弯弯曲曲的岸线）比水面高出的格数在 {@code bank} 以内，水那半和再往外几格全是同一片水。 */
    private static Spot bank(HamletLayout.Terrain terrain, HamletLayout.Placement footprint, Rotation rotation, Vec3i size,
                             HousePiece.Water water, int ground) {
        BlockPos origin = new BlockPos(footprint.originX(), 0, footprint.originZ());
        int shore = water.from().getZ();
        int level = Integer.MIN_VALUE;
        for (int z = shore + 2; z < size.getZ() + OPEN_WATER + STEP; z += STEP) {
            for (int x = 0; x < size.getX() + STEP; x += STEP) {
                BlockPos at = HousePiece.toWorld(new BlockPos(Math.min(x, size.getX() - 1), 0, Math.min(z, size.getZ() + OPEN_WATER)), rotation, origin);
                if (!terrain.water(at.getX(), at.getZ())) {
                    return null;
                }
                int y = terrain.surface(at.getX(), at.getZ());
                if (level != Integer.MIN_VALUE && y != level) {
                    return null;
                }
                level = y;
            }
        }
        int high = 0;
        // 正面外头几格也得是旱地，不然台子落在水里的一块小滩上。
        for (int z = -FRONT; z < 0; z += STEP) {
            for (int x = 0; x < size.getX() + STEP; x += STEP) {
                BlockPos at = HousePiece.toWorld(new BlockPos(Math.min(x, size.getX() - 1), 0, z), rotation, origin);
                if (terrain.water(at.getX(), at.getZ())) {
                    return null;
                }
            }
        }
        for (int z = 0; z <= shore - 2; z += 2) {
            for (int x = 0; x < size.getX() + STEP; x += STEP) {
                BlockPos at = HousePiece.toWorld(new BlockPos(Math.min(x, size.getX() - 1), 0, z), rotation, origin);
                int rise = terrain.surface(at.getX(), at.getZ()) - level;
                if (terrain.water(at.getX(), at.getZ()) || rise < water.bank().getFirst() || rise > water.bank().getLast()) {
                    return null;
                }
                high = Math.max(high, rise);
            }
        }
        // 岸线那几排是水是陆都行，但不能是陡岸：模板的空气会从底下掏空它，头顶留一条悬着的土石。
        for (int z = Math.max(0, shore - 1); z <= shore + 1; z++) {
            for (int x = 0; x < size.getX() + 1; x += 2) {
                BlockPos at = HousePiece.toWorld(new BlockPos(Math.min(x, size.getX() - 1), 0, z), rotation, origin);
                if (terrain.surface(at.getX(), at.getZ()) - level > water.bank().getLast() + 1) {
                    return null;
                }
            }
        }
        return new Spot(footprint, rotation, level - water.from().getY() + ground, level, high - water.bank().getFirst());
    }

    @Override
    public Optional<WildSettlement> describe(List<StructurePiece> pieces) {
        for (StructurePiece piece : pieces) {
            if (piece instanceof HousePiece site && PIECE.equals(site.house())) {
                BoundingBox box = site.getBoundingBox();
                BlockPos center = new BlockPos((box.minX() + box.maxX()) / 2, site.origin().getY() + ground, (box.minZ() + box.maxZ()) / 2);
                List<WildHouse.Anchor> found = new ArrayList<>();
                for (WildHouse.Anchor anchor : anchors) {
                    found.add(new WildHouse.Anchor(anchor.name(), site.toWorld(anchor.pos())));
                }
                WildHouse house = new WildHouse(settlement.getPath(), box, site.toWorld(entrance),
                        site.rotation().rotate(Direction.NORTH), door, found);
                return Optional.of(new WildSettlement(WildSettlement.idOf(settlement, center), settlement, center, box, List.of(house)));
            }
        }
        return Optional.empty();
    }

    @Override
    public void afterPlace(WorldGenLevel level, StructureManager structureManager, ChunkGenerator generator, RandomSource random,
                           BoundingBox chunkBB, ChunkPos chunkPos, PiecesContainer pieces) {
        for (StructurePiece piece : pieces.pieces()) {
            if (piece instanceof HousePiece main && PIECE.equals(main.house())) {
                WildWorldgen.placeProps(level, chunkBB, main, props);
                WildSites.furnishing(level, new SiteFrame(settlement, main.origin(), main.rotation()), chunkBB);
            }
        }
        SettlementRegistry.recordLater(level, this, pieces.pieces());
    }

    @Override
    public StructureType<?> type() {
        return WildHousesMod.SITE;
    }
}
