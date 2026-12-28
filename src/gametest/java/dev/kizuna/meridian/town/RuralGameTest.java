package dev.kizuna.meridian.town;

import dev.kizuna.meridian.roads.plan.Rect;
import dev.kizuna.meridian.roads.world.Forecast;
import dev.kizuna.meridian.roads.world.PlannedRoadForTest;
import dev.kizuna.meridian.town.layout.RuralLayout;
import dev.kizuna.meridian.town.world.FieldPiece;
import dev.kizuna.meridian.town.world.RuralStructure;
import dev.kizuna.meridian.town.world.TownBuilding;
import dev.kizuna.meridian.wildhouses.api.WildHouse;
import dev.kizuna.meridian.wildhouses.api.WildSettlement;
import dev.kizuna.meridian.wildhouses.api.WildSettlements;
import dev.kizuna.meridian.wildhouses.api.WildWorldgen;
import dev.kizuna.meridian.wildhouses.layout.HamletLayout;
import dev.kizuna.meridian.wildhouses.world.SettlementGroundwork;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 庄子落在河边的缓坡上：屋不变形、不悬空，临水的真踩着岸、桩接到河底，田浇得到水，每家每户走得进去。 */
public final class RuralGameTest {
    private static final Logger LOGGER = LoggerFactory.getLogger(TownMod.MOD_ID);
    /** 和镇的几处测试场地各隔几千格。 */
    private static final int FAR_X = 40_000;
    private static final int FAR_Z = 60_000;
    private static final int HALF = 96;
    /** 河的北岸、南岸离庄心多远；河多深。 */
    private static final int BANK = 34;
    private static final int OTHER = 62;
    private static final int DEPTH = 4;
    private static final int SHOWN = 12;
    /** 测试服不等墙钟，一刻很快（8000 刻只有十几秒），后台推算的用例刻数给到够大，真正的时限按墙钟算。 */
    private static final int PLAN_TICKS = 100_000_000;
    private static final long PLAN_WALL_NANOS = 20L * 60 * 1_000_000_000L;

    static RuralStructure rural(ServerLevel level) {
        return (RuralStructure) level.registryAccess().lookupOrThrow(Registries.STRUCTURE).getValueOrThrow(
                net.minecraft.resources.ResourceKey.create(Registries.STRUCTURE, RuralStructure.KIND));
    }

