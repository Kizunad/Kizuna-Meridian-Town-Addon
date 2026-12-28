package dev.kizuna.meridian.town;

import dev.kizuna.meridian.story.api.JianghuSites;
import dev.kizuna.meridian.town.api.TownTraits;
import dev.kizuna.meridian.town.layout.TownLayout;
import dev.kizuna.meridian.town.layout.TownTerrace;
import dev.kizuna.meridian.town.world.TownBuilding;
import dev.kizuna.meridian.town.world.TownGround;
import dev.kizuna.meridian.town.world.TownLamp;
import dev.kizuna.meridian.town.world.TownSites;
import dev.kizuna.meridian.town.world.TownStructure;
import dev.kizuna.meridian.town.world.EdgeWatch;
import dev.kizuna.meridian.town.world.TownSweep;
import dev.kizuna.meridian.wildhouses.api.WildHouse;
import dev.kizuna.meridian.wildhouses.api.WildSettlement;
import dev.kizuna.meridian.wildhouses.api.WildSettlements;
import dev.kizuna.meridian.wildhouses.api.WildWorldgen;
import dev.kizuna.meridian.wildhouses.world.SettlementGroundwork;
import dev.kizuna.meridian.wildhouses.world.SettlementRegistry;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.PatrolSpawner;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.BuiltinStructureSets;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 镇落在起伏的地上：屋不变形、不悬空、不埋，门外走得到，人进得去、上得了楼，夜里屋里不刷怪。 */
public final class TownGameTest {
    private static final Logger LOGGER = LoggerFactory.getLogger(TownMod.MOD_ID);
    /** 落镇的地方：离测试场地远远的。 */
    private static final int FAR = 40_000;
    private static final long SEED = 20261222L;
    private static final int SHOWN = 12;

    /** 野外地点让开剧情场地：压着、挨得太近的不许落，隔开了的、已经不放的小件不拦；真布局上每处场地都拦得住。 */
    @GameTest
    public void wildSitesKeepOffStoryGround(GameTestHelper test) {
        var inn = new BoundingBox(0, 60, 0, 30, 80, 30);
        var shrine = new BoundingBox(200, 60, 0, 205, 66, 5);
        var dropped = new BoundingBox(400, 60, 0, 405, 66, 5);
        var layout = Optional.of(new JianghuSites.Layout(
                List.of(new JianghuSites.Site("start", "村子", BlockPos.ZERO, Optional.empty(), false),
                        new JianghuSites.Site("qingjiang", "清江渡", new BlockPos(15, 60, 15), Optional.of(inn), true)),
                List.of(), List.of(new JianghuSites.Wayside("shrine", "shrine", 0, shrine, Rotation.NONE, false),
                        new JianghuSites.Wayside("shrine", "shrine", 0, dropped, Rotation.NONE, true)), List.of()));
        test.assertTrue(TownSites.onStory(layout, new BoundingBox(31, 100, 0, 40, 110, 9)), "紧贴着渡口也放行了");
        test.assertTrue(TownSites.onStory(layout, new BoundingBox(200, 0, 10, 209, 9, 19)), "离土地庙几格也放行了");
        test.assertFalse(TownSites.onStory(layout, new BoundingBox(60, 60, 0, 69, 70, 9)), "隔着三十格还拦");
        test.assertFalse(TownSites.onStory(layout, new BoundingBox(400, 60, 0, 409, 70, 9)), "已经不放的小件还拦");
        test.assertFalse(TownSites.onStory(Optional.empty(), inn), "没有布局时不该拦");
        JianghuSites.snapshot().ifPresent(real -> real.sites().stream().flatMap(site -> site.bounds().stream()).forEach(box ->
                test.assertTrue(WildWorldgen.reserved(test.getLevel().getSeed(), box), "没登记：剧情场地 " + box + " 上还能落野外地点")));
        test.succeed();
    }

    private static TownStructure town(ServerLevel level) {
        return (TownStructure) level.registryAccess().lookupOrThrow(Registries.STRUCTURE).getValue(TownStructure.KIND);
    }

    /** 结构 JSON 里抄的尺寸和模板对得上，功能点脚下踏实、头上有空。 */
    @GameTest
    public void buildingTableMatchesTheTemplates(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        List<String> problems = new ArrayList<>();
        for (TownBuilding building : town(level).buildings()) {
            for (TownBuilding.Model model : building.models()) {
                var template = level.getStructureManager().get(model.template());
                if (template.isEmpty()) {
                    problems.add("没有模板 " + model.template());
                } else if (!template.get().getSize().equals(model.size())) {
                    problems.add(model.template() + " 写的尺寸 " + model.size() + "，模板 " + template.get().getSize());
                }
            }
        }
        test.assertTrue(problems.isEmpty(), String.join("；", problems));
        test.succeed();
    }

    /** 柜台后站掌柜的几座，客人站哪边；没列的朝北。 */
    private static final Map<String, Direction> CUSTOMERS = Map.of("tavern", Direction.WEST, "bookshop", Direction.WEST,
            "tea_a", Direction.WEST, "tea_b", Direction.EAST);

    /** 客人隔着柜台看得见掌柜的脸：掌柜眼睛那一层，左右各一格、往客人那边两格（三格宽），没有半格以上高的东西。 */
    @GameTest
    public void nothingOnTheCounterHidesTheKeeper(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        List<String> hidden = new ArrayList<>();
        int counters = 0;
        for (TownBuilding building : town(level).buildings()) {
            for (TownBuilding.Model model : building.models()) {
                List<BlockPos> keepers = model.anchors().getOrDefault("counter", List.of());
                if (keepers.isEmpty()) {
                    continue;
                }
                counters++;
                String name = model.template().getPath().substring(model.template().getPath().lastIndexOf('/') + 1);
                Direction out = CUSTOMERS.getOrDefault(name, Direction.NORTH);
                BlockPos eyes = keepers.getFirst().above();
                Set<BlockPos> clear = new HashSet<>();
                for (int far = 0; far <= 2; far++) {
                    for (int side = -1; side <= 1; side++) {
                        if (far != 0 || side != 0) {
                            clear.add(eyes.relative(out, far).relative(out.getClockWise(), side));
                        }
                    }
                }
                var template = level.getStructureManager().getOrCreate(model.template());
                var straight = new net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings();
                for (var block : net.minecraft.core.registries.BuiltInRegistries.BLOCK) {
                    // 墙上的按钮贴着墙面，不挡脸。
                    if (block instanceof net.minecraft.world.level.block.ButtonBlock) {
                        continue;
                    }
                    for (var info : template.filterBlocks(BlockPos.ZERO, straight, block)) {
                        if (clear.contains(info.pos())) {
                            var shape = info.state().getShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
                            if (!shape.isEmpty() && shape.max(Direction.Axis.Y) > 0.5) {
                                hidden.add(name + " " + info.pos().toShortString() + " " + block.getDescriptionId());
                            }
                        }
                    }
                }
            }
        }
        test.assertTrue(counters >= 12, "带掌柜站位的只有 " + counters + " 座");
        test.assertTrue(hidden.isEmpty(), "掌柜的脸被挡住：" + String.join("；", hidden));
        test.succeed();
    }

