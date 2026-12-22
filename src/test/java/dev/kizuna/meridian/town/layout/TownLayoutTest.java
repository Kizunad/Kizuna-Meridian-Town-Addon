package dev.kizuna.meridian.town.layout;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import dev.kizuna.meridian.town.layout.TownLayout.Box;
import dev.kizuna.meridian.town.layout.TownLayout.Kind;
import dev.kizuna.meridian.town.layout.TownLayout.Lot;
import dev.kizuna.meridian.town.layout.TownLayout.Place;
import dev.kizuna.meridian.town.layout.TownLayout.Variant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.Test;

/** 布局和台地的纯函数：用建筑清单上的占地上限当尺寸，几百个种子逐个验。 */
public class TownLayoutTest {
    private static final int SEEDS = 300;

    private static Kind kind(String id, Place place, int min, int max, int weight, int... sizes) {
        List<Variant> variants = new ArrayList<>();
        for (int i = 0; i < sizes.length; i += 2) {
            variants.add(new Variant(id + "_" + i / 2, sizes[i], sizes[i + 1], 1));
        }
        return new Kind(id, place, min, max, weight, variants);
    }

    /** 清单（handoff 的城镇建筑任务书）里各类建筑的占地上限。 */
    static List<Kind> full() {
        return List.of(kind("inn", Place.CORNER, 1, 1, 0, 40, 50, 32, 32), kind("escort", Place.CORNER, 1, 1, 0, 34, 40),
                kind("teahouse", Place.STREET, 1, 2, 1, 16, 16, 16, 16), kind("smithy", Place.STREET, 1, 1, 0, 17, 16),
                kind("apothecary", Place.STREET, 1, 1, 0, 15, 18), kind("general", Place.STREET, 1, 2, 2, 13, 16),
                kind("pawnshop", Place.STREET, 1, 1, 0, 13, 16), kind("tavern", Place.STREET, 1, 2, 1, 15, 15),
                kind("bookshop", Place.STREET, 1, 1, 0, 13, 16), kind("post_stable", Place.ANY, 1, 1, 0, 24, 22),
                kind("ancestral", Place.ANY, 1, 1, 0, 21, 26),
                kind("home_yard", Place.ANY, 3, 40, 4, 19, 22, 19, 22), kind("home_street", Place.ANY, 3, 40, 5, 11, 15, 11, 15),
                kind("home_small", Place.ANY, 2, 40, 3, 9, 9), kind("archway", Place.GATE, 4, 4, 0, 15, 5));
    }

    @Test
    public void everySeedPlacesEveryRequiredBuildingWithoutOverlap() {
        int fewest = Integer.MAX_VALUE;
        for (long seed = 0; seed < SEEDS; seed++) {
            TownLayout.Plan plan = TownLayout.plan(seed, full());
            assertEquals("同一种子两次不一样", plan, TownLayout.plan(seed, full()));
            assertTrue("种子 " + seed + " 没放下 " + plan.missing(), plan.missing().isEmpty());
            fewest = Math.min(fewest, plan.lots().size());
            Box town = new Box(0, 0, TownLayout.SIDE - 1, TownLayout.SIDE - 1);
            int mid = TownLayout.SIDE / 2;
            int half = TownLayout.STREET / 2;
            Box northSouth = new Box(mid - half, 0, mid + half, TownLayout.SIDE - 1);
            Box eastWest = new Box(0, mid - half, TownLayout.SIDE - 1, mid + half);
            for (int i = 0; i < plan.lots().size(); i++) {
                Lot lot = plan.lots().get(i);
                assertTrue(lot + " 出了镇", town.contains(lot.box().x0(), lot.box().z0()) && town.contains(lot.box().x1(), lot.box().z1()));
                if (lot.kind().place() != Place.GATE) {
                    assertTrue(lot + " 压着大街", !lot.box().overlaps(northSouth) && !lot.box().overlaps(eastWest));
                    assertEquals("恰好在一个台面里：" + lot, 1, plan.zones().stream().filter(zone -> zone.contains(lot.box().x0(), lot.box().z0())
                            && zone.contains(lot.box().x1(), lot.box().z1())).count());
                }
                assertTrue(lot + " 压着横巷", plan.lanes().stream().noneMatch(lane -> lane.overlaps(lot.box())));
                for (int j = 0; j < i; j++) {
                    assertTrue(lot + " 压着 " + plan.lots().get(j), !lot.box().overlaps(plan.lots().get(j).box()));
                }
            }
        }
        System.out.println("一座镇最少 " + fewest + " 座");
        assertTrue("一座镇才 " + fewest + " 座", fewest >= 35);
    }

