package dev.kizuna.meridian.town.world;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.kizuna.meridian.town.TownMod;
import dev.kizuna.meridian.town.layout.TownLayout;
import dev.kizuna.meridian.town.layout.TownTerrace;
import dev.kizuna.meridian.wildhouses.api.SettlementSource;
import dev.kizuna.meridian.wildhouses.api.WildHouse;
import dev.kizuna.meridian.wildhouses.api.WildSettlement;
import dev.kizuna.meridian.wildhouses.api.WildWorldgen;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;

/**
 * 江湖小镇：每个世界一座（{@link TownSites}），布局走 {@link TownLayout}，场地走 {@link TownTerrace}，屋用 Wild-Houses 的屋件落，
 * 落地后登记成聚落：每间屋带正门和功能点，镇带四扇城门。
 */
public final class TownStructure extends Structure implements SettlementSource {
    public static final Identifier KIND = TownMod.id("town");
    public static final ResourceKey<StructureSet> SET = ResourceKey.create(Registries.STRUCTURE_SET, KIND);
    public static final MapCodec<TownStructure> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            settingsCodec(instance),
            TownBuilding.CODEC.listOf(1, 64).fieldOf("buildings").forGetter(town -> town.buildings)
    ).apply(instance, TownStructure::new));
    /** 屋件名里，屋名和模板名之间的分隔。 */
    private static final String SPLIT = "=";

    private static final Set<TownLayout.Place> LAMPS = EnumSet.of(TownLayout.Place.LAMP, TownLayout.Place.BACK_LAMP, TownLayout.Place.WALL_LAMP);

    private final List<TownBuilding> buildings;

    public TownStructure(StructureSettings settings, List<TownBuilding> buildings) {
        super(settings);
        this.buildings = List.copyOf(buildings);
    }

    public List<TownBuilding> buildings() {
        return buildings;
    }

    @Override
    protected Optional<GenerationStub> findGenerationPoint(GenerationContext context) {
        ChunkPos here = context.chunkPos();
        ChunkGenerator generator = context.chunkGenerator();
        Optional<TownSites.Choice> choice = TownSites.choose(context.seed(), generator, context.heightAccessor(), context.randomState(),
                context.registryAccess());
        if (choice.isEmpty() || !choice.get().chunk().equals(here)) {
            return Optional.empty();
        }
        TownLayout.Box area = TownSites.area(here);
        BlockPos origin = new BlockPos(area.x0(), 0, area.z0());
        BlockPos center = new BlockPos(here.getMiddleBlockX(), choice.get().ground(), here.getMiddleBlockZ());
        return Optional.of(new GenerationStub(center, builder -> {
            TownTerrace.Heights heights = heights(generator, context.heightAccessor(), context.randomState(), origin);
            assemble(context.structureTemplateManager(), layoutSeed(context.seed(), here), origin,
                    plan -> TownTerrace.plan(plan, heights), context.heightAccessor().getMinY()).forEach(builder::addPiece);
        }));
    }

    static long layoutSeed(long worldSeed, ChunkPos chunk) {
        return worldSeed * 31 + chunk.pack();
    }

    /** 原版地形（没生成区块也能问）：相对 origin 的 (x, z) 处 {地表含水面, 水底}。 */
    static TownTerrace.Heights heights(ChunkGenerator generator, LevelHeightAccessor accessor, RandomState random, BlockPos origin) {
        return (x, z) -> new int[] {
                generator.getFirstOccupiedHeight(origin.getX() + x, origin.getZ() + z, Heightmap.Types.WORLD_SURFACE_WG, accessor, random),
                generator.getFirstOccupiedHeight(origin.getX() + x, origin.getZ() + z, Heightmap.Types.OCEAN_FLOOR_WG, accessor, random)};
    }

    public TownLayout.Plan layout(long seed) {
        return TownLayout.plan(seed, buildings.stream().map(TownBuilding::kind).toList());
    }

    /**
     * 整座镇的结构块：整地块（先落）、占地标记、每块地一间屋（垫在它那级台面上）。工作线程上可调。
     * origin 是镇西北角（y 不看），floorY 是世界最低一格。
     */
    public List<StructurePiece> assemble(StructureTemplateManager templates, long seed, BlockPos origin,
                                         Function<TownLayout.Plan, TownTerrace.Ground> terrace, int floorY) {
        TownLayout.Plan plan = layout(seed);
        TownTerrace.Ground ground = terrace.apply(plan);
        List<StructurePiece> houses = new ArrayList<>();
        List<Integer> doors = new ArrayList<>();
        for (TownLayout.Lot lot : plan.lots()) {
            TownBuilding.Model model = model(lot.kind().id(), lot.variant().id()).orElseThrow();
            Direction front = Direction.valueOf(lot.front().name());
            Rotation rotation = turn(model.front(), front);
            TownLayout.Box box = lot.box();
            BlockPos at = corner(model.size(), rotation).offset(origin.getX() + box.x0(), ground.lotLevel(box), origin.getZ() + box.z0());
            StructurePiece piece = WildWorldgen.housePiece(templates, model.template(), lot.name() + SPLIT + model.template(), at, rotation);
            houses.add(piece);
            model.door().ifPresent(door -> {
                // 正门正对着的、占地外头一格：石级从这里往街巷铺。
                BlockPos world = WildWorldgen.toWorld(piece, door).offset(-origin.getX(), 0, -origin.getZ());
                int x = front.getStepX() == 0 ? world.getX() : front.getStepX() < 0 ? box.x0() - 1 : box.x1() + 1;
                int z = front.getStepZ() == 0 ? world.getZ() : front.getStepZ() < 0 ? box.z0() - 1 : box.z1() + 1;
                doors.addAll(List.of(x, z, front.getStepX(), front.getStepZ()));
            });
        }
        int[] steps = doors.stream().mapToInt(Integer::intValue).toArray();
        List<TownLayout.Nook> nooks = new ArrayList<>(present(TownLayout.nooks(plan, steps, ground::at)));
        nooks.addAll(present(TownLayout.yards(plan, steps, nooks, ground::at)));
        List<int[]> lit = building(TownLayout.Place.LAMP).isPresent() ? new ArrayList<>(TownLayout.lamps(plan, steps, nooks)) : new ArrayList<>();
        building(TownLayout.Place.LAMP).ifPresent(lamps -> lamps(templates, lamps, lit, origin, ground, houses));
        List<TownLayout.Nook> walls = present(TownLayout.wallLamps(plan, steps, nooks, lit, ground::at));
        walls.forEach(nook -> lit.add(new int[] {nook.box().cx(), nook.box().cz()}));
        building(TownLayout.Place.BACK_LAMP).ifPresent(lamps ->
                lamps(templates, lamps, TownLayout.backLamps(plan, steps, nooks, lit, ground::at), origin, ground, houses));
        Map<TownLayout.Place, Integer> counts = new EnumMap<>(TownLayout.Place.class);
        Stream.concat(nooks.stream(), walls.stream()).forEach(nook -> houses.add(piece(templates, building(nook.place()).orElseThrow(),
                counts.merge(nook.place(), 1, Integer::sum) - 1, Direction.valueOf(nook.front().name()), origin.atY(ground.at(nook.box().x0(), nook.box().z0())), nook.box().x0(), nook.box().z0())));
        List<StructurePiece> pieces = new ArrayList<>();
        pieces.add(new TownGround(origin, ground, steps, fronts(plan, ground), floorY));
        pieces.add(new TownMark(origin.atY(ground.center()), ground.min(), ground.max()));
        pieces.addAll(houses);
        return pieces;
    }

    /** 临大街的铺子和大宅院，门前到大街那一片。 */
    private static List<TownLayout.Box> fronts(TownLayout.Plan plan, TownTerrace.Ground ground) {
        List<TownLayout.Box> fronts = new ArrayList<>();
        for (TownLayout.Lot lot : plan.lots()) {
            if (lot.kind().place() != TownLayout.Place.CORNER && lot.kind().place() != TownLayout.Place.STREET) {
                continue;
            }
            TownLayout.Box box = lot.box();
            boolean north = lot.front() == TownLayout.Facing.NORTH;
            TownLayout.Box front = north ? new TownLayout.Box(box.x0(), box.z0() - TownLayout.FRONT, box.x1(), box.z0() - 1)
                    : new TownLayout.Box(box.x0(), box.z1() + 1, box.x1(), box.z1() + TownLayout.FRONT);
            if (ground.street(box.cx(), north ? front.z0() - 1 : front.z1() + 1)) {
                fronts.add(front);
            }
        }
        return fronts;
    }

    private static void lamps(StructureTemplateManager templates, TownBuilding lamps, List<int[]> spots, BlockPos origin,
                              TownTerrace.Ground ground, List<StructurePiece> out) {
        for (int i = 0; i < spots.size(); i++) {
            int[] post = spots.get(i);
            Direction front = lamps.models().get(i % lamps.models().size()).front();
            // 柱子在占的那片正中，站在自己脚下那格地面上，不跟着边角的街沿抬高。
            out.add(piece(templates, lamps, i, front, origin.atY(ground.at(post[0], post[1])),
                    post[0] - TownLayout.LAMP / 2, post[1] - TownLayout.LAMP / 2));
        }
    }

    /** 街边小件：几个样子轮着用，占的那片从 (x, z) 起，地面层在 origin 的 y。同类第二处起名字带编号。 */
    private static StructurePiece piece(StructureTemplateManager templates, TownBuilding building, int index, Direction front,
                                        BlockPos origin, int x, int z) {
        TownBuilding.Model model = building.models().get(index % building.models().size());
        Rotation rotation = turn(model.front(), front);
        BlockPos at = corner(model.size(), rotation).offset(origin.getX() + x, origin.getY(), origin.getZ() + z);
        String name = index == 0 ? building.id() : building.id() + "#" + (index + 1);
        if (LAMPS.contains(building.place())) {
            return new TownLamp(templates, model.template(), name, at, rotation);
        }
        return WildWorldgen.housePiece(templates, model.template(), name + SPLIT + model.template(), at, rotation);
    }

    /** 建筑表里有模板的那些。 */
    private List<TownLayout.Nook> present(List<TownLayout.Nook> nooks) {
        return nooks.stream().filter(nook -> building(nook.place()).isPresent()).toList();
    }

    private Optional<TownBuilding> building(TownLayout.Place place) {
        return buildings.stream().filter(building -> building.place() == place).findFirst();
    }

    private Optional<TownBuilding.Model> model(String kind, String template) {
        return buildings.stream().filter(building -> building.id().equals(kind)).findFirst().flatMap(building -> building.model(template));
    }

    /** 把模板里朝 from 的那面转到朝 to。 */
    static Rotation turn(Direction from, Direction to) {
        for (Rotation rotation : Rotation.values()) {
            if (rotation.rotate(from) == to) {
                return rotation;
            }
        }
        throw new IllegalArgumentException(from + " 转不到 " + to);
    }

    /** 模板绕原点转以后，要让它占的那片从 (0, 0) 起，原点该放在哪。 */
    static BlockPos corner(Vec3i size, Rotation rotation) {
        return switch (rotation) {
            case NONE -> BlockPos.ZERO;
            case CLOCKWISE_90 -> new BlockPos(size.getZ() - 1, 0, 0);
            case CLOCKWISE_180 -> new BlockPos(size.getX() - 1, 0, size.getZ() - 1);
            case COUNTERCLOCKWISE_90 -> new BlockPos(0, 0, size.getX() - 1);
        };
    }

    @Override
    public Optional<WildSettlement> describe(List<StructurePiece> pieces) {
        Optional<TownMark> mark = pieces.stream().filter(TownMark.class::isInstance).map(TownMark.class::cast).findFirst();
        Optional<TownTerrace.Ground> ground = pieces.stream().filter(TownGround.class::isInstance).map(TownGround.class::cast)
                .map(TownGround::ground).findFirst();
        if (mark.isEmpty() || ground.isEmpty()) {
            return Optional.empty();
        }
        BlockPos origin = mark.get().origin();
        List<WildHouse> houses = new ArrayList<>();
        for (StructurePiece piece : pieces) {
            WildWorldgen.houseOf(piece).flatMap(name -> house(piece, name)).ifPresent(houses::add);
        }
        int side = TownLayout.SIDE;
        int mid = side / 2;
        // 城门站人的那一格：门外平台（和门内大街的头一样高）上面一格。
        List<BlockPos> gates = new ArrayList<>();
        int[][] spots = {{-TownLayout.GATE_OUT - 1, mid}, {side + TownLayout.GATE_OUT, mid}, {mid, -TownLayout.GATE_OUT - 1},
                {mid, side + TownLayout.GATE_OUT}};
        for (int[] spot : spots) {
            gates.add(new BlockPos(origin.getX() + spot[0], ground.get().at(spot[0], spot[1]) + 1, origin.getZ() + spot[1]));
        }
        BlockPos center = origin.offset(mid, 0, mid);
        BoundingBox box = mark.get().getBoundingBox();
        BoundingBox bounds = new BoundingBox(box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY() + 12, box.maxZ());
        return Optional.of(new WildSettlement(WildSettlement.idOf(KIND, center), KIND, center, bounds, houses, gates));
    }

    /** 屋子块的名字（类别、第几座、模板）对应建筑表里哪个样子。 */
    public Optional<TownBuilding.Model> modelOf(String name) {
        int split = name.indexOf(SPLIT);
        if (split < 0) {
            return Optional.empty();
        }
        String id = name.substring(0, split);
        int copy = id.indexOf('#');
        return model(copy < 0 ? id : id.substring(0, copy), name.substring(split + 1));
    }

    /** 一间屋的登记：正门、朝向、功能点换成世界坐标。街灯这类没有功能点的不登记。 */
    private Optional<WildHouse> house(StructurePiece piece, String name) {
        Optional<TownBuilding.Model> found = modelOf(name);
        if (found.isEmpty() || found.get().anchors().isEmpty()) {
            return Optional.empty();
        }
        String id = name.substring(0, name.indexOf(SPLIT));
        TownBuilding.Model model = found.get();
        Direction facing = WildWorldgen.rotationOf(piece).rotate(model.front());
        List<WildHouse.Anchor> anchors = new ArrayList<>();
        model.anchors().entrySet().stream().sorted(Map.Entry.comparingByKey())
                .filter(entry -> !entry.getKey().equals(TownBuilding.DOOR))
                .forEach(entry -> entry.getValue().forEach(at ->
                        anchors.add(new WildHouse.Anchor(entry.getKey(), WildWorldgen.toWorld(piece, at)))));
        BlockPos entrance = model.door().map(at -> WildWorldgen.toWorld(piece, at)).orElseGet(() -> anchors.getFirst().pos());
        return Optional.of(new WildHouse(id, piece.getBoundingBox(), entrance, facing, model.door().isPresent(), anchors));
    }

    @Override
    public void afterPlace(WorldGenLevel level, StructureManager structureManager, ChunkGenerator generator, RandomSource random,
                           BoundingBox chunkBB, ChunkPos chunkPos, PiecesContainer pieces) {
        WildWorldgen.recordPlaced(level, this, pieces.pieces());
        for (StructurePiece piece : pieces.pieces()) {
            if (!piece.getBoundingBox().intersects(chunkBB)) {
                continue;
            }
            Optional<TownBuilding.Model> model = WildWorldgen.houseOf(piece).flatMap(this::modelOf);
            model.ifPresent(one -> WildWorldgen.placeProps(level, chunkBB, piece, one.props()));
            for (TownBuilding.Sign sign : model.map(TownBuilding.Model::signs).orElse(List.of())) {
                BlockPos at = WildWorldgen.toWorld(piece, sign.at());
                if (chunkBB.isInside(at)) {
                    TownSigns.write(level, at, sign.lines());
                }
            }
        }
    }

    @Override
    public StructureType<?> type() {
        return TownMod.TOWN;
    }
}
