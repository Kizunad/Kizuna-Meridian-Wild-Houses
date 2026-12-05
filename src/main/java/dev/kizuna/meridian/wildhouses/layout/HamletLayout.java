package dev.kizuna.meridian.wildhouses.layout;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 荒村布局：纯计算，不碰世界。给候选屋、地形探针和随机源，排出每间屋的落点、转向、地基高度和屋间土路格。
 * 转向与原版 {@code Rotation} 同序（0 不转、1 顺转 90、2 转 180、3 逆转 90），绕模板原点转，和 {@code StructureTemplate.transform} 同式。
 */
public final class HamletLayout {
    private HamletLayout() {}

    /** 水平四向，按顺时针排列，和原版 {@code Direction} 的东南西北同义。 */
    public enum Side {
        NORTH(0, -1), EAST(1, 0), SOUTH(0, 1), WEST(-1, 0);

        public final int dx;
        public final int dz;

        Side(int dx, int dz) {
            this.dx = dx;
            this.dz = dz;
        }

        public Side turn(int quarters) {
            return values()[Math.floorMod(ordinal() + quarters, 4)];
        }
    }

    /** 候选屋：模板水平尺寸，入口（门的下半格或无门屋的站立格）在模板里的位置和朝外方向。 */
    public record Candidate(String id, int sizeX, int sizeZ, int entranceX, int entranceZ, Side facing) {}

    /**
     * 布局参数。
     * @param maxSlope 一间屋占地内地表最高与最低之差的上限
     * @param radius   屋子中心离村心的最远距离
     * @param gap      屋与屋、屋与村心晒场之间至少空出的格数
     * @param attempts 每间屋试放的次数
     * @param overgrownPercent 门前几格以外，土路格被荒草盖掉的几率（百分比）
     * @param exitTrail 出村小路伸出村子半径之外的长度
     * @param exitFadePercent 出村小路走到尽头时，在荒草几率上再加的断续几率（百分比，沿路线性增加）
     */
    public record Settings(int minHouses, int maxHouses, int maxSlope, int radius, int gap, int attempts,
                           int overgrownPercent, int exitTrail, int exitFadePercent) {
        public Settings {
            if (minHouses < 1 || maxHouses < minHouses || maxSlope < 0 || radius < 1 || gap < 0 || attempts < 1
                    || overgrownPercent < 0 || overgrownPercent > 100 || exitTrail < 0
                    || exitFadePercent < 0 || exitFadePercent > 100) {
                throw new IllegalArgumentException("荒村布局参数无效");
            }
        }
    }

    /** 地形探针：返回地表最高实心方块的 y，和这一列地表上是否有水。 */
    public interface Terrain {
        int surface(int x, int z);

        boolean water(int x, int z);
    }

    /** 随机源：返回 [0, bound) 的整数。世界生成里接 {@code RandomSource::nextInt}。 */
    public interface Dice {
        int roll(int bound);
    }

    public record Cell(int x, int z) {}

    /**
     * 一间屋的落点。minX/minZ/sizeX/sizeZ 是转向后的占地；originX/originZ 是模板原点的世界坐标（交给模板放置用）；
     * entrance 是入口格的世界坐标，facing 是转向后的朝外方向，baseY 是模板 y=0 那层压到的世界高度。
     */
    public record Placement(Candidate house, int quarters, int originX, int originZ, int minX, int minZ, int sizeX, int sizeZ,
                            int baseY, int entranceX, int entranceZ, Side facing) {
        public int maxX() {
            return minX + sizeX - 1;
        }

        public int maxZ() {
            return minZ + sizeZ - 1;
        }

        public boolean contains(int x, int z) {
            return x >= minX && x <= maxX() && z >= minZ && z <= maxZ();
        }

        boolean overlaps(int otherMinX, int otherMinZ, int otherMaxX, int otherMaxZ, int margin) {
            return minX - margin <= otherMaxX && maxX() + margin >= otherMinX
                    && minZ - margin <= otherMaxZ && maxZ() + margin >= otherMinZ;
        }

        /** 沿入口朝外走出占地后的第一格：土路从这里接到屋子。 */
        public Cell doorstep() {
            int x = entranceX;
            int z = entranceZ;
            while (contains(x, z)) {
                x += facing.dx;
                z += facing.dz;
            }
            return new Cell(x, z);
        }
    }

    /** 排好的荒村：村心、各屋落点和土路格（已去掉屋内格、水上格，含荒草盖掉的缺口）。 */
    public record Plan(int centerX, int centerZ, List<Placement> houses, List<Cell> path) {}

    /** 村心晒场的半宽：3×3 的一片夯土。 */
    static final int PLAZA = 1;
    /** 门前几格土路不让荒草盖掉，保证每间屋都接得上路。这是连通保证，不是几率。 */
    static final int KEPT_FRONT = 3;