    /** 起伏地形上：从镇心出发，一步最多升降 1 格，走得到每扇城门和每间屋正门口外。 */
    @Test
    public void everyDoorIsReachableOnRollingGround() {
        int[] worst = new int[1];
        for (int rise : new int[] {0, 8, 16, 28}) {
            int blocked = 0;
            int doors = 0;
            for (long seed = 0; seed < 20; seed++) {
                TownLayout.Plan plan = TownLayout.plan(seed, full());
                Random random = new Random(seed);
                double tilt = random.nextDouble() * Math.TAU;
                double wave = 25 + random.nextDouble() * 30;
                int height = rise;
                TownTerrace.Heights heights = (x, z) -> {
                    double along = (Math.cos(tilt) * (x - 96) + Math.sin(tilt) * (z - 96)) / 192;
                    int y = 70 + (int) Math.round(height * (along + 0.25 * Math.sin(x / wave) * Math.cos(z / wave)));
                    return new int[] {y, y};
                };
                TownTerrace.Ground ground = TownTerrace.plan(plan, heights);
                boolean[] reached = walk(ground);
                for (Lot lot : plan.lots()) {
                    if (lot.kind().place() == Place.GATE) {
                        continue;
                    }
                    int z = lot.front() == TownLayout.Facing.NORTH ? lot.box().z0() - 1 : lot.box().z1() + 1;
                    doors++;
                    int x = lot.box().cx();
                    if (!reached[z * TownLayout.SIDE + x] || Math.abs(ground.at(x, z) - ground.lotLevel(lot.box())) > 1) {
                        blocked++;
                    }
                }
            }
            System.out.println("起伏 " + rise + "：" + doors + " 扇门，走不到 " + blocked);
            worst[0] = Math.max(worst[0], rise <= 16 ? blocked : 0);
        }
        assertEquals("起伏 16 格以内有走不到的门", 0, worst[0]);
    }

    /** 起伏地形上：巷子横着一样平，顺着走一步升降不过 1。 */
    @Test
    public void lanesAreLevelAcrossAndClimbOneStepAtATime() {
        for (int rise : new int[] {0, 8, 16}) {
            int tilted = 0;
            int cliffs = 0;
            int rows = 0;
            for (long seed = 0; seed < 20; seed++) {
                TownLayout.Plan plan = TownLayout.plan(seed, full());
                double tilt = new Random(seed).nextDouble() * Math.TAU;
                int height = rise;
                TownTerrace.Ground ground = TownTerrace.plan(plan, (x, z) -> {
                    double along = (Math.cos(tilt) * (x - 96) + Math.sin(tilt) * (z - 96)) / 192;
                    int y = 70 + (int) Math.round(height * (along + 0.25 * Math.sin(x / 40.0) * Math.cos(z / 40.0)));
                    return new int[] {y, y};
                });
                for (Box lane : plan.lanes()) {
                    boolean alongX = lane.x1() - lane.x0() >= lane.z1() - lane.z0();
                    int from = alongX ? lane.x0() : lane.z0();
                    int to = alongX ? lane.x1() : lane.z1();
                    int last = Integer.MIN_VALUE;
                    for (int t = from; t <= to; t++) {
                        int cx = alongX ? t : lane.cx();
                        int cz = alongX ? lane.cz() : t;
                        if (cx < 0 || cz < 0 || cx >= TownLayout.SIDE || cz >= TownLayout.SIDE) {
                            continue;
                        }
                        int y = ground.at(cx, cz);
                        rows++;
                        // 两条巷子交会、巷子接大街的那几格跟着先定高的那条走。
                        boolean junction = ground.street(cx, cz) || plan.lanes().stream().anyMatch(other -> other != lane && other.grow(1).contains(cx, cz));
                        tilted += !junction && (y != ground.at(alongX ? cx : lane.x0(), alongX ? lane.z0() : cz)
                                || y != ground.at(alongX ? cx : lane.x1(), alongX ? lane.z1() : cz)) ? 1 : 0;
                        cliffs += last != Integer.MIN_VALUE && Math.abs(y - last) > 1 ? 1 : 0;
                        last = y;
                    }
                }
            }
            System.out.println("起伏 " + rise + "：巷子 " + rows + " 截，横着不平 " + tilted + "，一步过 1 格 " + cliffs);
            assertEquals("巷子横着不平", 0, tilted);
            assertEquals("巷子里有一步上不去的坎", 0, cliffs);
        }
    }

