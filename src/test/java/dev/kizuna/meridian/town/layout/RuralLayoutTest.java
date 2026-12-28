package dev.kizuna.meridian.town.layout;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import dev.kizuna.meridian.town.layout.RuralLayout.House;
import dev.kizuna.meridian.town.layout.RuralLayout.Kind;
import dev.kizuna.meridian.town.layout.RuralLayout.Lot;
import dev.kizuna.meridian.town.layout.TownLayout.Place;
import dev.kizuna.meridian.wildhouses.layout.HamletLayout;
import dev.kizuna.meridian.wildhouses.layout.HamletLayout.Cell;
import dev.kizuna.meridian.wildhouses.layout.HamletLayout.Placement;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.OptionalInt;
import java.util.Random;
import java.util.Set;
import org.junit.Test;

/** 庄子布局：屋不相压、路通到每家门口、田平、临水的只在水边；种子一样结果一样。 */
public final class RuralLayoutTest {
    private static final RuralLayout.Settings SETTINGS = new RuralLayout.Settings(56, 5, 3, 80, 6, 4, 8);

    private static House house(String id, int width, int depth, boolean wet) {
        return new House(new HamletLayout.Candidate(id, width, depth, width / 2, 2, HamletLayout.Side.NORTH), 1, wet);
    }

    private static List<Kind> kinds() {
        return List.of(new Kind("threshing", Place.SQUARE, 1, 1, List.of(house("threshing", 24, 20, false))),
                new Kind("landing", Place.SHORE, 1, 2, List.of(house("landing_a", 9, 8, true), house("landing_b", 11, 9, true))),
                new Kind("water_home", Place.SHORE, 1, 3, List.of(house("water_home_b", 11, 16, true), house("water_home_c", 15, 17, true))),
                new Kind("river_temple", Place.WATERSIDE, 1, 1, List.of(house("river_temple", 19, 26, false))),
                new Kind("gentry", Place.ANY, 0, 1, List.of(house("gentry", 25, 36, false))),
                new Kind("farm", Place.ANY, 3, 5, List.of(house("farm_a", 19, 18, false), house("farm_b", 17, 21, false), house("farm_c", 22, 17, false))),
                new Kind("tenant", Place.ANY, 3, 6, List.of(house("tenant_a", 11, 9, false), house("tenant_b", 12, 10, false))),
                new Kind("field_hut", Place.FIELD, 1, 2, List.of(house("field_hut", 7, 7, false))),
                new Kind("mortuary", Place.OUTSKIRTS, 0, 1, List.of(house("mortuary", 17, 20, false))),
                new Kind("road_pavilion", Place.ROADSIDE, 1, 1, List.of(house("road_pavilion", 9, 9, false))));
    }

    /** 起伏的地，东边 40 格外一条南北向的河。 */
    private static HamletLayout.Terrain land(int rise, boolean river) {
        return new HamletLayout.Terrain() {
            @Override
            public int surface(int x, int z) {
                return water(x, z) ? 62 : 62 + (int) Math.round(rise * (1 + Math.sin(x / 37.0) * Math.cos(z / 29.0)) / 2);
            }

            @Override
            public boolean water(int x, int z) {
                return river && x >= 40 && x <= 64;
            }
        };
    }

    /** 背面三格以外全是水、正面踩着旱地。 */
    private static RuralLayout.Banks banks(HamletLayout.Terrain terrain) {
        return (house, at) -> {
            boolean behind = at.facing() == HamletLayout.Side.WEST && terrain.water(at.maxX(), at.minZ()) && !terrain.water(at.minX(), at.minZ());
            return behind ? OptionalInt.of(62) : OptionalInt.empty();
        };
    }

    @Test
    public void housesRoadsAndFieldsNeverOverlap() {
        int made = 0;
        for (int rise : new int[] {0, 3, 6}) {
            for (boolean river : new boolean[] {false, true}) {
                HamletLayout.Terrain terrain = land(rise, river);
                for (long seed = 0; seed < 30; seed++) {
                    var plan = RuralLayout.plan(kinds(), SETTINGS, terrain, banks(terrain), new Random(seed)::nextInt, 0, 0);
                    assertEquals("同一个种子两回不一样", plan, RuralLayout.plan(kinds(), SETTINGS, terrain, banks(terrain), new Random(seed)::nextInt, 0, 0));
                    if (plan.isEmpty()) {
                        continue;
                    }
                    made++;
                    check(plan.get(), terrain, river);
                }
            }
        }
        System.out.println("180 回排出 " + made + " 座庄子");
        assertTrue("缓坡上多半排得出，只成了 " + made, made >= 120);
    }