    public static Optional<Plan> plan(List<Candidate> candidates, Settings settings, Terrain terrain, Dice dice,
                                      int centerX, int centerZ) {
        // 读取：村心本身不能是水或陡坡，否则整座不生成。
        if (terrain.water(centerX, centerZ)) {
            return Optional.empty();
        }
        int wanted = Math.min(candidates.size(), settings.minHouses() + dice.roll(settings.maxHouses() - settings.minHouses() + 1));
        if (wanted < settings.minHouses()) {
            return Optional.empty();
        }

        // 计算：候选屋洗牌，逐间由近到远试放，门尽量朝村心。
        List<Candidate> order = new ArrayList<>(candidates);
        for (int index = order.size() - 1; index > 0; index--) {
            int swap = dice.roll(index + 1);
            Candidate kept = order.get(index);
            order.set(index, order.get(swap));
            order.set(swap, kept);
        }
        List<Placement> placed = new ArrayList<>();
        for (Candidate house : order) {
            if (placed.size() == wanted) {
                break;
            }
            place(house, settings, terrain, dice, centerX, centerZ, placed).ifPresent(placed::add);
        }
        if (placed.size() < settings.minHouses()) {
            return Optional.empty();
        }
        return Optional.of(new Plan(centerX, centerZ, List.copyOf(placed), paths(placed, settings, terrain, dice, centerX, centerZ)));
    }

    private static Optional<Placement> place(Candidate house, Settings settings, Terrain terrain, Dice dice,
                                             int centerX, int centerZ, List<Placement> placed) {
        int nearest = PLAZA + settings.gap() + Math.max(house.sizeX(), house.sizeZ()) / 2;
        for (int attempt = 0; attempt < settings.attempts(); attempt++) {
            // 试放半径随次数由近及远，先挤在村心周围，挤不下再往外摆。
            int reach = nearest + (settings.radius() - nearest) * attempt / Math.max(1, settings.attempts() - 1);
            int x = centerX + dice.roll(2 * reach + 1) - reach;
            int z = centerZ + dice.roll(2 * reach + 1) - reach;
            Side toward = toward(centerX - x, centerZ - z, dice);
            int quarters = Math.floorMod(toward.ordinal() - house.facing().ordinal(), 4);
            Placement candidate = at(house, quarters, x, z, 0);
            if (!clear(candidate, placed, settings.gap(), centerX, centerZ)) {
                continue;
            }
            OptionalBase base = base(candidate, terrain, settings.maxSlope());
            if (base.valid) {
                return Optional.of(at(house, quarters, x, z, base.y));
            }
        }
        return Optional.empty();
    }

    /** 以 (centerX, centerZ) 为占地中心、按 quarters 转向摆一间屋，算出模板原点、占地和入口世界坐标。 */
    public static Placement at(Candidate house, int quarters, int centerX, int centerZ, int baseY) {
        int[] far = rotate(house.sizeX() - 1, house.sizeZ() - 1, quarters);
        int offsetX = Math.min(0, far[0]);
        int offsetZ = Math.min(0, far[1]);
        int sizeX = Math.abs(far[0]) + 1;
        int sizeZ = Math.abs(far[1]) + 1;
        int minX = centerX - sizeX / 2;
        int minZ = centerZ - sizeZ / 2;
        int originX = minX - offsetX;
        int originZ = minZ - offsetZ;
        int[] entrance = rotate(house.entranceX(), house.entranceZ(), quarters);
        return new Placement(house, quarters, originX, originZ, minX, minZ, sizeX, sizeZ, baseY,
                originX + entrance[0], originZ + entrance[1], house.facing().turn(quarters));
    }

    /** 模板内水平坐标绕原点转 quarters 个顺时针直角，与原版 StructureTemplate.transform（枢轴为零）一致。 */
    public static int[] rotate(int x, int z, int quarters) {
        return switch (Math.floorMod(quarters, 4)) {
            case 0 -> new int[] {x, z};
            case 1 -> new int[] {-z, x};
            case 2 -> new int[] {-x, -z};
            default -> new int[] {z, -x};
        };
    }

    private static Side toward(int dx, int dz, Dice dice) {
        if (dx == 0 && dz == 0) {
            return Side.values()[dice.roll(4)];
        }
        if (Math.abs(dx) > Math.abs(dz)) {
            return dx > 0 ? Side.EAST : Side.WEST;
        }
        if (Math.abs(dz) > Math.abs(dx)) {
            return dz > 0 ? Side.SOUTH : Side.NORTH;
        }
        return dice.roll(2) == 0 ? (dx > 0 ? Side.EAST : Side.WEST) : (dz > 0 ? Side.SOUTH : Side.NORTH);
    }

    private static boolean clear(Placement candidate, List<Placement> placed, int gap, int centerX, int centerZ) {
        if (candidate.overlaps(centerX - PLAZA, centerZ - PLAZA, centerX + PLAZA, centerZ + PLAZA, gap)) {
            return false;
        }
        for (Placement other : placed) {
            if (candidate.overlaps(other.minX(), other.minZ(), other.maxX(), other.maxZ(), gap)) {
                return false;
            }
        }
        return true;
    }