    /** 从镇心一格一格走，一步升降不过 1，不进屋占的地。 */
    static boolean[] walk(TownTerrace.Ground ground) {
        int side = TownLayout.SIDE;
        boolean[] blocked = new boolean[side * side];
        for (Box lot : ground.lots()) {
            if (!ground.street(lot.cx(), lot.cz())) {
                for (int z = lot.z0(); z <= lot.z1(); z++) {
                    Arrays.fill(blocked, z * side + lot.x0(), z * side + lot.x1() + 1, true);
                }
            }
        }
        boolean[] seen = new boolean[side * side];
        ArrayDeque<Integer> queue = new ArrayDeque<>(List.of(side / 2 * side + side / 2));
        seen[side / 2 * side + side / 2] = true;
        while (!queue.isEmpty()) {
            int at = queue.poll();
            int x = at % side;
            int z = at / side;
            for (int[] next : new int[][] {{x + 1, z}, {x - 1, z}, {x, z + 1}, {x, z - 1}}) {
                int n = next[1] * side + next[0];
                if (next[0] >= 0 && next[1] >= 0 && next[0] < side && next[1] < side && !seen[n] && !blocked[n]
                        && Math.abs(ground.at(x, z) - ground.at(next[0], next[1])) <= 1) {
                    seen[n] = true;
                    queue.add(n);
                }
            }
        }
        return seen;
    }

    /** 街灯不挡路、不压屋、不压门前石级。 */
    @Test
    public void lampsStandClear() {
        TownLayout.Plan plan = TownLayout.plan(7, full());
        int[] doors = plan.lots().stream().filter(lot -> lot.kind().place() != Place.GATE).flatMapToInt(lot -> java.util.stream.IntStream.of(
                lot.box().cx(), lot.front() == TownLayout.Facing.NORTH ? lot.box().z0() - 1 : lot.box().z1() + 1, 0,
                lot.front() == TownLayout.Facing.NORTH ? -1 : 1)).toArray();
        List<int[]> lamps = TownLayout.lamps(plan, doors, List.of());
        System.out.println("街灯 " + lamps.size() + " 盏");
        assertTrue("街灯太少：" + lamps.size(), lamps.size() > 30);
        for (int[] lamp : lamps) {
            Box box = new Box(lamp[0], lamp[1], lamp[0], lamp[1]).grow(1);
            assertTrue(plan.lots().stream().noneMatch(lot -> lot.box().overlaps(box)));
            assertTrue(plan.lanes().stream().noneMatch(box::overlaps));
        }
    }

    /** 平地上每座镇都有一处告示板、四处拴马桩，不压屋和街巷，也不和街灯挤。 */
    @Test
    public void nooksStandClear() {
        for (long seed = 0; seed < 100; seed++) {
            TownLayout.Plan plan = TownLayout.plan(seed, full());
            int[] doors = plan.lots().stream().filter(lot -> lot.kind().place() != Place.GATE).flatMapToInt(lot -> java.util.stream.IntStream.of(
                    lot.box().cx(), lot.front() == TownLayout.Facing.NORTH ? lot.box().z0() - 1 : lot.box().z1() + 1, 0,
                    lot.front() == TownLayout.Facing.NORTH ? -1 : 1)).toArray();
            List<TownLayout.Nook> nooks = TownLayout.nooks(plan, doors, (x, z) -> 0);
            assertEquals("种子 " + seed, 1, nooks.stream().filter(nook -> nook.place() == Place.BOARD).count());
            assertEquals("种子 " + seed, 4, nooks.stream().filter(nook -> nook.place() == Place.TETHER).count());
            List<int[]> lamps = TownLayout.lamps(plan, doors, nooks);
            for (TownLayout.Nook nook : nooks) {
                assertTrue(plan.lots().stream().noneMatch(lot -> lot.box().overlaps(nook.box())));
                assertTrue(plan.lanes().stream().noneMatch(nook.box()::overlaps));
                assertTrue(nooks.stream().noneMatch(other -> other != nook && other.box().overlaps(nook.box())));
                assertTrue(lamps.stream().noneMatch(lamp -> new Box(lamp[0], lamp[1], lamp[0], lamp[1]).grow(1).overlaps(nook.box())));
            }
        }
    }