    /** 候选点只由种子定、在说好的远近里；压着江湖据点的让开。 */
    @GameTest
    public void sitesComeFromTheSeedAndYieldToTheStory(GameTestHelper test) {
        TownSites sites = new TownSites();
        List<ChunkPos> spots = sites.candidates(SEED);
        test.assertTrue(spots.equals(sites.candidates(SEED)), "同一种子的候选点不一样");
        test.assertTrue(new HashSet<>(spots).size() == spots.size(), "候选点有重复：" + spots);
        for (ChunkPos spot : spots) {
            double away = Math.hypot(spot.getMiddleBlockX(), spot.getMiddleBlockZ());
            test.assertTrue(away > 1300 && away < 2100, "候选点 " + spot + " 离原点 " + away);
        }
        int rings = 1;
        while (!sites.ring(SEED, rings).isEmpty()) {
            rings++;
        }
        test.assertTrue(rings > 3, "外扩只有 " + (rings - 1) + " 圈");
        TownLayout.Box area = TownSites.area(spots.getFirst());
        BoundingBox inn = new BoundingBox(area.x1() + 5, 60, area.cz(), area.x1() + 45, 90, area.cz() + 40);
        var layout = Optional.of(new JianghuSites.Layout(List.of(new JianghuSites.Site("hui_zhan", "灰栈", inn.getCenter(),
                Optional.of(inn), false)), List.of(), List.of(), List.of()));
        test.assertFalse(TownSites.clearOfStory(area, layout), "据点压着镇外接坡，还说放得下");
        test.assertTrue(TownSites.clearOfStory(TownSites.area(spots.get(6)), layout), "对面那个候选点不该被挡");
        test.assertTrue(TownSites.clearOfStory(area, Optional.empty()), "布局还没定时不该挡");
        test.succeed();
    }

    /** 村庄的候选起点跟前算挨着，四周没有候选点的地方不算。 */
    @GameTest
    public void sitesNextToVillagesAreCrowded(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        var source = level.getChunkSource();
        var villages = (RandomSpreadStructurePlacement) level.registryAccess().lookupOrThrow(Registries.STRUCTURE_SET)
                .getValueOrThrow(BuiltinStructureSets.VILLAGES).placement();
        ChunkPos village = villages.getPotentialStructureChunk(SEED, 500, 500);
        test.assertTrue(TownSites.crowded(SEED, source.getGenerator(), level, source.randomState(), level.registryAccess(),
                new ChunkPos(village.x() + 6, village.z())), "村庄起点 " + village + " 六个区块外，说不挨着");
        boolean clear = false;
        for (int i = 0; i < 40 && !clear; i++) {
            clear = !TownSites.crowded(SEED, source.getGenerator(), level, source.randomState(), level.registryAccess(),
                    new ChunkPos(village.x() + i * 7, village.z() + i * 3));
        }
        test.assertTrue(clear, "走出两百多个区块，处处都说挨着");
        test.succeed();
    }

