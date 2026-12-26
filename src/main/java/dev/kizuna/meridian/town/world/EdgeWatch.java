package dev.kizuna.meridian.town.world;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.IntStream;

/**
 * 镇边一段一段各看几回、看到什么时候为止，随镇址进存档。头一回看见就开始计时：
 * 回数用完，或者满了 {@link #LASTS} 刻，先到的为准，这一段从此不再看，也就不再碰那里的水。
 */
public final class EdgeWatch {
    /** 一段最多看几回：够水从看得见的远处淌过来。 */
    public static final int LOOKS = 6;
    /** 从头一回看起，最多管三个游戏日。 */
    public static final long LASTS = 3 * 24_000L;

    /** 一段：头一回看是什么时候（世界总刻数），还剩几回。 */
    private record Edge(int index, long since, int left) {
        static final Codec<Edge> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.INT.fieldOf("edge").forGetter(Edge::index),
                Codec.LONG.fieldOf("since").forGetter(Edge::since),
                Codec.INT.fieldOf("left").forGetter(Edge::left)
        ).apply(instance, Edge::new));
    }

    static final Codec<EdgeWatch> CODEC = Edge.CODEC.listOf().xmap(EdgeWatch::new, watch -> List.copyOf(watch.edges.values()));

    private final Map<Integer, Edge> edges = new TreeMap<>();

    public EdgeWatch() { }

    private EdgeWatch(List<Edge> saved) {
        saved.forEach(edge -> edges.put(edge.index(), edge));
    }

    /** 前 count 段都看完了的：这本账还没有的时候就已经扫完的镇，玩家早住进去了，不回头再看。 */
    static EdgeWatch over(int count) {
        return new EdgeWatch(IntStream.range(0, count).mapToObj(index -> new Edge(index, 0, 0)).toList());
    }

    /** 这一段现在还该不该看。 */
    public boolean open(int index, long time) {
        Edge edge = edges.get(index);
        return edge == null || edge.left() > 0 && time - edge.since() < LASTS;
    }

    /** 看过一眼：头一回从这时起计时；counts 为假时不扣回数（水是从没载入的地方来的，还没找到头），期限照走。 */
    void looked(int index, long time, boolean counts) {
        Edge edge = edges.getOrDefault(index, new Edge(index, time, LOOKS));
        edges.put(index, new Edge(index, edge.since(), edge.left() - (counts ? 1 : 0)));
    }
}
