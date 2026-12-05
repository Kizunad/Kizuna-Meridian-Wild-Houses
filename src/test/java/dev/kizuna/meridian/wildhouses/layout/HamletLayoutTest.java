package dev.kizuna.meridian.wildhouses.layout;

import static dev.kizuna.meridian.wildhouses.layout.HamletLayout.Side.NORTH;
import static dev.kizuna.meridian.wildhouses.layout.HamletLayout.Side.SOUTH;
import static dev.kizuna.meridian.wildhouses.layout.HamletLayout.Side.WEST;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import dev.kizuna.meridian.wildhouses.layout.HamletLayout.Candidate;
import dev.kizuna.meridian.wildhouses.layout.HamletLayout.Cell;
import dev.kizuna.meridian.wildhouses.layout.HamletLayout.Placement;
import dev.kizuna.meridian.wildhouses.layout.HamletLayout.Plan;
import dev.kizuna.meridian.wildhouses.layout.HamletLayout.Settings;
import dev.kizuna.meridian.wildhouses.layout.HamletLayout.Terrain;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import org.junit.Test;

public class HamletLayoutTest {
    /** 与 chaijia_village.json 相同的六间：模板尺寸和门位。 */
    static final List<Candidate> HOUSES = List.of(
            new Candidate("house1", 17, 20, 6, 11, SOUTH),
            new Candidate("house2", 19, 24, 10, 22, SOUTH),
            new Candidate("house3", 16, 21, 3, 8, WEST),
            new Candidate("house4", 16, 17, 6, 6, NORTH),
            new Candidate("house5", 19, 19, 7, 3, NORTH),
            new Candidate("house6", 15, 18, 4, 6, WEST));
    static final Settings SETTINGS = new Settings(3, 6, 4, 28, 4, 24, 15, 10, 60);
    static final int CX = 1000;
    static final int CZ = -2000;

    static Terrain terrain(java.util.function.IntBinaryOperator surface, java.util.function.BiPredicate<Integer, Integer> water) {
        return new Terrain() {
            @Override
            public int surface(int x, int z) {
                return surface.applyAsInt(x, z);
            }

            @Override
            public boolean water(int x, int z) {
                return water.test(x, z);
            }
        };
    }

    static final Terrain FLAT = terrain((x, z) -> 64, (x, z) -> false);

    static Optional<Plan> plan(Terrain terrain, long seed) {
        Random random = new Random(seed);
        return HamletLayout.plan(HOUSES, SETTINGS, terrain, random::nextInt, CX, CZ);
    }

    @Test
    public void flatGroundGivesThreeToSixSeparatedHousesJoinedByPaths() {
        int planned = 0;
        for (long seed = 0; seed < 300; seed++) {
            Optional<Plan> result = plan(FLAT, seed);
            if (result.isEmpty()) {
                continue;
            }
            planned++;
            Plan plan = result.get();
            List<Placement> houses = plan.houses();
            assertTrue("屋数 " + houses.size(), houses.size() >= 3 && houses.size() <= 6);
            assertEquals("屋重复", houses.size(), houses.stream().map(house -> house.house().id()).distinct().count());
            Set<Cell> path = new HashSet<>(plan.path());
            assertTrue("村心不在路上", path.contains(new Cell(CX, CZ)));
            for (int a = 0; a < houses.size(); a++) {
                Placement house = houses.get(a);
                assertEquals("地基高度", 64, house.baseY());
                for (int b = a + 1; b < houses.size(); b++) {
                    assertFalse("屋子挨得太近 seed=" + seed, house.overlaps(houses.get(b).minX(), houses.get(b).minZ(),
                            houses.get(b).maxX(), houses.get(b).maxZ(), SETTINGS.gap() - 1));
                }
                assertTrue("门前一格没接上路 seed=" + seed + " " + house.house().id(), path.contains(house.doorstep()));
                assertTrue("入口不在屋里", house.contains(house.entranceX(), house.entranceZ()));
                int centerX = (house.minX() + house.maxX()) / 2;
                int centerZ = (house.minZ() + house.maxZ()) / 2;
                assertTrue("屋子摆出半径", Math.abs(centerX - CX) <= SETTINGS.radius() + 1 && Math.abs(centerZ - CZ) <= SETTINGS.radius() + 1);
            }
            for (Cell cell : plan.path()) {
                for (Placement house : houses) {
                    assertFalse("土路穿进屋里", house.contains(cell.x(), cell.z()));
                }
            }
        }
        assertTrue("平地上排不出荒村的种子太多：" + planned, planned >= 290);
    }

