package dev.kizuna.meridian.roads.world;

import dev.kizuna.meridian.roads.plan.RoadKind;
import dev.kizuna.meridian.roads.plan.Rect;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.Holder;
import net.minecraft.world.level.levelgen.structure.StructureSet;

/** 测试用：替路网记下一条定了线、一块没铺的路，和按铺路那一套推算一个结构集的占地。放在铺路的包里才够得着。 */
public final class PlannedRoadForTest {
    private PlannedRoadForTest() { }

    /** 一块区域里这个结构集长得出的每一处占地（连外圈）。 */
    public static List<Rect> sites(Forecast.Sources sources, int regionX, int regionZ, Holder<StructureSet> set) {
        return Forecast.avoided(sources, regionX, regionZ, List.of(set));
    }

    /** 主线程：东西向一条官道，从 (fromX, z) 到 (toX, z)。 */
    public static void adopt(String id, int fromX, int toX, int z) {
        List<int[]> points = new ArrayList<>();
        for (int x = fromX; x <= toX; x += 2) {
            points.add(new int[] {x, z});
        }
        Roads.current().adoptForTest(Route.planned(id, RoadKind.TRUNK, "西头", "东头", points, Optional.empty(), new int[0]),
                Forecast.regionOf(fromX), Forecast.regionOf(z));
    }
}
