package dev.kizuna.meridian.town.world;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.kizuna.meridian.roads.api.RoadLines;
import dev.kizuna.meridian.town.TownMod;
import dev.kizuna.meridian.town.layout.RuralLayout;
import dev.kizuna.meridian.wildhouses.api.SettlementSource;
import dev.kizuna.meridian.wildhouses.api.WildHouse;
import dev.kizuna.meridian.wildhouses.api.WildSettlement;
import dev.kizuna.meridian.wildhouses.api.WildWorldgen;
import dev.kizuna.meridian.wildhouses.layout.HamletLayout;
import dev.kizuna.meridian.wildhouses.world.PathPiece;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;

/**
 * 乡下的庄子：打谷场、农家院、佃户屋、牲口棚、田和田头棚，挨着水的还有埠头和临水人家。布局走 {@link RuralLayout}，
 * 每间屋各垫各的地基，落地后和柴家村一样由野外房屋清树、整门前。房型表和镇同一个写法（{@link TownBuilding}）。
 */
public final class RuralStructure extends Structure implements SettlementSource {
    public static final Identifier KIND = TownMod.id("rural_hamlet");
    public static final ResourceKey<StructureSet> SET = ResourceKey.create(Registries.STRUCTURE_SET, KIND);
    private static final Codec<RuralLayout.Settings> LAYOUT = RecordCodecBuilder.create(instance -> instance.group(
            Codec.intRange(24, 64).fieldOf("radius").forGetter(RuralLayout.Settings::radius),
            Codec.intRange(3, 16).fieldOf("gap").forGetter(RuralLayout.Settings::gap),
            Codec.intRange(0, 8).fieldOf("max_slope").forGetter(RuralLayout.Settings::maxSlope),
            Codec.intRange(1, 256).fieldOf("attempts").forGetter(RuralLayout.Settings::attempts),
            Codec.intRange(1, 32).fieldOf("min_houses").forGetter(RuralLayout.Settings::minHouses),
            Codec.intRange(0, 32).fieldOf("min_fields").forGetter(RuralLayout.Settings::minFields),
            Codec.intRange(0, 32).fieldOf("max_fields").forGetter(RuralLayout.Settings::maxFields)
    ).apply(instance, RuralLayout.Settings::new));
    public static final MapCodec<RuralStructure> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            settingsCodec(instance),
            LAYOUT.fieldOf("layout").forGetter(rural -> rural.layout),
            Codec.intRange(0, 16).fieldOf("clearance_chunks").forGetter(rural -> rural.clearance),
            Codec.intRange(0, 32).fieldOf("village_clearance_chunks").forGetter(rural -> rural.villageClearance),
            TownBuilding.CODEC.listOf(1, 64).fieldOf("buildings").forGetter(rural -> rural.buildings)
    ).apply(instance, RuralStructure::new));
    /** 屋件名里，屋名和模板名之间的分隔。 */
    private static final String SPLIT = "=";

    private final RuralLayout.Settings layout;
    private final int clearance;
    private final int villageClearance;
    private final List<TownBuilding> buildings;
    private final List<RuralLayout.Kind> kinds;

    public RuralStructure(StructureSettings settings, RuralLayout.Settings layout, int clearance, int villageClearance, List<TownBuilding> buildings) {
        super(settings);
        this.layout = layout;
        this.clearance = clearance;
        this.villageClearance = villageClearance;
        this.buildings = List.copyOf(buildings);
        this.kinds = this.buildings.stream().map(RuralStructure::kind).toList();
    }

    public List<TownBuilding> buildings() {
        return buildings;
    }

    private static RuralLayout.Kind kind(TownBuilding building) {
        return new RuralLayout.Kind(building.id(), building.place(), building.min(), building.max(), building.models().stream().map(model -> {
            BlockPos entrance = entrance(model);
            return new RuralLayout.House(new HamletLayout.Candidate(model.template().toString(), model.size().getX(), model.size().getZ(),
                    entrance.getX(), entrance.getZ(), HamletLayout.Side.valueOf(model.front().name())), model.weight(), model.water().isPresent());
        }).toList());
    }

    /** 进门那一格；棚子、场院没有门，用第一个站人的点。 */
    private static BlockPos entrance(TownBuilding.Model model) {
        return model.door().or(() -> model.anchors().getOrDefault("walk", List.of()).stream().findFirst())
                .orElseThrow(() -> new IllegalStateException(model.template() + " 没有门也没有站人的点"));
    }

    @Override
    protected Optional<GenerationStub> findGenerationPoint(GenerationContext context) {
        if (!WildWorldgen.biomeAtCenter(context) || !WildWorldgen.clearOfNeighbours(context, this, clearance, villageClearance)) {
            return Optional.empty();
        }
        HamletLayout.Terrain terrain = WildWorldgen.terrain(context);
        ChunkPos chunk = context.chunkPos();
        HamletLayout.Cell seat = RuralLayout.seat(terrain, chunk.getMiddleBlockX(), chunk.getMiddleBlockZ());
        Optional<RuralLayout.Plan> plan = plan(terrain, context.random(), seat.x(), seat.z());
        if (plan.isEmpty()) {
            return Optional.empty();
        }
        List<StructurePiece> pieces = assemble(context.structureTemplateManager(), plan.get(), terrain);
        BoundingBox bounds = StructurePiece.createBoundingBox(pieces.stream());
        // 老存档的路早按没有庄子定了线，压上去路会断在庄子里：让给路。没定线的地方反过来，路绕开庄子。
        if (WildWorldgen.reserved(context.seed(), bounds) || RoadLines.planned(context.seed(), bounds)) {
            return Optional.empty();
        }
        BlockPos center = new BlockPos(seat.x(), terrain.surface(seat.x(), seat.z()), seat.z());
        return WildWorldgen.keepOffOldGround(context, this, Optional.of(new GenerationStub(center, builder -> pieces.forEach(builder::addPiece))));
    }

    /** 以 (centerX, centerZ) 为庄心排一座；地不合适为空。 */
    public Optional<RuralLayout.Plan> plan(HamletLayout.Terrain terrain, RandomSource random, int centerX, int centerZ) {
        return RuralLayout.plan(kinds, layout, terrain, (house, footprint) -> {
            TownBuilding.Model model = model(house.shape().id()).orElseThrow();
            return model.water().isEmpty() ? OptionalInt.empty()
                    : WildWorldgen.bankLevel(terrain, footprint, Rotation.values()[footprint.quarters()], model.size(), model.water().get());
        }, random::nextInt, centerX, centerZ);
    }

    /** 整座庄子的结构块：屋、田，最后是土路。世界生成线程上可调。 */
    public List<StructurePiece> assemble(StructureTemplateManager templates, RuralLayout.Plan plan, HamletLayout.Terrain terrain) {
        List<StructurePiece> pieces = new ArrayList<>();
        for (RuralLayout.Lot lot : plan.lots()) {
            HamletLayout.Placement at = lot.at();
            TownBuilding.Model model = model(lot.house().shape().id()).orElseThrow();
            BlockPos origin = new BlockPos(at.originX(), at.baseY(), at.originZ());
            Rotation rotation = Rotation.values()[at.quarters()];
            String name = lot.name() + SPLIT + model.template();
            pieces.add(model.water().map(water -> WildWorldgen.shorePiece(templates, model.template(), name, origin, rotation, water))
                    .orElseGet(() -> WildWorldgen.housePiece(templates, model.template(), name, origin, rotation)));
        }
        plan.fields().forEach(field -> pieces.add(new FieldPiece(field)));
        BlockPos center = new BlockPos(plan.centerX(), terrain.surface(plan.centerX(), plan.centerZ()), plan.centerZ());
        int low = plan.path().stream().mapToInt(cell -> terrain.surface(cell.x(), cell.z())).min().orElse(center.getY());
        int high = plan.path().stream().mapToInt(cell -> terrain.surface(cell.x(), cell.z())).max().orElse(center.getY());
        // 土路最后铺：落地时读的是屋子放下以后的地表。
        pieces.add(WildWorldgen.pathPiece(center, plan.path(), low, high));
        return pieces;
    }

    private Optional<TownBuilding.Model> model(String template) {
        return buildings.stream().flatMap(building -> building.model(template).stream()).findFirst();
    }

    /** 屋件名（第几间、哪个模板）对应房型表里哪个样子。 */
    public Optional<TownBuilding.Model> modelOf(String name) {
        int split = name.indexOf(SPLIT);
        return split < 0 ? Optional.empty() : model(name.substring(split + 1));
    }

    @Override
    public Optional<WildSettlement> describe(List<StructurePiece> pieces) {
        BlockPos center = null;
        List<WildHouse> houses = new ArrayList<>();
        int fields = 0;
        for (StructurePiece piece : pieces) {
            if (piece instanceof PathPiece path) {
                center = path.center();
            } else if (piece instanceof FieldPiece field) {
                // 田也登记：野外房屋照着它清四周的树、接平边上，种田的人也找得到。
                fields++;
                houses.add(new WildHouse(fields == 1 ? "field" : "field#" + fields, field.getBoundingBox(), field.entrance(),
                        field.alongX() ? Direction.NORTH : Direction.WEST, false, List.of(new WildHouse.Anchor("work", field.entrance()))));
            } else {
                WildWorldgen.houseOf(piece).flatMap(name -> house(piece, name)).ifPresent(houses::add);
            }
        }
        if (center == null || houses.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new WildSettlement(WildSettlement.idOf(KIND, center), KIND, center, StructurePiece.createBoundingBox(pieces.stream()), houses));
    }

    private Optional<WildHouse> house(StructurePiece piece, String name) {
        return modelOf(name).map(model -> {
            List<WildHouse.Anchor> anchors = new ArrayList<>();
            model.anchors().entrySet().stream().sorted(Map.Entry.comparingByKey())
                    .filter(entry -> !entry.getKey().equals(TownBuilding.DOOR))
                    .forEach(entry -> entry.getValue().forEach(at -> anchors.add(new WildHouse.Anchor(entry.getKey(), WildWorldgen.toWorld(piece, at)))));
            return new WildHouse(name.substring(0, name.indexOf(SPLIT)), piece.getBoundingBox(), WildWorldgen.toWorld(piece, entrance(model)),
                    WildWorldgen.rotationOf(piece).rotate(model.front()), model.door().isPresent(), anchors);
        });
    }

    @Override
    public void afterPlace(WorldGenLevel level, StructureManager structureManager, ChunkGenerator generator, RandomSource random,
                           BoundingBox chunkBB, ChunkPos chunkPos, PiecesContainer pieces) {
        WildWorldgen.recordPlaced(level, this, pieces.pieces());
        for (StructurePiece piece : pieces.pieces()) {
            if (piece.getBoundingBox().intersects(chunkBB)) {
                WildWorldgen.houseOf(piece).flatMap(this::modelOf)
                        .ifPresent(model -> WildWorldgen.placeProps(level, chunkBB, piece, model.props()));
            }
        }
    }

    @Override
    public StructureType<?> type() {
        return TownMod.RURAL;
    }
}