    /**
     * 庄子让着柴家村：种子 20261203 在没有庄子的版本里长得出的几座村，添了庄子还在原处。{@code hamlet@2567,2560}
     * 旁边就有庄子的候选点。
     */
    @GameTest(maxTicks = PLAN_TICKS)
    public void hamletsDoNotPushOldVillagesAway(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        long seed = 20261203L;
        long started = System.nanoTime();
        var job = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            var sources = overworld(level, seed);
            List<String> missing = new ArrayList<>();
            for (ChunkPos village : List.of(new ChunkPos(2561, 2537), new ChunkPos(2567, 2560), new ChunkPos(2568, 2679))) {
                String id = "hamlet@" + village.x() + "," + village.z();
                if (Forecast.region(sources, Forecast.regionOf(village.getMinBlockX()), Forecast.regionOf(village.getMinBlockZ())).stream()
                        .noneMatch(settlement -> settlement.id().equals(id))) {
                    missing.add(id);
                }
            }
            return missing;
        });
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(job.isDone() || System.nanoTime() - started > PLAN_WALL_NANOS, "还在推算"))
                .thenExecute(() -> {
                    if (!job.isDone()) {
                        test.fail("三座老村子 20 分钟墙钟没推算完");
                    }
                    List<String> missing = job.join();
                    if (!missing.isEmpty()) {
                        test.fail("被庄子挤没了：" + missing);
                    }
                    LOGGER.info("老村子还在原处，推算用了 {} s", (System.nanoTime() - started) / 1_000_000_000L);
                })
                .thenSucceed();
    }

    /** 种子 seed 的主世界，只用来推算，不生成区块。 */
    private static Forecast.Sources overworld(ServerLevel level, long seed) {
        var registries = level.registryAccess();
        var biomes = MultiNoiseBiomeSource.createFromPreset(registries.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                .getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD));
        var generator = new NoiseBasedChunkGenerator(biomes,
                registries.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD));
        var random = RandomState.create(registries, NoiseGeneratorSettings.OVERWORLD, seed);
        return new Forecast.Sources(registries, generator, random,
                generator.createState(registries.lookupOrThrow(Registries.STRUCTURE_SET), random, seed),
                level.getStructureManager(), level, seed);
    }

    /**
     * 庄子让着已经定线的路：先推算出一处庄子，再在它正中记下一条没铺的官道，重推一遍那处没有了，同一块区域别的庄子一处不变。
     */
    @GameTest(maxTicks = PLAN_TICKS)
    public void hamletsKeepOffPlannedRoads(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        long started = System.nanoTime();
        var sources = overworld(level, level.getSeed());
        var set = level.registryAccess().lookupOrThrow(Registries.STRUCTURE_SET).getOrThrow(RuralStructure.SET);
        // 离各处测试场地都远；头一块有庄子的区域就用它。
        var first = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            for (int region = 40; region < 52; region++) {
                List<Rect> found = PlannedRoadForTest.sites(sources, region, region, set);
                if (!found.isEmpty()) {
                    return java.util.Map.entry(region, found);
                }
            }
            return null;
        });
        var again = new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<List<Rect>>>();
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(first.isDone() || System.nanoTime() - started > PLAN_WALL_NANOS, "还在找庄子"))
                .thenExecute(() -> {
                    if (!first.isDone() || first.join() == null) {
                        test.fail(first.isDone() ? "十二块区域里一座庄子也没有" : "20 分钟墙钟没找到庄子");
                    }
                    int region = first.join().getKey();
                    Rect hamlet = first.join().getValue().getFirst();
                    PlannedRoadForTest.adopt("test:through-hamlet", hamlet.minX() - 40, hamlet.maxX() + 40, hamlet.centerZ());
                    again.set(java.util.concurrent.CompletableFuture.supplyAsync(() -> PlannedRoadForTest.sites(sources, region, region, set)));
                })
                .thenWaitUntil(() -> test.assertTrue(again.get().isDone() || System.nanoTime() - started > PLAN_WALL_NANOS, "还在重推"))
                .thenExecute(() -> {
                    if (!again.get().isDone()) {
                        test.fail("20 分钟墙钟没重推完");
                    }
                    List<Rect> before = first.join().getValue();
                    List<Rect> want = before.subList(1, before.size());
                    if (!again.get().join().equals(want)) {
                        test.fail("记下官道前 " + before + "，之后该剩 " + want + "，实际 " + again.get().join());
                    }
                    LOGGER.info("庄子让路：{} 处里让掉 1 处，用了 {} s", before.size(), (System.nanoTime() - started) / 1_000_000_000L);
                })
                .thenSucceed();
    }

    /** 结构 JSON 里抄的尺寸和模板对得上，每个样子都找得到进门的地方；临水的六座都带着水的范围。 */
    @GameTest
    public void ruralTableMatchesTheTemplates(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        List<String> problems = new ArrayList<>();
        int models = 0;
        int wet = 0;
        for (TownBuilding building : rural(level).buildings()) {
            for (TownBuilding.Model model : building.models()) {
                models++;
                wet += model.water().isPresent() ? 1 : 0;
                var template = level.getStructureManager().get(model.template());
                if (template.isEmpty()) {
                    problems.add("没有模板 " + model.template());
                } else if (!template.get().getSize().equals(model.size())) {
                    problems.add(model.template() + " 写的尺寸 " + model.size() + "，模板 " + template.get().getSize());
                }
                if (model.props().isEmpty()) {
                    problems.add(model.template() + " 一件摆件都没有");
                }
            }
        }
        test.assertTrue(problems.isEmpty(), String.join("；", problems));
        test.assertTrue(models == 30 && wet == 6, "房型 " + models + " 座，临水 " + wet + " 座");
        test.succeed();
    }

    /** 测试地形：庄心往北慢慢高上去，南边一条河，水面和河岸平齐。 */
    private record Riverside(int base) implements HamletLayout.Terrain {
        @Override
        public int surface(int x, int z) {
            return water(x, z) ? base : base + Math.clamp((FAR_Z - 10 - z) / 14, 0, 4);
        }

        @Override
        public boolean water(int x, int z) {
            return z - FAR_Z >= BANK && z - FAR_Z <= OTHER;
        }
    }

    @GameTest(maxTicks = 8000)
    public void hamletByTheRiverStandsWholeAndLivable(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        RuralStructure rural = rural(level);
        load(level, true);
        int base = level.getHeight(Heightmap.Types.WORLD_SURFACE, FAR_X, FAR_Z) - 1 + DEPTH + 2;
        Riverside land = new Riverside(base);
        for (int x = FAR_X - HALF; x <= FAR_X + HALF; x++) {
            for (int z = FAR_Z - HALF; z <= FAR_Z + HALF; z++) {
                int top = land.surface(x, z);
                boolean wet = land.water(x, z);
                for (int y = base - DEPTH - 2; y <= top; y++) {
                    BlockState soil = wet && y > base - DEPTH ? Blocks.WATER.defaultBlockState()
                            : (y == top ? Blocks.GRASS_BLOCK : Blocks.DIRT).defaultBlockState();
                    level.setBlock(new BlockPos(x, y, z), soil, 2);
                }
            }
        }
        RuralLayout.Plan plan = null;
        for (long seed = 1; plan == null || plan.lots().stream().noneMatch(lot -> lot.kind().id().equals("water_home"))
                || plan.lots().stream().noneMatch(lot -> lot.kind().id().equals("boat_shed")); seed++) {
            test.assertTrue(seed < 40, "四十个种子都摆不出带船棚和临水人家的庄子");
            plan = rural.plan(land, RandomSource.create(seed), FAR_X, FAR_Z).orElse(null);
        }
        List<StructurePiece> pieces = rural.assemble(level.getStructureManager(), plan, land);
        ChunkPos chunk = ChunkPos.containing(new BlockPos(FAR_X, 0, FAR_Z));
        StructureStart start = new StructureStart(rural, chunk, 0, new PiecesContainer(pieces));
        BoundingBox all = start.getBoundingBox();
        // 和世界生成一样，一个区块一个区块地落，每回只许写本区块。
        for (int cx = all.minX() >> 4; cx <= all.maxX() >> 4; cx++) {
            for (int cz = all.minZ() >> 4; cz <= all.maxZ() >> 4; cz++) {
                start.placeInChunk(level, level.structureManager(), level.getChunkSource().getGenerator(), RandomSource.create(1),
                        new BoundingBox(cx * 16, level.getMinY() + 1, cz * 16, cx * 16 + 15, level.getMaxY(), cz * 16 + 15), new ChunkPos(cx, cz));
            }
        }
        List<String> problems = new ArrayList<>();
        for (StructurePiece piece : pieces) {
            if (WildWorldgen.isHouse(piece)) {
                compare(level, rural, piece, problems);
            } else if (piece instanceof FieldPiece) {
                field(level, piece.getBoundingBox(), problems);
            }
        }
        if (pieces.stream().filter(FieldPiece.class::isInstance).count() < 3) {
            problems.add("田太少");
        }
        String id = rural.describe(pieces).orElseThrow().id();
        LOGGER.info("河边的庄子：{}", plan.lots().stream().map(lot -> lot.name() + "=" + lot.house().shape().id()).toList());
        List<TownGameTest.Walk> walks = List.of(new TownGameTest.Walk("农家院", "farm"), new TownGameTest.Walk("临水人家", "water_home"));
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(WildSettlements.byId(level, id).isPresent(), "庄子还没登记"))
                .thenWaitUntil(() -> test.assertTrue(SettlementGroundwork.done(level, id), "整地清树没做完"))
                .thenExecute(() -> {
                    WildSettlement settlement = WildSettlements.byId(level, id).orElseThrow();
                    for (WildHouse house : settlement.houses()) {
                        if (!house.id().startsWith("field")) {
                            TownGameTest.anchors(level, house, problems);
                            TownGameTest.reach(level, house, problems);
                        } else {
                            // 整地在田外头削平垫高以后，沟里的水不许淌出来。
                            field(level, house.bounds(), problems);
                        }
                    }
                    walks.forEach(walk -> walk.start(level, settlement.house(walk.house()).orElseThrow()));
                })
                .thenWaitUntil(() -> test.assertTrue(walks.stream().allMatch(walk -> walk.over(level)), "人还在走"))
                .thenExecute(() -> {
                    walks.forEach(walk -> walk.report(problems));
                    load(level, false);
                    problems.forEach(problem -> LOGGER.warn("河边的庄子：{}", problem));
                    if (!problems.isEmpty()) {
                        test.fail(problems.size() + " 处：" + String.join("；", problems.subList(0, Math.min(SHOWN, problems.size()))));
                    }
                })
                .thenSucceed();
    }

    /** 模板里有的方块一格不少；地面层脚下踏实；临水的那片河水还在、桩子一路接到河底。 */
    private static void compare(ServerLevel level, RuralStructure rural, StructurePiece piece, List<String> problems) {
        String name = WildWorldgen.houseOf(piece).orElseThrow();
        TownBuilding.Model model = rural.modelOf(name).orElseThrow();
        CompoundTag tag = level.getStructureManager().get(model.template()).orElseThrow().save(new CompoundTag());
        HolderGetter<Block> blocks = level.registryAccess().lookupOrThrow(Registries.BLOCK);
        List<BlockState> palette = new ArrayList<>();
        tag.getListOrEmpty("palette").forEach(entry -> palette.add(NbtUtils.readBlockState(blocks, entry.asCompound().orElseThrow())
                .rotate(WildWorldgen.rotationOf(piece))));
        BoundingBox wet = model.water().map(water -> BoundingBox.fromCorners(WildWorldgen.toWorld(piece, water.from()), WildWorldgen.toWorld(piece, water.to())))
                .orElse(null);
        int wrong = 0;
        int hollow = 0;
        String first = "";
        for (var element : tag.getListOrEmpty("blocks")) {
            CompoundTag block = element.asCompound().orElseThrow();
            var pos = block.getListOrEmpty("pos");
            BlockPos local = new BlockPos(pos.getIntOr(0, 0), pos.getIntOr(1, 0), pos.getIntOr(2, 0));
            BlockPos at = WildWorldgen.toWorld(piece, local);
            BlockState have = level.getBlockState(at);
            BlockState want = TownGameTest.joined(palette.get(block.getIntOr("state", 0)), have, at, piece.getBoundingBox());
            // 模板里空着的格子会摆上摆件，不比。
            if (!want.isAir() && !want.equals(have) && !(want.getBlock() instanceof CropBlock) && !TownGameTest.splitBed(want, at) && wrong++ == 0) {
                first = local.toShortString() + " 该是 " + want + "，是 " + have;
            }
            if (local.getY() == 0 && !have.isAir() && (wet == null || !wet.isInside(at)) && !level.getBlockState(at.below()).isSolid()) {
                hollow++;
            }
        }
        if (wrong > 0 || hollow > 0) {
            problems.add(name + " 和模板不同 " + wrong + " 格（" + first + "），屋基下悬空 " + hollow + " 格");
        }
        model.water().ifPresent(water -> {
            // 岸线头两排是水是陆都算合用的岸，再往外的才该整排是水；桩子占掉的不算。
            List<BlockPos> dry = BlockPos.betweenClosedStream(water.from().offset(0, -1, 2), water.to().offset(0, -1, 0))
                    .filter(at -> !water.piles().contains(at.above())).map(at -> WildWorldgen.toWorld(piece, at))
                    .filter(at -> !level.getFluidState(at).is(FluidTags.WATER)).toList();
            if (!dry.isEmpty()) {
                problems.add(name + " 屋下该是河水的有 " + dry.size() + " 格不是，头一处 " + dry.getFirst().toShortString() + " " + level.getBlockState(dry.getFirst()));
            }
            for (BlockPos pile : water.piles()) {
                BlockPos.MutableBlockPos down = WildWorldgen.toWorld(piece, pile).mutable();
                BlockState wood = level.getBlockState(down);
                while (level.getBlockState(down).equals(wood)) {
                    down.move(0, -1, 0);
                }
                if (level.getFluidState(down).is(FluidTags.WATER) || level.getBlockState(down).isAir()) {
                    problems.add(name + " 的桩 " + pile.toShortString() + " 悬在 " + down.toShortString());
                }
            }
        });
    }

    /** 一块田：垄都是湿的耕地，水沟满着，沟水没有淌到田外。 */
    private static void field(ServerLevel level, BoundingBox box, List<String> problems) {
        int soil = 0;
        int ditch = 0;
        int spilt = 0;
        for (int x = box.minX() - 1; x <= box.maxX() + 1; x++) {
            for (int z = box.minZ() - 1; z <= box.maxZ() + 1; z++) {
                BlockPos at = new BlockPos(x, box.minY(), z);
                boolean inside = box.isInside(at);
                soil += level.getBlockState(at).is(Blocks.FARMLAND) ? 1 : 0;
                ditch += inside && level.getFluidState(at).isSource() ? 1 : 0;
                spilt += (inside ? !level.getFluidState(at.above()).isEmpty() : !level.getFluidState(at).isEmpty()) ? 1 : 0;
            }
        }
        int length = Math.max(box.getXSpan(), box.getZSpan()) - 2;
        if (ditch != length || soil != 8 * length || spilt > 0) {
            problems.add("田 " + box + " 耕地 " + soil + " 格（该 " + 8 * length + "）、水沟 " + ditch + " 格（该 " + length + "）、淌出去 " + spilt + " 格");
        }
    }

    private static void load(ServerLevel level, boolean on) {
        for (int cx = FAR_X - HALF - 48 >> 4; cx <= FAR_X + HALF + 48 >> 4; cx++) {
            for (int cz = FAR_Z - HALF - 48 >> 4; cz <= FAR_Z + HALF + 48 >> 4; cz++) {
                level.setChunkForced(cx, cz, on);
                if (on) {
                    level.getChunk(cx, cz);
                }
            }
        }
    }
}