    @Test
    public void overgrowthAndExitTrailComeFromSettings() {
        // 荒草几率为零、小路不断续：出村小路一直铺到 radius + exit_trail 那一格。
        int longTrail = 20;
        Settings bare = new Settings(3, 6, 4, 28, 4, 24, 0, longTrail, 0);
        Settings overgrown = new Settings(3, 6, 4, 28, 4, 24, 100, longTrail, 0);
        int reach = bare.radius() + longTrail;
        for (long seed = 0; seed < 30; seed++) {
            Optional<Plan> kept = HamletLayout.plan(HOUSES, bare, FLAT, new Random(seed)::nextInt, CX, CZ);
            if (kept.isEmpty()) {
                continue;
            }
            Set<Cell> path = new HashSet<>(kept.get().path());
            boolean trailEnd = false;
            for (HamletLayout.Side side : HamletLayout.Side.values()) {
                trailEnd |= path.contains(new Cell(CX + side.dx * reach, CZ + side.dz * reach));
            }
            assertTrue("出村小路没铺到 radius + exit_trail seed=" + seed, trailEnd);

            // 荒草几率百分之百：除了晒场和门前保住的几格，土路全被盖掉。
            Plan grown = HamletLayout.plan(HOUSES, overgrown, FLAT, new Random(seed)::nextInt, CX, CZ).orElseThrow();
            Set<Cell> allowed = new HashSet<>();
            for (int x = CX - HamletLayout.PLAZA; x <= CX + HamletLayout.PLAZA; x++) {
                for (int z = CZ - HamletLayout.PLAZA; z <= CZ + HamletLayout.PLAZA; z++) {
                    allowed.add(new Cell(x, z));
                }
            }
            for (Placement house : grown.houses()) {
                Cell step = house.doorstep();
                for (int index = 0; index < HamletLayout.KEPT_FRONT; index++) {
                    allowed.add(new Cell(step.x() + house.facing().dx * index, step.z() + house.facing().dz * index));
                }
            }
            for (Cell cell : grown.path()) {
                assertTrue("荒草几率 100% 仍留下土路格 " + cell + " seed=" + seed, allowed.contains(cell));
            }
        }
    }

    @Test
    public void sameSeedGivesSamePlan() {
        for (long seed = 0; seed < 20; seed++) {
            assertEquals(plan(FLAT, seed), plan(FLAT, seed));
        }
    }

    @Test
    public void waterAtCenterOrEverywhereGivesNothing() {
        assertTrue(plan(terrain((x, z) -> 62, (x, z) -> x == CX && z == CZ), 1).isEmpty());
        for (long seed = 0; seed < 20; seed++) {
            assertTrue(plan(terrain((x, z) -> 62, (x, z) -> true), seed).isEmpty());
        }
    }

    @Test
    public void steepGroundGivesNothing() {
        for (long seed = 0; seed < 20; seed++) {
            assertTrue(plan(terrain((x, z) -> x, (x, z) -> false), seed).isEmpty());
        }
    }