    /** 补完灯，镇里的空地只剩零星几格照不到；灯不压屋、街巷、门前石级，灯和灯不挤。 */
    @Test
    public void backLampsLightTheYards() {
        int most = 0;
        int walls = 0;
        int wells = 0;
        int stalls = 0;
        for (long seed = 0; seed < 20; seed++) {
            TownLayout.Plan plan = TownLayout.plan(seed, full());
            int[] doors = plan.lots().stream().filter(lot -> lot.kind().place() != Place.GATE).flatMapToInt(lot -> java.util.stream.IntStream.of(
                    lot.box().cx(), lot.front() == TownLayout.Facing.NORTH ? lot.box().z0() - 1 : lot.box().z1() + 1, 0,
                    lot.front() == TownLayout.Facing.NORTH ? -1 : 1)).toArray();
            List<TownLayout.Nook> nooks = TownLayout.nooks(plan, doors, (x, z) -> 0);
            List<TownLayout.Nook> yards = TownLayout.yards(plan, doors, nooks, (x, z) -> 0);
            wells += (int) yards.stream().filter(yard -> yard.place() == Place.WELL).count();
            stalls += (int) yards.stream().filter(yard -> yard.place() == Place.TEASTALL).count();
            nooks = new ArrayList<>(nooks);
            nooks.addAll(yards);
            List<int[]> street = new ArrayList<>(TownLayout.lamps(plan, doors, nooks));
            List<TownLayout.Nook> hung = TownLayout.wallLamps(plan, doors, nooks, street, (x, z) -> 0);
            walls = Math.max(walls, hung.size());
            nooks.addAll(hung);
            hung.forEach(lamp -> street.add(new int[] {lamp.box().cx(), lamp.box().cz()}));
            for (TownLayout.Nook nook : nooks) {
                assertTrue(plan.lots().stream().noneMatch(lot -> lot.box().overlaps(nook.box())));
                assertTrue(plan.lanes().stream().noneMatch(nook.box()::overlaps));
            }
            List<int[]> back = TownLayout.backLamps(plan, doors, nooks, street, (x, z) -> 0);
            most = Math.max(most, back.size());
            List<int[]> all = new ArrayList<>(street);
            all.addAll(back);
            for (int[] lamp : back) {
                Box box = new Box(lamp[0], lamp[1], lamp[0], lamp[1]).grow(1);
                assertTrue(plan.lots().stream().noneMatch(lot -> lot.box().overlaps(box)));
                assertTrue(plan.lanes().stream().noneMatch(box::overlaps));
                assertTrue(nooks.stream().noneMatch(nook -> nook.box().overlaps(box)));
                assertTrue(all.stream().noneMatch(other -> other != lamp && Math.abs(other[0] - lamp[0]) < 3 && Math.abs(other[1] - lamp[1]) < 3));
            }
            int far = 0;
            int open = 0;
            for (int z = 0; z < TownLayout.SIDE; z++) {
                for (int x = 0; x < TownLayout.SIDE; x++) {
                    int cx = x;
                    int cz = z;
                    if (plan.lots().stream().anyMatch(lot -> lot.box().contains(cx, cz))) {
                        continue;
                    }
                    open++;
                    far += all.stream().noneMatch(lamp -> Math.abs(lamp[0] - cx) + Math.abs(lamp[1] - cz) <= TownLayout.LAMP_REACH) ? 1 : 0;
                }
            }
            assertTrue("种子 " + seed + " 有 " + far + " / " + open + " 格离灯太远", far * 100 < open);
        }
        System.out.println("屋后补灯最多 " + most + " 盏，贴墙灯最多 " + walls + " 盏；20 座镇里 " + wells + " 座有井、" + stalls + " 座有茶摊");
        assertTrue("补灯太多：" + most, most <= 200);
    }
}
