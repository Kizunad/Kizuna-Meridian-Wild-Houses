package dev.kizuna.meridian.wildhouses.api;

import dev.kizuna.meridian.decor.prop.PropPlacement;
import dev.kizuna.meridian.decor.prop.Props;
import dev.kizuna.meridian.wildhouses.layout.HamletLayout;
import dev.kizuna.meridian.wildhouses.world.GeneratorTerrain;
import dev.kizuna.meridian.wildhouses.world.HousePiece;
import dev.kizuna.meridian.wildhouses.world.Neighbours;
import dev.kizuna.meridian.wildhouses.world.OldGround;
import dev.kizuna.meridian.wildhouses.world.PathPiece;
import dev.kizuna.meridian.wildhouses.world.SettlementRegistry;
import dev.kizuna.meridian.wildhouses.world.SiteStructure;
import dev.kizuna.meridian.wildhouses.world.TemplatePreload;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;

/**
 * 给别的仓搭聚落结构用的世界生成部件：和柴家村、饮马驿站同一套屋件（落块前填地基、落块后补垫脚）、
 * 落地登记（登记后自动排上整地和清野树叶）、模板预读、和别的聚落互相避让。
 * <p>
 * 用法：结构的 {@code findGenerationPoint} 里用 {@link #housePiece} 拼屋，{@link #clearOfNeighbours} 看邻居；
 * 结构类实现 {@link SettlementSource}（describe 里用 {@link #markers}、{@link #toWorld} 还原屋和锚点），
 * {@code afterPlace} 里调 {@link #recordPlaced}。模组初始化时调 {@link #preloadTemplates}、{@link #keepClear}。
 * 世界生成线程上可调的方法注明了；别的只在模组初始化时调。
 */
public final class WildWorldgen {
    private static final Map<Identifier, Sites> SITES = new ConcurrentHashMap<>();
    private static final List<Reserved> RESERVED = new java.util.concurrent.CopyOnWriteArrayList<>();

    private WildWorldgen() {}

    /**
     * 一间屋的结构块：模板 y=0 是地面层，压在 origin 那一层；落块前把占地下的空洞、水填成土，模板里的数据结构方块不放。
     * 世界生成线程上可调。
     */
    public static StructurePiece housePiece(StructureTemplateManager templates, Identifier template, String house,
                                            BlockPos origin, Rotation rotation) {
        return new HousePiece(templates, template, house, origin, rotation);
    }

    /** 是不是 {@link #housePiece} 拼出的屋件。 */
    public static boolean isHouse(StructurePiece piece) {
        return piece instanceof HousePiece;
    }

    /** 屋件的屋名；不是屋件时为空。 */
    public static Optional<String> houseOf(StructurePiece piece) {
        return piece instanceof HousePiece house ? Optional.of(house.house()) : Optional.empty();
    }

    /** 临水的一间：water 那片不填土，桩子接到水底。origin 的高由 {@link #bankLevel} 量。世界生成线程上可调。 */
    public static StructurePiece shorePiece(StructureTemplateManager templates, Identifier template, String house,
                                            BlockPos origin, Rotation rotation, HousePiece.Water water) {
        return new HousePiece(templates, template, house, origin, rotation, Optional.of(water), 0, false, false, false);
    }

    /** 贴着当时地表铺的土路，排在屋件后面落；cells 是世界坐标，水上的格子自己跳过。minY、maxY 是一路上最低、最高的地面。 */
    public static StructurePiece pathPiece(BlockPos center, List<HamletLayout.Cell> cells, int minY, int maxY) {
        return new PathPiece(center, cells, minY, maxY);
    }

    /** 候选区块一带还没生成时的地表和水面，按 4×4 格取样。只在 {@code findGenerationPoint} 里用。 */
    public static HamletLayout.Terrain terrain(Structure.GenerationContext context) {
        return GeneratorTerrain.of(context);
    }

    /** 临水的模板（正面朝北、背面是水）摆在这块占地上，y=0 该落在多高；不是真水边、岸太陡或水面不平时为空。 */
    public static OptionalInt bankLevel(HamletLayout.Terrain terrain, HamletLayout.Placement footprint, Rotation rotation, Vec3i size,
                                        HousePiece.Water water) {
        return SiteStructure.bankLevel(terrain, footprint, rotation, size, water);
    }