    @Test
    public void housesAndPathsKeepOutOfAPond() {
        // 村东一片圆塘：取样点不落水，土路格也不铺到水上。
        int pondX = CX + 18;
        int pondZ = CZ;
        Terrain pond = terrain((x, z) -> 64, (x, z) -> (x - pondX) * (x - pondX) + (z - pondZ) * (z - pondZ) <= 100);
        int planned = 0;
        for (long seed = 0; seed < 100; seed++) {
            Optional<Plan> result = plan(pond, seed);
            if (result.isEmpty()) {
                continue;
            }
            planned++;
            for (Placement house : result.get().houses()) {
                int[] xs = {house.minX(), (house.minX() + house.maxX()) / 2, house.maxX()};
                int[] zs = {house.minZ(), (house.minZ() + house.maxZ()) / 2, house.maxZ()};
                for (int x : xs) {
                    for (int z : zs) {
                        assertFalse("取样点落水", pond.water(x, z));
                    }
                }
            }
            for (Cell cell : result.get().path()) {
                assertFalse("土路铺到水上", pond.water(cell.x(), cell.z()));
            }
        }
        assertTrue("有塘时排不出的太多：" + planned, planned >= 80);
    }

    @Test
    public void gentleSlopeIsLevelledToTheMean() {
        // 每 8 格高一格：一间屋跨两三格高差，在坡度上限内；地基取取样均值。
        Optional<Plan> result = plan(terrain((x, z) -> 64 + Math.floorDiv(x - CX, 8), (x, z) -> false), 3);
        assertTrue(result.isPresent());
        for (Placement house : result.get().houses()) {
            int low = 64 + Math.floorDiv(house.minX() - CX, 8);
            int high = 64 + Math.floorDiv(house.maxX() - CX, 8);
            assertTrue("地基不在高低之间", house.baseY() >= low && house.baseY() <= high);
        }
    }

    @Test
    public void rotationMatchesVanillaTemplateTransform() {
        // 原版 StructureTemplate.transform 枢轴为零时：顺 90 (x,z)→(-z,x)，180 →(-x,-z)，逆 90 →(z,-x)。
        assertArrayEquals(new int[] {3, 5}, HamletLayout.rotate(3, 5, 0));
        assertArrayEquals(new int[] {-5, 3}, HamletLayout.rotate(3, 5, 1));
        assertArrayEquals(new int[] {-3, -5}, HamletLayout.rotate(3, 5, 2));
        assertArrayEquals(new int[] {5, -3}, HamletLayout.rotate(3, 5, 3));
        // 原版 Rotation.CLOCKWISE_90.rotate(SOUTH) == WEST。
        assertEquals(WEST, SOUTH.turn(1));
        assertEquals(NORTH, SOUTH.turn(2));
    }

    @Test
    public void everyRotationKeepsTheEntranceOnTheOutsideEdge() {
        for (Candidate house : HOUSES) {
            for (int quarters = 0; quarters < 4; quarters++) {
                Placement placed = HamletLayout.at(house, quarters, 0, 0, 0);
                assertTrue(house.id() + " 入口跑出占地", placed.contains(placed.entranceX(), placed.entranceZ()));
                assertEquals(house.facing().turn(quarters), placed.facing());
                int sizeX = quarters % 2 == 0 ? house.sizeX() : house.sizeZ();
                int sizeZ = quarters % 2 == 0 ? house.sizeZ() : house.sizeX();
                assertEquals(sizeX, placed.sizeX());
                assertEquals(sizeZ, placed.sizeZ());
                // 门朝外：顺着朝向走出占地用的步数，和不转时一样。
                Cell step = placed.doorstep();
                int steps = Math.abs(step.x() - placed.entranceX()) + Math.abs(step.z() - placed.entranceZ());
                Placement upright = HamletLayout.at(house, 0, 0, 0, 0);
                Cell uprightStep = upright.doorstep();
                assertEquals(house.id(), Math.abs(uprightStep.x() - upright.entranceX()) + Math.abs(uprightStep.z() - upright.entranceZ()), steps);
            }
        }
    }
}