    private record OptionalBase(boolean valid, int y) {}

    /** 在占地的四角、四边中点、中心和门前一格取样：有水或高差超限就不放，否则地基取样高的四舍五入均值。 */
    private static OptionalBase base(Placement placement, Terrain terrain, int maxSlope) {
        int[] xs = {placement.minX(), (placement.minX() + placement.maxX()) / 2, placement.maxX()};
        int[] zs = {placement.minZ(), (placement.minZ() + placement.maxZ()) / 2, placement.maxZ()};
        int low = Integer.MAX_VALUE;
        int high = Integer.MIN_VALUE;
        long sum = 0;
        int count = 0;
        Cell step = placement.doorstep();
        List<Cell> samples = new ArrayList<>(10);
        for (int x : xs) {
            for (int z : zs) {
                samples.add(new Cell(x, z));
            }
        }
        samples.add(step);
        for (Cell sample : samples) {
            if (terrain.water(sample.x(), sample.z())) {
                return new OptionalBase(false, 0);
            }
            int y = terrain.surface(sample.x(), sample.z());
            low = Math.min(low, y);
            high = Math.max(high, y);
            sum += y;
            count++;
        }
        if (high - low > maxSlope) {
            return new OptionalBase(false, 0);
        }
        return new OptionalBase(true, (int) Math.round((double) sum / count));
    }

    private static List<Cell> paths(List<Placement> placed, Settings settings, Terrain terrain, Dice dice, int centerX, int centerZ) {
        Set<Cell> cells = new LinkedHashSet<>();
        // 村心晒场整片铺上。
        for (int x = centerX - PLAZA; x <= centerX + PLAZA; x++) {
            for (int z = centerZ - PLAZA; z <= centerZ + PLAZA; z++) {
                cells.add(new Cell(x, z));
            }
        }
        for (Placement house : placed) {
            // 门前先直着走出两格，再折一次接到村心；两种折法里挑穿屋少的那条。
            Cell step = house.doorstep();
            List<Cell> front = new ArrayList<>();
            int x = step.x();
            int z = step.z();
            for (int index = 0; index < KEPT_FRONT; index++) {
                front.add(new Cell(x, z));
                x += house.facing().dx;
                z += house.facing().dz;
            }
            Cell turn = front.getLast();
            List<Cell> xFirst = elbow(turn, centerX, centerZ, true);
            List<Cell> zFirst = elbow(turn, centerX, centerZ, false);
            int xCost = blocked(xFirst, placed);
            int zCost = blocked(zFirst, placed);
            List<Cell> route = xCost < zCost ? xFirst : zCost < xCost ? zFirst : (dice.roll(2) == 0 ? xFirst : zFirst);
            for (Cell cell : front) {
                keep(cell, placed, terrain, cells);
            }
            for (Cell cell : route) {
                if (dice.roll(100) >= settings.overgrownPercent()) {
                    keep(cell, placed, terrain, cells);
                }
            }
        }
        // 一条出村小路朝随机方向伸出去，越往外越断续，像被人走淡了。
        Side out = Side.values()[dice.roll(4)];
        int length = settings.radius() + settings.exitTrail();
        for (int step = PLAZA + 1; step <= length; step++) {
            Cell cell = new Cell(centerX + out.dx * step, centerZ + out.dz * step);
            int fade = settings.overgrownPercent() + settings.exitFadePercent() * step / length;
            if (dice.roll(100) >= fade) {
                keep(cell, placed, terrain, cells);
            }
        }
        return List.copyOf(cells);
    }

    private static void keep(Cell cell, List<Placement> placed, Terrain terrain, Set<Cell> cells) {
        for (Placement house : placed) {
            if (house.contains(cell.x(), cell.z())) {
                return;
            }
        }
        if (!terrain.water(cell.x(), cell.z())) {
            cells.add(cell);
        }
    }

    private static List<Cell> elbow(Cell from, int toX, int toZ, boolean xFirst) {
        List<Cell> route = new ArrayList<>();
        int x = from.x();
        int z = from.z();
        if (xFirst) {
            while (x != toX) {
                x += Integer.signum(toX - x);
                route.add(new Cell(x, z));
            }
            while (z != toZ) {
                z += Integer.signum(toZ - z);
                route.add(new Cell(x, z));
            }
        } else {
            while (z != toZ) {
                z += Integer.signum(toZ - z);
                route.add(new Cell(x, z));
            }
            while (x != toX) {
                x += Integer.signum(toX - x);
                route.add(new Cell(x, z));
            }
        }
        return route;
    }

    private static int blocked(List<Cell> route, List<Placement> placed) {
        int count = 0;
        for (Cell cell : route) {
            for (Placement house : placed) {
                if (house.contains(cell.x(), cell.z())) {
                    count++;
                    break;
                }
            }
        }
        return count;
    }
}