    /** 老存档里占地已经有区块生成过的不落，免得长出切半的一座。结构的 {@code findGenerationPoint} 最后过这一道。 */
    public static Optional<Structure.GenerationStub> keepOffOldGround(Structure.GenerationContext context, Structure structure,
                                                                      Optional<Structure.GenerationStub> stub) {
        return OldGround.keepOff(context, structure, stub);
    }

    /** 屋件模板里的坐标换成世界坐标（按屋件的转向和原点）。世界生成线程上可调。 */
    public static BlockPos toWorld(StructurePiece piece, BlockPos local) {
        return house(piece).toWorld(local);
    }

    /** 屋件的转向。 */
    public static Rotation rotationOf(StructurePiece piece) {
        return house(piece).rotation();
    }

    /**
     * 屋件模板里的功能锚点：「数据」模式结构方块写的标记名和世界坐标，按模板里的顺序。世界生成线程上可调。
     * 用户交模板时在柜台、告示板位、行人路点这些地方放数据结构方块，写 counter、board 这类标记名。
     */
    public static List<WildHouse.Anchor> markers(StructurePiece piece) {
        return house(piece).markers();
    }

    /**
     * 照摆件表往模板里摆：只落 chunk 这一块里的格子，跨区块的由各区块分头落，抽签各块抽到的一样。
     * 在结构的 {@code afterPlace} 里调。世界生成线程上可调。
     * @param origin 模板原点在世界里的位置
     */
    public static void placeProps(WorldGenLevel level, BoundingBox chunk, BlockPos origin, Rotation rotation, List<PropPlacement> props) {
        if (!props.isEmpty()) {
            Props.placeAll(level, chunk, origin, rotation, Mirror.NONE, props,
                    RandomSource.create(level.getSeed() ^ origin.asLong() * 341873128712L));
        }
    }

    /** 往一间屋里摆，见 {@link #placeProps(WorldGenLevel, BoundingBox, BlockPos, Rotation, List)}。 */
    public static void placeProps(WorldGenLevel level, BoundingBox chunk, StructurePiece piece, List<PropPlacement> props) {
        if (piece.getBoundingBox().intersects(chunk)) {
            placeProps(level, chunk, house(piece).origin(), house(piece).rotation(), props);
        }
    }

    /** 结构落地后登记聚落（在结构的 afterPlace 里调；生成线程上会转给主线程）。同一编号只记一次。 */
    public static void recordPlaced(WorldGenLevel level, SettlementSource structure, List<StructurePiece> pieces) {
        SettlementRegistry.recordLater(level, structure, pieces);
    }

    /** 开服和数据包重载时，这个命名空间下的全部结构模板也在后台预读。模组初始化时调。 */
    public static void preloadTemplates(String namespace) {
        TemplatePreload.include(namespace);
    }

    /**
     * 柴家村、饮马驿站离这个结构集的候选起点至少 chunks 个区块（不再用统一的 5 区块）。镇这类大聚落要登记，
     * 不然村子会贴着镇长出来。模组初始化时调。
     */
    public static void keepClear(ResourceKey<StructureSet> set, int chunks) {
        Neighbours.keepClear(set, chunks);
    }

    /**
     * 这个结构集让着别的聚落：柴家村、饮马驿站、镇选址时不看它，由它自己离它们 {@link #keepClear} 登记的那么远；野外地点照旧避开它。
     * 后来才添的聚落要登记，不然老存档里本该在的村子和驿站会被它挤走，按它们规划的路也跟着变。模组初始化时调。
     */
    public static void giveWay(ResourceKey<StructureSet> set) {
        Neighbours.giveWay(set);
    }

    /**
     * 本区块周围 radius 区块内没有别的地表结构的候选起点、villageRadius 区块内没有原版村庄的候选起点
     * （登记过 {@link #keepClear} 的结构集按各自半径算）。和柴家村、驿站同一套判定。世界生成线程上可调。
     */
    public static boolean clearOfNeighbours(Structure.GenerationContext context, Structure self, int radius, int villageRadius) {
        return Neighbours.clear(context, self, radius, villageRadius);
    }