    /** 掠夺者巡逻队在镇外刷得出来，在镇里刷不出来。 */
    @GameTest
    public void patrolsStayOutOfTown(GameTestHelper test) throws ReflectiveOperationException {
        ServerLevel level = test.getLevel();
        var source = level.getChunkSource();
        TownSites.Choice town = TownSites.choose(level.getSeed(), source.getGenerator(), level, source.randomState(), level.registryAccess())
                .orElseThrow(() -> new AssertionError("测试世界没有镇址"));
        TownSites.save(level);
        var spawn = PatrolSpawner.class.getDeclaredMethod("spawnPatrolMember", ServerLevel.class, BlockPos.class, RandomSource.class, boolean.class);
        spawn.setAccessible(true);
        TownLayout.Box area = TownSites.area(town.chunk());
        for (boolean inside : new boolean[] {false, true}) {
            BlockPos column = new BlockPos(inside ? area.x0() + 2 : area.x0() - 40, 0, area.z0() + 2);
            level.getChunkAt(column);
            BlockPos at = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, column);
            boolean came = (boolean) spawn.invoke(new PatrolSpawner(), level, at, RandomSource.create(1), false);
            level.getEntities(EntityTypes.PILLAGER, new net.minecraft.world.phys.AABB(at).inflate(4), any -> true).forEach(one -> one.discard());
            test.assertTrue(came != inside, inside ? "巡逻队刷进了镇里" : "测试没铺好：镇外 " + at + " 也刷不出巡逻队");
        }
        test.succeed();
    }

    @GameTest(maxTicks = 6000)
    public void townOnASlopeStandsWholeAndWalkable(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        TownStructure town = town(level);
        ChunkPos chunk = new ChunkPos(FAR >> 4, FAR >> 4);
        TownLayout.Box area = TownSites.area(chunk);
        int ring = TownTerrace.RING;
        BlockPos origin = new BlockPos(area.x0(), 0, area.z0());
        load(level, area, true);
        // GameTest 世界是超平坦，先在镇加外圈上堆一面坡。
        int base = level.getChunk(chunk.x(), chunk.z()).getHeight(Heightmap.Types.WORLD_SURFACE, 0, 0);
        for (int x = area.x0() - ring - 8; x <= area.x1() + ring + 8; x++) {
            for (int z = area.z0() - ring - 8; z <= area.z1() + ring + 8; z++) {
                int top = base + slope(x - area.x0(), z - area.z0());
                for (int y = base + 1; y <= top; y++) {
                    level.setBlock(new BlockPos(x, y, z), (y == top ? Blocks.GRASS_BLOCK : y > top - 3 ? Blocks.DIRT : Blocks.STONE)
                            .defaultBlockState(), 2);
                }
            }
        }
        TownTerrace.Heights heights = (x, z) -> new int[] {base + slope(x, z), base + slope(x, z)};
        List<StructurePiece> pieces = town.assemble(level.getStructureManager(), SEED, origin, plan -> TownTerrace.plan(plan, heights),
                level.getMinY());
        StructureStart start = new StructureStart(town, chunk, 0, new PiecesContainer(pieces));
        BoundingBox all = start.getBoundingBox();
        test.assertTrue(all.minX() >> 4 >= chunk.x() - 8 && all.maxX() >> 4 <= chunk.x() + 8 && all.minZ() >> 4 >= chunk.z() - 8
                && all.maxZ() >> 4 <= chunk.z() + 8, "镇加外圈超出了起点 ±8 区块：" + all);
        // 和世界生成一样，一个区块一个区块地落，每回只许写本区块。
        for (int cx = all.minX() >> 4; cx <= all.maxX() >> 4; cx++) {
            for (int cz = all.minZ() >> 4; cz <= all.maxZ() >> 4; cz++) {
                BoundingBox column = new BoundingBox(cx * 16, level.getMinY() + 1, cz * 16, cx * 16 + 15, level.getMaxY(), cz * 16 + 15);
                start.placeInChunk(level, level.structureManager(), level.getChunkSource().getGenerator(), RandomSource.create(SEED),
                        column, new ChunkPos(cx, cz));
            }
        }
        TownTerrace.Ground ground = pieces.stream().filter(TownGround.class::isInstance).map(TownGround.class::cast).findFirst()
                .orElseThrow().ground();
        List<String> problems = new ArrayList<>();
        if (ground.levels().length < 2) {
            problems.add("坡上只分出 " + ground.levels().length + " 级台");
        }
        List<StructurePiece> houses = pieces.stream().filter(WildWorldgen::isHouse).toList();
        for (StructurePiece house : houses) {
            compare(level, house, problems);
            signs(level, town, house, problems);
        }
        lamps(level, pieces, problems);
        monsters(level, town, start, problems);
        // 学邻区块伸过来的大树：削平以后留在半空的泥和垂苔。
        BlockPos litter = new BlockPos(area.cx() + 20, base + 40, area.cz());
        level.setBlock(litter, Blocks.DIRT.defaultBlockState(), 2);
        level.setBlock(litter.below(), Blocks.PALE_HANGING_MOSS.defaultBlockState(), 2 | 16);
        // 外圈坡面上一眼往外淌的泉，和一口围得住水的小池。
        BlockPos spring = level.getHeightmapPos(Heightmap.Types.WORLD_SURFACE, new BlockPos(area.x0() - 6, 0, area.cz() + 30));
        level.setBlock(spring, Blocks.WATER.defaultBlockState(), 3);
        BlockPos pool = level.getHeightmapPos(Heightmap.Types.WORLD_SURFACE, new BlockPos(area.x0() - 6, 0, area.cz() - 30)).below(2);
        level.setBlock(pool.above(), Blocks.AIR.defaultBlockState(), 2);
        level.setBlock(pool, Blocks.WATER.defaultBlockState(), 2);
        BlockPos far = brook(level, area);
        List<Walk> walks = List.of(new Walk("客栈", "inn"), new Walk("镖局", "escort"));
        int[] sweep = new int[1];
        String id = town.describe(pieces).orElseThrow().id();
        LOGGER.info("坡上的镇：{} 座，台面 {}", houses.size(), java.util.Arrays.toString(ground.levels()));
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(WildSettlements.byId(level, id).isPresent(), "镇还没登记"))
                .thenIdle(100)
                .thenWaitUntil(() -> test.assertTrue(SettlementGroundwork.done(level, id), "整地清树没做完"))
                .thenWaitUntil(() -> {
                    sweep[0] = TownSweep.advance(level, WildSettlements.byId(level, id).orElseThrow(), sweep[0]);
                    test.assertTrue(sweep[0] < 0, "零碎没扫完");
                })
                .thenExecute(() -> {
                    if (!level.getBlockState(litter).isAir() || !level.getBlockState(litter.below()).isAir()) {
                        problems.add("半空的泥、垂苔没扫掉");
                    }
                    if (level.getBlockState(spring).is(Blocks.WATER)) {
                        problems.add("坡上的泉眼没堵上");
                    }
                    if (!level.getBlockState(pool).is(Blocks.WATER)) {
                        problems.add("围得住水的小池被填了：" + level.getBlockState(pool));
                    }
                    walks.forEach(walk -> walk.start(level, WildSettlements.byId(level, id).orElseThrow().house(walk.house).orElseThrow()));
                })
                .thenWaitUntil(() -> test.assertTrue(walks.stream().filter(walk -> !walk.over(level)).count() == 0, "人还在走"))
                .thenExecute(() -> {
                    walks.forEach(walk -> walk.report(problems));
                    if (BlockPos.betweenClosedStream(spring.offset(-9, -9, -9), spring.offset(9, 9, 9))
                            .anyMatch(at -> level.getBlockState(at).is(Blocks.WATER))) {
                        problems.add("泉眼堵了，淌出去的水没退干");
                    }
                    if (!level.getFluidState(brookEnd(level, area)).is(FluidTags.WATER)) {
                        problems.add("测试没铺好：远处的泉水没淌到镇边");
                    }
                    EdgeWatch edges = new EdgeWatch();
                    for (int edge = 0; edge < TownSweep.edges(); edge++) {
                        if (!TownSweep.watch(level, WildSettlements.byId(level, id).orElseThrow(), edges, edge, 0)) {
                            problems.add("镇边第 " + edge + " 段没看成");
                        }
                    }
                    if (level.getBlockState(far).is(Blocks.WATER)) {
                        problems.add("镇外 " + BROOK + " 格的泉眼没堵上");
                    }
                })
                .thenIdle(400)
                .thenExecute(() -> {
                    if (level.getFluidState(brookEnd(level, area)).is(FluidTags.WATER)) {
                        problems.add("远处的泉眼堵了，镇边的水没退干");
                    }
                    WildSettlement settlement = WildSettlements.byId(level, id).orElseThrow();
                    if (settlement.gates().size() != 4) {
                        problems.add("城门 " + settlement.gates().size() + " 扇");
                    }
                    for (WildHouse house : settlement.houses()) {
                        anchors(level, house, problems);
                        reach(level, house, problems);
                        dark(level, house, problems);
                    }
                    lawn(level, origin, ground, settlement, problems);
                    walls(level, origin, ground, settlement, problems);
                    LOGGER.info("坡上的镇登记 {} 座：{}", settlement.houses().size(), settlement.houses().stream().map(WildHouse::id).toList());
                    load(level, area, false);
                    problems.forEach(problem -> LOGGER.warn("坡上的镇：{}", problem));
                    if (!problems.isEmpty()) {
                        test.fail(problems.size() + " 处：" + String.join("；", problems.subList(0, Math.min(SHOWN, problems.size()))));
                    }
                })
                .thenSucceed();
    }

    /** 视距低的玩家身边凑不齐整座镇：只载入告示板四周两圈区块，板子照样立得起来；立过一回，被人拆了不再补。 */
    @GameTest(maxTicks = 1200)
    public void boardStandsBeforeWholeTownLoads(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        ChunkPos here = new ChunkPos((FAR + 8_000) >> 4, FAR >> 4);
        // 板子放在镇的西北一角，另一头远在载入的区块外面。
        BlockPos board = new BlockPos(here.getMiddleBlockX(), level.getMaxY() - 20, here.getMiddleBlockZ());
        BoundingBox bounds = new BoundingBox(board.getX() - 8, board.getY() - 4, board.getZ() - 8,
                board.getX() - 9 + TownLayout.SIDE, board.getY() + 12, board.getZ() - 9 + TownLayout.SIDE);
        BoundingBox spot = new BoundingBox(board).inflatedBy(1, 1, 1);
        WildSettlement town = new WildSettlement("town_test/board/" + board.asLong(), TownStructure.KIND, bounds.getCenter(), bounds,
                List.of(new WildHouse("board", spot, board, Direction.SOUTH, false, List.of(new WildHouse.Anchor("board", board)))));
        around(level, here, true);
        SettlementRegistry.of(level).record(town);
        SettlementGroundwork.waitFor(level, town);
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(TownSweep.boards(level, town), "告示板没立起来"))
                .thenExecute(() -> {
                    test.assertTrue(!SettlementGroundwork.done(level, town.id()), "测试前提不成立：整座镇都整完了");
                    String block = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(level.getBlockState(board).getBlock()).toString();
                    test.assertTrue(block.equals("meridian_story:town_board"), "该立告示板的地方是 " + block);
                    level.setBlock(board.above(), Blocks.AIR.defaultBlockState(), 2 | 16);
                    level.setBlock(board, Blocks.AIR.defaultBlockState(), 2 | 16);
                    test.assertTrue(TownSweep.boards(level, town), "立过的又算没立");
                    test.assertTrue(level.getBlockState(board).isAir(), "被拆掉的告示板又补回来了");
                    around(level, here, false);
                })
                .thenSucceed();
    }

    /**
     * 只载入镇西边一小截：淌到镇边的泉照样堵上，源头是一片湖的不动；满了三天、或者看够了回数，再引来的水都不碰。
     */
    @GameTest(maxTicks = 2400)
    public void edgeIsWatchedPieceByPieceAndOnlyForAWhile(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        ChunkPos here = new ChunkPos((FAR + 12_000) >> 4, FAR >> 4);
        int y = level.getMaxY() - 24;
        // 镇的西边沿着载入的这几个区块，别的三边都在外面。
        int west = here.getMiddleBlockX();
        int half = TownLayout.SIDE / 2;
        BlockPos center = new BlockPos(west + 1 + half, y, here.getMiddleBlockZ());
        BoundingBox bounds = new BoundingBox(center.getX() - half, y - 4, center.getZ() - half, center.getX() + half - 1, y + 12, center.getZ() + half - 1);
        WildSettlement town = new WildSettlement("town_test/edge/" + center.asLong(), TownStructure.KIND, center, bounds, List.of());
        around(level, here, true);
        for (int x = here.x() - 2; x <= here.x() + 2; x++) {
            for (int z = here.z() - 2; z <= here.z() + 2; z++) {
                level.getChunk(x, z);
            }
        }
        int springZ = center.getZ() + 6;
        int lakeZ = center.getZ() - 26;
        int row = TownSweep.edges() / 4;
        int springEdge = 2 * row + (springZ - center.getZ() + half) / 16;
        int lakeEdge = 2 * row + (lakeZ - center.getZ() + half) / 16;
        BlockPos spring = trough(level, west, y, springZ, 1);
        BlockPos lake = trough(level, west, y, lakeZ, LAKE_LENGTH);
        BlockPos springEnd = new BlockPos(west, y + 1, springZ);
        BlockPos lakeEnd = new BlockPos(west, y + 1, lakeZ);
        long start = 1_000_000;
        EdgeWatch edges = new EdgeWatch();
        EdgeWatch spent = new EdgeWatch();
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(level.getFluidState(springEnd).is(FluidTags.WATER)
                        && level.getFluidState(lakeEnd).is(FluidTags.WATER), "水还没淌到镇边"))
                .thenExecute(() -> {
                    int seen = 0;
                    for (int edge = 0; edge < TownSweep.edges(); edge++) {
                        seen += TownSweep.watch(level, town, edges, edge, start) ? 1 : 0;
                    }
                    // 强制载入的区块外面还会带起两圈，看得到的比载入的五个区块多几段；不到一整边就行。
                    test.assertTrue(seen > 0 && seen < row, "测试前提不成立：该只看得到西边一小截，看了 " + seen + " 段");
                    test.assertFalse(level.getFluidState(spring).isSource(), "只载入了一截镇边，淌进来的泉没堵上");
                    test.assertTrue(level.getFluidState(lake).isSource(), "把湖水填了");
                })
                .thenWaitUntil(() -> test.assertFalse(level.getFluidState(springEnd).is(FluidTags.WATER), "泉眼堵了，镇边的水没退干"))
                // 玩家后来在同一处引水。
                .thenExecute(() -> level.setBlock(spring, Blocks.WATER.defaultBlockState(), 3))
                .thenWaitUntil(() -> test.assertTrue(level.getFluidState(springEnd).is(FluidTags.WATER), "引来的水还没淌到镇边"))
                .thenExecute(() -> {
                    test.assertFalse(TownSweep.watch(level, town, edges, springEdge, start + EdgeWatch.LASTS), "满三天了还在看");
                    test.assertTrue(level.getFluidState(spring).isSource(), "满三天以后引来的水被堵了");
                    // 湖那一段：回数看完就算，不必等满三天。
                    for (int look = 0; look < EdgeWatch.LOOKS; look++) {
                        test.assertTrue(TownSweep.watch(level, town, spent, lakeEdge, start + look), "第 " + (look + 1) + " 回没看成");
                    }
                    test.assertFalse(TownSweep.watch(level, town, spent, lakeEdge, start + EdgeWatch.LOOKS), "回数用完了还在看");
                    test.assertTrue(level.getFluidState(lake).isSource(), "把湖水填了");
                    around(level, here, false);
                })
                .thenSucceed();
    }

    /** 早先版本里已经扫完的镇，存档里没有镇边这本账：当作看完了，不回头去堵玩家引的水；没扫完的照常看。看过几回存得住。 */
    @GameTest
    public void townsSweptByOlderVersionsAreLeftAlone(GameTestHelper test) {
        for (boolean swept : new boolean[] {true, false}) {
            var old = new com.google.gson.JsonObject();
            old.addProperty("swept", swept);
            TownSites sites = TownSites.CODEC.parse(com.mojang.serialization.JsonOps.INSTANCE, old).getOrThrow();
            for (int round = 0; round < 2; round++) {
                for (int edge = 0; edge < TownSweep.edges(); edge++) {
                    test.assertTrue(sites.edges().open(edge, 0) != swept, (swept ? "扫完的旧镇又要看第 " : "没扫完的旧镇不看第 ") + edge + " 段");
                }
                // 存一遍再读回来，还是一样。
                var saved = TownSites.CODEC.encodeStart(com.mojang.serialization.JsonOps.INSTANCE, sites).getOrThrow();
                sites = TownSites.CODEC.parse(com.mojang.serialization.JsonOps.INSTANCE, saved).getOrThrow();
            }
        }
        test.succeed();
    }

    /** 湖：石槽尽头连着几格水源。 */
    private static final int LAKE_LENGTH = 6;

    /** 半空里一条石槽，从西边一路低下来，到镇边外一格为止，槽头放 sources 格水源；返回最靠镇的那格水源。 */
    private static BlockPos trough(ServerLevel level, int west, int y, int z, int sources) {
        int length = 12;
        for (int d = -1; d <= length + sources; d++) {
            // 每五格低一格；水源那几格是平的。
            int floor = y + Math.clamp(d, 0, length) / 5;
            for (int side = -1; side <= 1; side++) {
                BlockPos at = new BlockPos(west - d, floor, z + side);
                level.setBlock(at, Blocks.STONE.defaultBlockState(), 2);
                boolean wall = side != 0 || d == -1 || d == length + sources;
                for (int up = 1; up <= 2; up++) {
                    level.setBlock(at.above(up), (wall ? Blocks.STONE : Blocks.AIR).defaultBlockState(), 2);
                }
            }
        }
        BlockPos head = new BlockPos(west - length, y + 1 + length / 5, z);
        for (int i = 0; i < sources; i++) {
            level.setBlock(head.west(i), Blocks.WATER.defaultBlockState(), 3);
        }
        return head;
    }

    /** 这个区块和四周两圈：清本区块和四周一圈的树，还要再外头一圈载入着。 */
    private static void around(ServerLevel level, ChunkPos here, boolean on) {
        for (int x = here.x() - 2; x <= here.x() + 2; x++) {
            for (int z = here.z() - 2; z <= here.z() + 2; z++) {
                level.setChunkForced(x, z, on);
            }
        }
    }

    /** 镇和外圈的区块全程载着：寻路、整地只看载入的区块。 */
    private static void load(ServerLevel level, TownLayout.Box area, boolean on) {
        int wide = TownTerrace.RING + 16;
        for (int cx = area.x0() - wide >> 4; cx <= area.x1() + wide >> 4; cx++) {
            for (int cz = area.z0() - wide >> 4; cz <= area.z1() + wide >> 4; cz++) {
                level.setChunkForced(cx, cz, on);
                if (on) {
                    level.getChunk(cx, cz);
                }
            }
        }
    }

    /** 一个村民从街上真走进屋、到头一张床边（光寻路通不算，门框、台阶会卡身子）。 */
    static final class Walk {
        private static final int LIMIT = 1600;
        private final String label;
        private final String house;
        private final StringBuilder trail = new StringBuilder();
        private Villager walker;
        private BlockPos bed;
        private int ticks;
        private boolean arrived;

        Walk(String label, String house) {
            this.label = label;
            this.house = house;
        }

        void start(ServerLevel level, WildHouse house) {
            bed = house.anchors("bed").getFirst();
            walker = walker(level, street(level, house));
            walker.getBrain().removeAllBehaviors();
            level.addFreshEntity(walker);
        }

        String house() {
            return house;
        }

        boolean over(ServerLevel level) {
            if (arrived || ticks > LIMIT) {
                return true;
            }
            ticks++;
            var navigation = walker.getNavigation();
            if (navigation.isDone()) {
                navigation.moveTo(navigation.createPath(bed, 1), 0.6);
            }
            for (BlockPos near : BlockPos.betweenClosed(walker.blockPosition().offset(-1, 0, -1), walker.blockPosition().offset(1, 0, 1))) {
                BlockState state = level.getBlockState(near);
                if (state.getBlock() instanceof DoorBlock door && !door.isOpen(state)) {
                    door.setOpen(null, level, state, near.immutable(), true);
                }
            }
            if (ticks % 100 == 0) {
                var path = navigation.getPath();
                trail.append("｜").append(ticks).append(' ').append(walker.position()).append(path == null ? " 没路" : " 路 " + path.getNextNodeIndex()
                        + "/" + path.getNodeCount() + (path.isDone() ? "" : " 下一格 " + path.getNextNodePos().toShortString()) + " 末 "
                        + path.getEndNode() + " 到得了 " + path.canReach());
            }
            arrived = walker.blockPosition().distManhattan(bed) <= 2;
            return arrived || ticks > LIMIT;
        }

        void report(List<String> problems) {
            LOGGER.info("村民进{}：{} 刻，{}{}", label, ticks, arrived ? "到了" : "没到", trail);
            if (!arrived) {
                problems.add(label + "村民走不到床 " + bed.toShortString() + "，停在 " + walker.position() + trail.substring(Math.max(0, trail.length() - 300)));
            }
            walker.discard();
        }
    }

    /** 每盏灯落全了，柱脚踩着实地。 */
    private static void lamps(ServerLevel level, List<StructurePiece> pieces, List<String> problems) {
        int all = 0;
        for (StructurePiece piece : pieces) {
            if (!(piece instanceof TownLamp lamp)) {
                continue;
            }
            all++;
            BoundingBox box = lamp.getBoundingBox();
            boolean lit = BlockPos.betweenClosedStream(box).anyMatch(at -> level.getBlockState(at).getLightEmission() > 0);
            BlockPos post = StructureTemplate.transform(foot(lamp), Mirror.NONE, lamp.getRotation(), BlockPos.ZERO).offset(lamp.templatePosition());
            if (!lit || !level.getBlockState(post).isSolid() || !level.getBlockState(post.below()).isSolid()) {
                problems.add(lamp.name() + " 在 " + post.toShortString() + (lit ? " 柱脚悬空" : " 没有亮着的灯"));
            }
        }
        LOGGER.info("坡上的镇：灯 {} 盏", all);
        if (all == 0) {
            problems.add("一盏灯都没有");
        }
    }

    /** 灯柱落地那一格（模板坐标）：地面层里唯一有方块的一格。 */
    private static BlockPos foot(TownLamp lamp) {
        for (var element : lamp.template().save(new CompoundTag()).getListOrEmpty("blocks")) {
            var pos = element.asCompound().orElseThrow().getListOrEmpty("pos");
            if (pos.getIntOr(1, 0) == 0) {
                return new BlockPos(pos.getIntOr(0, 0), 0, pos.getIntOr(2, 0));
            }
        }
        throw new AssertionError(lamp.name() + " 的模板没有落地的方块");
    }

    /** 镇里（街上、屋顶、地底下）不自然刷敌对的怪，镇外照刷。 */
    private static void monsters(ServerLevel level, TownStructure town, StructureStart start, List<String> problems) {
        ChunkPos chunk = start.getChunkPos();
        level.getChunk(chunk.x(), chunk.z()).setStartForStructure(town, start);
        BoundingBox all = start.getBoundingBox();
        BlockPos middle = all.getCenter();
        BlockPos outside = new BlockPos(all.maxX() + 3, middle.getY(), middle.getZ());
        for (BlockPos at : List.of(middle, new BlockPos(all.minX() + TownTerrace.RING, all.maxY(), all.minZ() + TownTerrace.RING), middle.atY(all.minY() + 2), outside)) {
            level.getChunk(at).addReferenceForStructure(town, chunk.pack());
            // 挑一个本来就刷怪的群系问，不看测试世界自己是什么群系。
            var table = level.getChunkSource().getGenerator().getMobsAt(level.registryAccess().lookupOrThrow(Registries.BIOME)
                    .getOrThrow(Biomes.PLAINS), level.structureManager(), MobCategory.MONSTER, at);
            if (table.isEmpty() == at.equals(outside)) {
                problems.add(at.toShortString() + (at.equals(outside) ? " 在镇外，却不刷怪了" : " 在镇里，还会刷怪"));
            }
        }
    }

    /** 镇的脾性写进存档再读出来一样；缺项的不认。 */
    @GameTest
    public void townTraitsSurviveTheSave(GameTestHelper test) {
        var saved = TownTraits.CODEC.encodeStart(net.minecraft.nbt.NbtOps.INSTANCE, TownTraits.FIRST).getOrThrow();
        test.assertTrue(TownTraits.CODEC.parse(net.minecraft.nbt.NbtOps.INSTANCE, saved).getOrThrow().equals(TownTraits.FIRST), "存取不一样：" + saved);
        CompoundTag missing = ((CompoundTag) saved).copy();
        missing.remove("layout");
        test.assertTrue(TownTraits.CODEC.parse(net.minecraft.nbt.NbtOps.INSTANCE, missing).isError(), "没写排布版本也认了");
        test.succeed();
    }

    /** 远处那眼泉离镇边几格：比扫尾堵泉眼的那一圈远。 */
    private static final int BROOK = 38;
    private static final int BROOK_Z = 62;

    /** 镇西外架一条石槽，从远处一路低下来到镇边，槽头放一眼泉；返回泉眼。 */
    private static BlockPos brook(ServerLevel level, TownLayout.Box area) {
        int z = area.cz() + BROOK_Z;
        int end = brookEnd(level, area).getY() - 1;
        for (int d = 1; d <= BROOK + 1; d++) {
            int floor = end + 1 + d / 5;
            for (int side = -1; side <= 1; side++) {
                BlockPos at = new BlockPos(area.x0() - d, floor, z + side);
                level.setBlock(at, Blocks.STONE.defaultBlockState(), 2);
                boolean wall = side != 0 || d == BROOK + 1;
                for (int up = 1; up <= 2; up++) {
                    level.setBlock(at.above(up), (wall ? Blocks.STONE : Blocks.AIR).defaultBlockState(), 2);
                }
            }
        }
        BlockPos spring = new BlockPos(area.x0() - BROOK, end + 2 + BROOK / 5, z);
        level.setBlock(spring, Blocks.WATER.defaultBlockState(), 3);
        return spring;
    }

    /** 石槽在镇边外一格的那头：最上面那格。 */
    private static BlockPos brookEnd(ServerLevel level, TownLayout.Box area) {
        int x = area.x0() - 1;
        int z = area.cz() + BROOK_Z;
        return new BlockPos(x, level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1, z);
    }

    /** 台与台之间的坎，露在外头的那面都砌了石头，不留土坎。 */
    private static void walls(ServerLevel level, BlockPos origin, TownTerrace.Ground ground, WildSettlement town, List<String> problems) {
        int all = 0;
        int bare = 0;
        BlockPos first = null;
        for (int x = 0; x < ground.side(); x++) {
            for (int z = 0; z < ground.side(); z++) {
                for (int y = ground.foot(x, z); y < ground.at(x, z) - 1; y++) {
                    BlockPos at = new BlockPos(origin.getX() + x, y + 1, origin.getZ() + z);
                    if (town.houses().stream().anyMatch(house -> house.bounds().isInside(at))) {
                        continue;
                    }
                    all++;
                    BlockState state = level.getBlockState(at);
                    if (!state.isSolid() || state.is(BlockTags.DIRT) || state.is(Blocks.STONE)) {
                        first = bare++ == 0 ? at : first;
                    }
                }
            }
        }
        LOGGER.info("坡上的镇：挡墙 {} 格，没砌的 {}", all, bare);
        if (all == 0 || bare > 0) {
            problems.add("挡墙该砌 " + all + " 格，没砌 " + bare + " 格，头一格 " + first);
        }
    }

    /** 镇里除了屋自带的，地面不该有草皮（灯脚边垫高的也算）。 */
    private static void lawn(ServerLevel level, BlockPos origin, TownTerrace.Ground ground, WildSettlement town, List<String> problems) {
        int grass = 0;
        BlockPos first = null;
        for (int x = 0; x < ground.side(); x++) {
            for (int z = 0; z < ground.side(); z++) {
                BlockPos floor = new BlockPos(origin.getX() + x, ground.at(x, z), origin.getZ() + z);
                BlockPos at = level.getBlockState(floor).is(Blocks.GRASS_BLOCK) ? floor : floor.above();
                if (level.getBlockState(at).is(Blocks.GRASS_BLOCK) && town.houses().stream().noneMatch(house -> house.bounds().isInside(at))) {
                    first = grass++ == 0 ? at : first;
                }
            }
        }
        if (grass > 0) {
            problems.add("镇里还有草皮 " + grass + " 格，头一格 " + first.toShortString());
        }
    }

    /** 往东抬 14 格，南北再起伏 ±3。 */
    private static int slope(int x, int z) {
        int east = Math.clamp(x, 0, TownLayout.SIDE);
        return 6 + east * 14 / TownLayout.SIDE + (int) Math.round(3 * Math.sin(z / 31.0));
    }

    /** 世界里的屋和模板（转过向的）逐格一样，屋基下面不空。 */
    private static void compare(ServerLevel level, StructurePiece piece, List<String> problems) {
        String name = WildWorldgen.houseOf(piece).orElseThrow();
        Rotation rotation = WildWorldgen.rotationOf(piece);
        CompoundTag tag = level.getStructureManager().get(net.minecraft.resources.Identifier.parse(name.substring(name.indexOf('=') + 1)))
                .orElseThrow().save(new CompoundTag());
        HolderGetter<Block> blocks = level.registryAccess().lookupOrThrow(Registries.BLOCK);
        List<BlockState> palette = new ArrayList<>();
        tag.getListOrEmpty("palette").forEach(entry -> palette.add(NbtUtils.readBlockState(blocks, entry.asCompound().orElseThrow()).rotate(rotation)));
        int wrong = 0;
        int hollow = 0;
        String first = "";
        for (var element : tag.getListOrEmpty("blocks")) {
            CompoundTag block = element.asCompound().orElseThrow();
            var pos = block.getListOrEmpty("pos");
            BlockPos local = new BlockPos(pos.getIntOr(0, 0), pos.getIntOr(1, 0), pos.getIntOr(2, 0));
            BlockPos at = WildWorldgen.toWorld(piece, local);
            BlockState want = palette.get(block.getIntOr("state", 0));
            BlockState have = level.getBlockState(at);
            want = joined(want, have, at, piece.getBoundingBox());
            // 测试世界里落屋时还没算光，庄稼当场掉；世界生成里有没有掉由客户端那条数。
            // 床跨在两个区块上时，后落的区块整地会惊动先落的那半截（活世界才有的邻格更新），同样留给客户端数。
            // 模板里空着的格子会摆上摆件。
            if (!want.equals(have) && !(want.isAir() && (have.isAir() || prop(have))) && !(want.getBlock() instanceof net.minecraft.world.level.block.CropBlock)
                    && !splitBed(want, at)) {
                if (wrong++ == 0) {
                    first = local.toShortString() + " 该是 " + want + "，是 " + have;
                }
            }
            if (local.getY() == 0 && !have.isAir() && !level.getBlockState(at.below()).isSolid()) {
                hollow++;
            }
        }
        if (wrong > 0 || hollow > 0) {
            problems.add(name + " 和模板不同 " + wrong + " 格（" + first + "），屋基下悬空 " + hollow + " 格");
        }
    }

    /** 店招、牌坊上写的是建筑表里的字，不是模板里的底字。 */
    private static void signs(ServerLevel level, TownStructure town, StructurePiece house, List<String> problems) {
        String name = WildWorldgen.houseOf(house).orElseThrow();
        for (TownBuilding.Sign sign : town.modelOf(name).orElseThrow().signs()) {
            BlockPos at = WildWorldgen.toWorld(house, sign.at());
            if (!(level.getBlockEntity(at) instanceof net.minecraft.world.level.block.entity.SignBlockEntity board)) {
                problems.add(name + " 的牌子 " + at.toShortString() + " 不在");
                continue;
            }
            for (int i = 0; i < sign.lines().size(); i++) {
                String have = board.getFrontText().getMessage(i, false).getString();
                if (!have.equals(sign.lines().get(i))) {
                    problems.add(name + " 的牌子第 " + (i + 1) + " 行是「" + have + "」，该写「" + sign.lines().get(i) + "」");
                }
            }
        }
    }

    /** 篱笆、墙朝占地外头的那几面，跟着外头的东西连（街灯的石座挨着院篱笆），不算和模板不同。 */
    static BlockState joined(BlockState want, BlockState have, BlockPos at, net.minecraft.world.level.levelgen.structure.BoundingBox box) {
        if (!want.is(have.getBlock())) {
            return want;
        }
        for (net.minecraft.core.Direction way : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            var side = net.minecraft.world.level.block.PipeBlock.PROPERTY_BY_DIRECTION.get(way);
            if (!box.isInside(at.relative(way)) && want.hasProperty(side)) {
                want = want.setValue(side, have.getValue(side));
            }
        }
        return want;
    }

    /** 另外摆的家什，占的是模板里的空格；椅凳这些不是同一种方块类，按出处认。 */
    static boolean prop(BlockState state) {
        return net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace().equals("meridian_decor");
    }

    /** 这半截床的另一半在隔壁区块。 */
    static boolean splitBed(BlockState state, BlockPos at) {
        if (!(state.getBlock() instanceof BedBlock)) {
            return false;
        }
        BlockPos other = at.relative(BedBlock.getConnectedDirection(state));
        return at.getX() >> 4 != other.getX() >> 4 || at.getZ() >> 4 != other.getZ() >> 4;
    }

    private static boolean open(ServerLevel level, BlockPos at) {
        BlockState state = level.getBlockState(at);
        return state.getCollisionShape(level, at).isEmpty() || state.getBlock() instanceof DoorBlock || state.is(BlockTags.WOOL_CARPETS);
    }

    /** 功能点站得住人；正门那一格外头真有门板。 */
    static void anchors(ServerLevel level, WildHouse house, List<String> problems) {
        if (house.door() && BlockPos.betweenClosedStream(house.entrance().offset(-1, 0, -1), house.entrance().offset(1, 0, 1))
                .noneMatch(at -> level.getBlockState(at).is(BlockTags.WOODEN_DOORS))) {
            problems.add(house.id() + " 正门 " + house.entrance() + " 旁边没有木门");
        }
        for (WildHouse.Anchor anchor : house.anchors()) {
            if (anchor.name().equals("bed")) {
                // 落镇时被惊掉的跨区块半截床不算（见 compare），至少另一半要在。
                if (BlockPos.betweenClosedStream(anchor.pos().offset(-1, 0, -1), anchor.pos().offset(1, 0, 1))
                        .noneMatch(at -> level.getBlockState(at).is(BlockTags.BEDS))) {
                    problems.add(house.id() + " 的床 " + anchor.pos() + " 是 " + level.getBlockState(anchor.pos()));
                }
            } else if (!anchor.name().equals("plaque") && !anchor.name().equals("board") && (!seat(level, anchor) && !open(level, anchor.pos()) || !open(level, anchor.pos().above()))) {
                problems.add(house.id() + " 的 " + anchor.name() + " " + anchor.pos() + " 站不下人：" + level.getBlockState(anchor.pos()));
            }
        }
    }

    /** 客人坐的那一格可以就是凳子（楼梯、半砖）。 */
    private static boolean seat(ServerLevel level, WildHouse.Anchor anchor) {
        BlockState state = level.getBlockState(anchor.pos());
        return anchor.name().equals("seat") && (state.is(BlockTags.STAIRS) || state.is(BlockTags.SLABS));
    }

    /** 正门外街巷上的那一格。 */
    private static BlockPos street(ServerLevel level, WildHouse house) {
        BoundingBox box = house.bounds();
        BlockPos street = switch (house.facing()) {
            case NORTH -> new BlockPos(house.entrance().getX(), 0, box.minZ() - TownLayout.FRONT - 1);
            case SOUTH -> new BlockPos(house.entrance().getX(), 0, box.maxZ() + TownLayout.FRONT + 1);
            case WEST -> new BlockPos(box.minX() - TownLayout.FRONT - 1, 0, house.entrance().getZ());
            default -> new BlockPos(box.maxX() + TownLayout.FRONT + 1, 0, house.entrance().getZ());
        };
        return level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, street);
    }

    /** 一个会开门、寻路放宽到整座宅院的村民，还没进世界。从街上到客栈二楼另一头要走一百来步。 */
    private static Villager walker(ServerLevel level, BlockPos at) {
        Villager walker = EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND);
        walker.snapTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0, 0);
        walker.setOnGround(true);
        walker.getNavigation().setCanOpenDoors(true);
        walker.getNavigation().setMaxVisitedNodesMultiplier(20);
        walker.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.FOLLOW_RANGE).setBaseValue(192);
        walker.getNavigation().updatePathfinderMaxVisitedNodes();
        return walker;
    }

    /** 床、凳子身边两格内（同一层）脚下踏实、站得下人的格子。 */
    private static Set<BlockPos> beside(ServerLevel level, BlockPos at) {
        Set<BlockPos> spots = new HashSet<>();
        for (BlockPos near : BlockPos.betweenClosed(at.offset(-2, 0, -2), at.offset(2, 0, 2))) {
            if (near.distManhattan(at) <= 2 && open(level, near) && open(level, near.above())
                    && level.getBlockState(near.below()).isFaceSturdy(level, near.below(), Direction.UP)) {
                spots.add(near.immutable());
            }
        }
        return spots;
    }

    /** 会开门的人从街上走得到正门里、每个功能点、每张床边。 */
    static void reach(ServerLevel level, WildHouse house, List<String> problems) {
        BlockPos street = street(level, house);
        Villager walker = walker(level, street);
        List<WildHouse.Anchor> goals = new ArrayList<>(house.anchors());
        // 告示板、拴马桩、水井、茶摊不是屋，没有门可进；正中是桩子，走不上去。
        if (List.of("board", "tether", "well", "teastall").stream().noneMatch(house.id()::startsWith)) {
            goals.add(new WildHouse.Anchor("door", house.entrance()));
        }
        for (WildHouse.Anchor goal : goals) {
            // 床、凳子、告示板是实心的，走到身边两格内任一站得住的格子就算到。
            boolean solid = goal.name().equals("bed") || goal.name().equals("board") || goal.name().equals("seat") && seat(level, goal);
            if (goal.name().equals("plaque")) {
                continue;
            }
            var path = solid ? walker.getNavigation().createPath(beside(level, goal.pos()), 0)
                    : walker.getNavigation().createPath(goal.pos(), 0);
            if (path == null || !path.canReach()) {
                problems.add(house.id() + " 从街上 " + street.toShortString() + " 走不到 " + goal.name() + " " + goal.pos().toShortString()
                        + (path == null ? "" : "，走到 " + path.getEndNode()));
            }
        }
        walker.discard();
    }

    /** 露天，或在檐下：平着走出两格以内就见天，中间没有墙和门。 */
    private static boolean outside(ServerLevel level, BoundingBox box, BlockPos at) {
        if (level.canSeeSky(at)) {
            return true;
        }
        // 占地最外一圈在墙外，挨着的坡土会挡住平看的天。
        if (at.getX() == box.minX() || at.getX() == box.maxX() || at.getZ() == box.minZ() || at.getZ() == box.maxZ()) {
            return true;
        }
        for (Direction way : Direction.Plane.HORIZONTAL) {
            for (int step = 1; step <= 2; step++) {
                BlockPos next = at.relative(way, step);
                if (!level.getBlockState(next).getCollisionShape(level, next).isEmpty()) {
                    break;
                }
                if (level.canSeeSky(next)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 屋里、院里能刷怪的格子（方块光为 0、站得住怪）。 */
    private static void dark(ServerLevel level, WildHouse house, List<String> problems) {
        Map<Integer, Integer> perFloor = new TreeMap<>();
        int open = 0;
        BlockPos first = null;
        BoundingBox box = house.bounds();
        for (BlockPos at : BlockPos.betweenClosed(box.minX(), box.minY() + 1, box.minZ(), box.maxX(), box.maxY(), box.maxZ())) {
            BlockPos below = at.below();
            if (level.getBrightness(LightLayer.BLOCK, at) == 0 && level.getBlockState(below).isValidSpawn(level, below, EntityTypes.ZOMBIE)
                    && level.getBlockState(at).getCollisionShape(level, at).isEmpty() && level.getFluidState(at).isEmpty()
                    && level.getBlockState(at.above()).getCollisionShape(level, at.above()).isEmpty()) {
                // 露天的院角、屋脊和屋后檐下跟街上一样归街灯管，只记数；四面围着、头上有顶的才算屋子的毛病。
                if (outside(level, box, at)) {
                    open++;
                    continue;
                }
                perFloor.merge(at.getY() - box.minY(), 1, Integer::sum);
                first = first == null ? at.immutable() : first;
            }
        }
        LOGGER.info("夜里露天暗格 {}：{}", house.id(), open);
        if (!perFloor.isEmpty()) {
            problems.add(house.id() + " 夜里会刷怪的格子（离地几格=几处）" + perFloor + "，头一处 " + first.toShortString());
        }
    }
}
