package dev.kizuna.meridian.town.world;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.kizuna.meridian.story.api.JianghuSites;
import dev.kizuna.meridian.town.TownMod;
import dev.kizuna.meridian.town.api.TownTraits;
import dev.kizuna.meridian.town.layout.TownLayout;
import dev.kizuna.meridian.wildhouses.api.SettlementSource;
import dev.kizuna.meridian.wildhouses.api.WildSettlement;
import dev.kizuna.meridian.wildhouses.api.WildWorldgen;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.tags.TagKey;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.core.QuartPos;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.BuiltinStructureSets;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 每个世界一座镇，落在哪：世界原点四周一圈候选点里地最平、不压江湖布局的那个。
 * <p>
 * 候选点只由种子定；老存档里去过的由 Wild-Houses 的镇址台账作废，全作废时一圈圈往外扩，最远 {@link #FARTHEST} 格。
 * 挑哪个要看江湖布局，而布局会变（没定好、据点挪开、路亭放弃），所以头一回挑定就记进存档、不再改：
 * 不然重开服后另一个候选点变成最好的，同一个世界会长出第二座镇。
 */
public final class TownSites extends SavedData implements WildWorldgen.Sites {
    private static final Logger LOGGER = LoggerFactory.getLogger(TownMod.MOD_ID);
    /** 候选点个数，绕原点一圈均匀排开。 */
    static final int SPOTS = 12;
    /** 候选点离原点最近、最远多少格。 */
    static final int NEAR = 1400;
    static final int FAR = 2000;
    /** 外扩一圈加多少格；最远到多少格。 */
    static final int RING = 800;
    public static final int FARTHEST = 6000;
    /** 不会有人安家立镇的地方。 */
    private static final TagKey<Biome> UNFIT = TagKey.create(Registries.BIOME, TownMod.id("unfit_for_town"));
    /** 量地：每边取几个点。 */
    static final int SAMPLES = 9;
    /** 落水的点最多几个，过了不放。 */
    static final int MAX_WET = SAMPLES * SAMPLES / 4;
    /** 一个落水点折几格高差。 */
    static final int WET_COST = 4;
    /** 挨着别的地表结构的候选点加这么多罚分：别处都放不下时才轮到它。 */
    static final int CROWDED = 1000;
    /** 离村庄、别的地表结构的起点至少多少区块：镇半边 6，外圈接坡 2，村庄自己往外最远约 5，别的约 2。 */
    static final int VILLAGE_REACH = 13;
    static final int SURFACE_REACH = 10;

    /** 挑定的镇址：起点区块、镇心一带的地面高、镇的脾性。 */
    public record Choice(ChunkPos chunk, int ground, TownTraits traits) {
        static final Codec<Choice> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                ChunkPos.CODEC.fieldOf("chunk").forGetter(Choice::chunk),
                Codec.INT.fieldOf("ground").forGetter(Choice::ground),
                TownTraits.CODEC.fieldOf("traits").forGetter(Choice::traits)
        ).apply(instance, Choice::new));
    }

    public static final Codec<TownSites> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Choice.CODEC.optionalFieldOf("chosen").forGetter(sites -> sites.chosen),
            Codec.BOOL.optionalFieldOf("swept", false).forGetter(sites -> sites.swept),
            EdgeWatch.CODEC.optionalFieldOf("edges").forGetter(sites -> Optional.of(sites.edges)),
            Codec.LONG.listOf().optionalFieldOf("tiles", List.of()).forGetter(sites -> Arrays.stream(sites.tiles.toLongArray()).boxed().toList()),
            BlockPos.CODEC.listOf().optionalFieldOf("boards", List.of()).forGetter(sites -> List.copyOf(sites.boards))
    ).apply(instance, TownSites::new));
    static final SavedDataType<TownSites> TYPE = new SavedDataType<>(TownMod.id("town_site"), TownSites::new, CODEC, null);

    /** 种子 → 挑定的镇址（空：没有一个候选点放得下）。世界生成线程、铺路推算线程共用。 */
    private static final Map<Long, Optional<Choice>> CHOSEN = new ConcurrentHashMap<>();

    private Optional<Choice> chosen;
    /** 半空的零碎扫过没有，见 {@link TownSweep}。 */
    private boolean swept;
    /** 镇边各段还要不要看有没有水淌进来。 */
    private final EdgeWatch edges;
    /** 扫过的小块：玩家走到哪扫到哪，要好几趟才扫得完；重进世界不回头再扫，免得动到人住进来以后放的东西。 */
    private final BitSet tiles;
    /** 立过告示板的地方：只立一回，被人拆了不再补。 */
    private final Set<BlockPos> boards;

    public TownSites() {
        this(Optional.empty(), false, Optional.empty(), List.of(), List.of());
    }

    private TownSites(Optional<Choice> chosen, boolean swept, Optional<EdgeWatch> edges, List<Long> tiles, List<BlockPos> boards) {
        this.chosen = chosen;
        this.swept = swept;
        this.edges = edges.orElseGet(() -> swept ? EdgeWatch.over(TownSweep.edges()) : new EdgeWatch());
        this.tiles = BitSet.valueOf(tiles.stream().mapToLong(Long::longValue).toArray());
        this.boards = new HashSet<>(boards);
    }

    // ---- 候选点 ----

    @Override
    public List<ChunkPos> candidates(long seed) {
        return circle(seed, 0);
    }

    @Override
    public List<ChunkPos> ring(long seed, int ring) {
        return FAR + ring * RING > FARTHEST ? List.of() : circle(seed, ring);
    }

    private static List<ChunkPos> circle(long seed, int ring) {
        SplittableRandom random = new SplittableRandom(seed ^ 0x746F776E73697465L ^ ring * 0x9E3779B97F4A7C15L);
        double turn = random.nextDouble();
        List<ChunkPos> out = new ArrayList<>();
        for (int i = 0; i < SPOTS; i++) {
            double angle = Math.TAU * (i + turn) / SPOTS;
            double away = NEAR + ring * RING + random.nextDouble() * (FAR - NEAR);
            out.add(new ChunkPos((int) Math.round(Math.cos(angle) * away) >> 4, (int) Math.round(Math.sin(angle) * away) >> 4));
        }
        return List.copyOf(out);
    }

    /** 以 chunk 正中为镇心的整片占地（世界坐标）。 */
    public static TownLayout.Box area(ChunkPos chunk) {
        int x0 = chunk.getMiddleBlockX() - TownLayout.SIDE / 2;
        int z0 = chunk.getMiddleBlockZ() - TownLayout.SIDE / 2;
        return new TownLayout.Box(x0, z0, x0 + TownLayout.SIDE - 1, z0 + TownLayout.SIDE - 1);
    }

    // ---- 挑 ----

    /** 这个世界的镇落在哪；没有放得下的为空。头一回调时量全部候选点的地，之后直接取。世界生成线程上可调。 */
    public static Optional<Choice> choose(long seed, ChunkGenerator generator, LevelHeightAccessor accessor, RandomState random,
                                          RegistryAccess registries) {
        return CHOSEN.computeIfAbsent(seed, key -> {
            long began = System.nanoTime();
            Optional<JianghuSites.Layout> layout = JianghuSites.snapshot();
            Choice best = null;
            int bestScore = Integer.MAX_VALUE;
            for (ChunkPos chunk : WildWorldgen.openSites(TownStructure.KIND, seed)) {
                int[] ground = survey(generator, accessor, random, area(chunk), layout);
                if (ground == null) {
                    continue;
                }
                int score = ground[1] + (crowded(seed, generator, accessor, random, registries, chunk) ? CROWDED : 0);
                if (score < bestScore) {
                    best = new Choice(chunk, ground[0], TownTraits.FIRST);
                    bestScore = score;
                }
            }
            LOGGER.info("江湖城镇：种子 {} 的镇址 {}，罚分 {}，用时 {} ms", seed, best, bestScore, (System.nanoTime() - began) / 1_000_000);
            return Optional.ofNullable(best);
        });
    }

    /**
     * 镇连外圈接坡占的地，给江湖布局让开用；还没挑的当场挑定（布局这时没定，两边同时挑会撞上，镇先占）。
     * 这个世界不会长镇（超平坦、别的维度生成器）时为空。后台线程上可调。
     */
    public static List<BoundingBox> claim(ServerLevel level) {
        var source = level.getChunkSource();
        return choose(level.getSeed(), source.getGenerator(), level, source.randomState(), level.registryAccess()).map(choice -> {
            TownLayout.Box area = area(choice.chunk()).grow(dev.kizuna.meridian.town.layout.TownTerrace.RING);
            return new BoundingBox(area.x0(), level.getMinY(), area.z0(), area.x1(), level.getMaxY(), area.z1());
        }).stream().toList();
    }

    /**
     * 这处范围压不压着、挨不挨着剧情场地和路边小件，空出的宽和镇一样。剧情场地不走原版结构生成，野外地点推算不到，要在这里拦；
     * 布局还没定时先放行，那时长出来的由剧情那边的新地判断避开。
     */
    public static boolean onStory(Optional<JianghuSites.Layout> layout, BoundingBox bounds) {
        return !clearOfStory(new TownLayout.Box(bounds.minX(), bounds.minZ(), bounds.maxX(), bounds.maxZ()), layout);
    }

    /**
     * 镇的地面盖不盖得到原版（或数据包）地表结构的候选起点：村庄、前哨站这些落得比镇早，镇再盖上去会留下半截屋子。
     * 只核候选点和那里的群系，不看对方自己的地形条件，宁可多躲。野外聚落、野外地点反过来让着镇，不算。
     */
    public static boolean crowded(long seed, ChunkGenerator generator, LevelHeightAccessor accessor, RandomState random,
                           RegistryAccess registries, ChunkPos chunk) {
        for (var entry : registries.lookupOrThrow(Registries.STRUCTURE_SET).entrySet()) {
            StructureSet set = entry.getValue();
            if (!(set.placement() instanceof RandomSpreadStructurePlacement spread) || set.structures().stream()
                    .map(one -> one.structure().value())
                    .noneMatch(one -> one.step() == GenerationStep.Decoration.SURFACE_STRUCTURES && !(one instanceof SettlementSource))) {
                continue;
            }
            int reach = entry.getKey().equals(BuiltinStructureSets.VILLAGES) ? VILLAGE_REACH : SURFACE_REACH;
            int spacing = spread.spacing();
            for (int x = Math.floorDiv(chunk.x() - reach, spacing); x <= Math.floorDiv(chunk.x() + reach, spacing); x++) {
                for (int z = Math.floorDiv(chunk.z() - reach, spacing); z <= Math.floorDiv(chunk.z() + reach, spacing); z++) {
                    ChunkPos start = spread.getPotentialStructureChunk(seed, x * spacing, z * spacing);
                    if (Math.max(Math.abs(start.x() - chunk.x()), Math.abs(start.z() - chunk.z())) > reach
                            || !spread.applyAdditionalChunkRestrictions(start.x(), start.z(), seed)) {
                        continue;
                    }
                    int blockX = start.getMiddleBlockX();
                    int blockZ = start.getMiddleBlockZ();
                    int y = generator.getFirstOccupiedHeight(blockX, blockZ, Heightmap.Types.WORLD_SURFACE_WG, accessor, random);
                    var biome = generator.getBiomeSource().getNoiseBiome(QuartPos.fromBlock(blockX), QuartPos.fromBlock(y),
                            QuartPos.fromBlock(blockZ), random.sampler());
                    if (set.structures().stream().anyMatch(one -> one.structure().value().biomes().contains(biome))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** 量一块地：{地面高中位数, 罚分}；压了江湖布局、落水太多、沾着不安家的地方的为 null。 */
    private static int[] survey(ChunkGenerator generator, LevelHeightAccessor accessor, RandomState random, TownLayout.Box area,
                                Optional<JianghuSites.Layout> layout) {
        if (!clearOfStory(area, layout)) {
            return null;
        }
        int[] heights = new int[SAMPLES * SAMPLES];
        int wet = 0;
        for (int i = 0; i < 9; i++) {
            int x = area.x0() + (TownLayout.SIDE - 1) * (i / 3) / 2;
            int z = area.z0() + (TownLayout.SIDE - 1) * (i % 3) / 2;
            int y = generator.getFirstOccupiedHeight(x, z, Heightmap.Types.WORLD_SURFACE_WG, accessor, random);
            if (generator.getBiomeSource().getNoiseBiome(QuartPos.fromBlock(x), QuartPos.fromBlock(y), QuartPos.fromBlock(z),
                    random.sampler()).is(UNFIT)) {
                return null;
            }
        }
        for (int i = 0; i < heights.length; i++) {
            int x = area.x0() + (TownLayout.SIDE - 1) * (i / SAMPLES) / (SAMPLES - 1);
            int z = area.z0() + (TownLayout.SIDE - 1) * (i % SAMPLES) / (SAMPLES - 1);
            int surface = generator.getFirstOccupiedHeight(x, z, Heightmap.Types.WORLD_SURFACE_WG, accessor, random);
            heights[i] = generator.getFirstOccupiedHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG, accessor, random);
            if (surface > heights[i] && ++wet > MAX_WET) {
                return null;
            }
        }
        Arrays.sort(heights);
        return new int[] {heights[heights.length / 2], heights[heights.length - 1] - heights[0] + WET_COST * wet};
    }

    /** 这块占地（连外圈接坡）压不压江湖布局的据点、路亭、土地庙。 */
    public static boolean clearOfStory(TownLayout.Box area, Optional<JianghuSites.Layout> layout) {
        if (layout.isEmpty()) {
            return true;
        }
        TownLayout.Box wide = area.grow(dev.kizuna.meridian.town.layout.TownTerrace.RING);
        List<BoundingBox> taken = new ArrayList<>();
        layout.get().sites().forEach(site -> site.bounds().ifPresent(taken::add));
        layout.get().waysides().stream().filter(side -> !side.abandoned()).forEach(side -> taken.add(side.bounds()));
        return taken.stream().noneMatch(box -> wide.overlaps(new TownLayout.Box(box.minX(), box.minZ(), box.maxX(), box.maxZ())));
    }

    // ---- 存档 ----

    /** 主世界载入时（生成出生点之前）：存档里挑定过的直接用。 */
    public static void load(ServerLevel level) {
        if (level.dimension() == Level.OVERWORLD) {
            Optional<Choice> saved = level.getDataStorage().computeIfAbsent(TYPE).chosen;
            if (saved.isPresent()) {
                CHOSEN.put(level.getSeed(), saved);
            }
        }
    }

    /** 主线程上隔一会儿调一次：后台挑定了就记进存档。 */
    public static void save(ServerLevel level) {
        Optional<Choice> now = CHOSEN.getOrDefault(level.getSeed(), Optional.empty());
        TownSites data = level.getDataStorage().computeIfAbsent(TYPE);
        if (now.isPresent() && data.chosen.isEmpty()) {
            data.chosen = now;
            data.setDirty();
        }
    }

    static TownSites data(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(TYPE);
    }

    /** 镇落好以后的扫尾（半空零碎、泉眼）做完没有。 */
    public static boolean swept(ServerLevel level) {
        return data(level).swept();
    }

    boolean swept() {
        return swept;
    }

    BitSet tiles() {
        return tiles;
    }

    void sweptTile(int tile) {
        tiles.set(tile);
        setDirty();
    }

    boolean board(BlockPos at) {
        return boards.contains(at);
    }

    void boardUp(BlockPos at) {
        boards.add(at.immutable());
        setDirty();
    }

    void finishSweep() {
        tiles.clear();
        swept = true;
        setDirty();
    }

    public EdgeWatch edges() {
        return edges;
    }

    /** 这一格在不在挑定的那座镇里（按占地看，不管高低）；镇还没挑定时都不在。 */
    public static boolean inTown(ServerLevel level, BlockPos pos) {
        if (level.dimension() != Level.OVERWORLD) {
            return false;
        }
        return data(level).chosen.map(choice -> area(choice.chunk()))
                .filter(area -> pos.getX() >= area.x0() && pos.getX() <= area.x1() && pos.getZ() >= area.z0() && pos.getZ() <= area.z1())
                .isPresent();
    }

    /** 见 {@link TownTraits#of}。 */
    public static Optional<TownTraits> traits(ServerLevel level, WildSettlement settlement) {
        BlockPos center = settlement.center();
        return !settlement.kind().equals(TownStructure.KIND) ? Optional.empty() : data(level).chosen
                .filter(choice -> choice.chunk().getMiddleBlockX() == center.getX() && choice.chunk().getMiddleBlockZ() == center.getZ())
                .map(Choice::traits);
    }

    /** 挑定的镇心。 */
    Optional<BlockPos> center() {
        return chosen.map(choice -> new BlockPos(choice.chunk().getMiddleBlockX(), choice.ground(), choice.chunk().getMiddleBlockZ()));
    }

    /** 关服时清掉（同一进程里可能再开别的存档，种子可以相同）。 */
    public static void forget() {
        CHOSEN.clear();
    }
}