    /**
     * 这种聚落落地后整片清树：占地外扩 margin 格以内碰到的树整棵清掉（含树冠），不只是每间屋四周。镇这类有街、有城门、
     * 世界生成时自己整过地的大聚落用：整地削掉树干后伸到外头的树冠也一并清走，不留在半空。
     * 登记了的种类不再逐屋整门前平地和边上接坡：街和屋前的高低由它自己定。模组初始化时调。
     */
    public static void clearTrees(Identifier kind, int margin) {
        dev.kizuna.meridian.wildhouses.world.SettlementGroundwork.clearWhole(kind, margin);
    }

    /**
     * 登记一片不让野外地点落上去的地（剧情据点这类不走原版结构生成、推算不到的）。给种子和一处的范围，压到了返回 true。
     * 世界生成线程上会调，要线程安全、要快。模组初始化时登记。
     */
    public static void reserve(Reserved reserved) {
        RESERVED.add(reserved);
    }

    /** 这处范围有没有被登记成不让落。世界生成线程上可调。 */
    public static boolean reserved(long seed, BoundingBox bounds) {
        return RESERVED.stream().anyMatch(reserved -> reserved.covers(seed, bounds));
    }

    /** 见 {@link #reserve}。 */
    @FunctionalInterface
    public interface Reserved {
        boolean covers(long seed, BoundingBox bounds);
    }

    /** 区块中心的地表群系在不在结构的群系表里。世界生成线程上可调。 */
    public static boolean biomeAtCenter(Structure.GenerationContext context) {
        return Neighbours.biomeAtCenter(context);
    }

    /** 登记一份定点候选（{@link SitePlacement} 用）。模组初始化时调；同名再登记会顶掉旧的。 */
    public static void registerSites(Identifier id, Sites sites) {
        SITES.put(id, sites);
    }

    static Optional<Sites> sites(Identifier id) {
        return Optional.ofNullable(SITES.get(id));
    }

    /** 登记过的全部定点候选。 */
    public static Map<Identifier, Sites> allSites() {
        return Map.copyOf(SITES);
    }

    /**
     * 这个世界还能落的候选点：候选点去掉本存档作废的；全作废了是第一个还有空地的外圈（{@link Sites#ring}）。老存档更新后
     * 才有这份候选时，占地里有区块已经生成过的候选点作废（规则见 {@link dev.kizuna.meridian.wildhouses.world.SiteLedger}）；
     * 新世界全部能落。结构在
     * {@code findGenerationPoint} 里只在这些候选点里挑。世界生成线程、铺路推算线程上可调。
     */
    public static List<ChunkPos> openSites(Identifier id, long seed) {
        return dev.kizuna.meridian.wildhouses.world.SiteLedger.published(seed, id)
                .orElseGet(() -> sites(id).map(provider -> provider.candidates(seed)).orElse(List.of()));
    }

    /**
     * 定点候选：只由世界种子决定的几个起点区块（同一种子永远同一份，世界生成线程、铺路推算线程都会调，要线程安全、要快，
     * 自己按种子缓存）。结构在候选点上自己判定放不放。
     */
    @FunctionalInterface
    public interface Sites {
        List<ChunkPos> candidates(long seed);

        /** 一座占起点周围几个区块（结构引用上限 8）。老存档判候选点作废时按它看占地。 */
        default int reach() {
            return 8;
        }

        /**
         * 本来的候选点在老存档里全作废时，第 ring 圈（从 1 起）往外扩的候选点：同一种子同一份，按同一套打分挑。
         * 候选方自己定距离上限（比如离出生点 6000 格），超出就返回空，表示不再往外找。默认不外扩。
         */
        default List<ChunkPos> ring(long seed, int ring) {
            return List.of();
        }
    }

    private static HousePiece house(StructurePiece piece) {
        if (piece instanceof HousePiece house) {
            return house;
        }
        throw new IllegalArgumentException("不是屋件：" + piece.getType());
    }
}