    private static void check(RuralLayout.Plan plan, HamletLayout.Terrain terrain, boolean river) {
        List<Lot> lots = plan.lots();
        assertEquals("打谷场在头一个", Place.SQUARE, lots.getFirst().kind().place());
        Set<Cell> path = new HashSet<>(plan.path());
        for (int i = 0; i < lots.size(); i++) {
            Placement at = lots.get(i).at();
            assertTrue(lots.get(i) + " 离庄心太远，结构块够不着", Math.max(Math.max(-at.minX(), at.maxX()), Math.max(-at.minZ(), at.maxZ())) <= 84);
            for (int j = 0; j < i; j++) {
                Placement other = lots.get(j).at();
                assertTrue(lots.get(i) + " 挨着 " + lots.get(j), at.minX() - 5 > other.maxX() || at.maxX() + 5 < other.minX()
                        || at.minZ() - 5 > other.maxZ() || at.maxZ() + 5 < other.minZ());
            }
            path.forEach(cell -> assertFalse("路穿屋 " + cell, at.contains(cell.x(), cell.z())));
            boolean wet = false;
            for (int x = at.minX(); x <= at.maxX(); x++) {
                for (int z = at.minZ(); z <= at.maxZ(); z++) {
                    wet |= terrain.water(x, z);
                }
            }
            assertEquals(lots.get(i) + " 该不该占着水", lots.get(i).house().wet(), wet);
            assertTrue(lots.get(i) + " 门口没有路", path.contains(at.doorstep()));
        }
        assertTrue("没有河却有临水的屋", river || lots.stream().noneMatch(lot -> lot.house().wet() || lot.kind().place() == Place.WATERSIDE));
        path.forEach(cell -> assertFalse("路铺进水里 " + cell, terrain.water(cell.x(), cell.z())));
        // 从打谷场门口顺着路走得到每一家。
        Set<Cell> reached = new HashSet<>();
        ArrayDeque<Cell> open = new ArrayDeque<>(List.of(lots.getFirst().at().doorstep()));
        while (!open.isEmpty()) {
            Cell cell = open.poll();
            if (path.contains(cell) && reached.add(cell)) {
                for (HamletLayout.Side way : HamletLayout.Side.values()) {
                    open.add(new Cell(cell.x() + way.dx, cell.z() + way.dz));
                }
            }
        }
        lots.forEach(lot -> assertTrue(lot + " 顺着路走不到", reached.contains(lot.at().doorstep())));
        for (RuralLayout.Field field : plan.fields()) {
            assertEquals("田宽", RuralLayout.FIELD_WIDTH, 1 + (field.alongX() ? field.maxZ() - field.minZ() : field.maxX() - field.minX()));
            for (int x = field.minX(); x <= field.maxX(); x++) {
                for (int z = field.minZ(); z <= field.maxZ(); z++) {
                    assertFalse("田压着路", path.contains(new Cell(x, z)));
                    assertFalse("田开在水里", terrain.water(x, z));
                    assertTrue("田不平", Math.abs(terrain.surface(x, z) - field.y()) <= 2);
                    int atX = x;
                    int atZ = z;
                    assertTrue("田压着屋", lots.stream().noneMatch(lot -> lot.at().contains(atX, atZ)));
                }
            }
        }
    }

    /** 离河远的把庄心往河那边挪，压在水里的往岸上退。 */
    @Test
    public void theSeatMovesTowardsTheWater() {
        HamletLayout.Terrain far = new HamletLayout.Terrain() {
            @Override
            public int surface(int x, int z) {
                return 62;
            }

            @Override
            public boolean water(int x, int z) {
                return x >= 56;
            }
        };
        Cell near = RuralLayout.seat(far, 0, 0);
        assertTrue("没往河边挪：" + near, near.x() > 15 && near.x() <= RuralLayout.PULL);
        assertTrue("离岸太近还往里挪", RuralLayout.seat(far, 52, 0).x() < 52);
        HamletLayout.Terrain dry = land(0, false);
        assertEquals("没有水不该挪", new Cell(7, 9), RuralLayout.seat(dry, 7, 9));
    }
}
