package dev.kizuna.meridian.town.world;

import dev.kizuna.meridian.roads.world.Paver;
import dev.kizuna.meridian.town.TownMod;
import dev.kizuna.meridian.town.layout.TownLayout;
import dev.kizuna.meridian.town.layout.TownTerrace;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;

/**
 * 镇的场地（整地块）：按 {@link TownTerrace.Ground} 逐格把镇里削平垫平到台面，镇外一圈接坡回原地面。屋块在它之后落。
 * <p>
 * 镇结构在 top_layer_modification 这一步落（原版树、花草已经长完），镇里地面以上的东西（树干、树冠、草花、雪层）一律削掉，
 * 一个区块只改自己。镇外一圈只在原地面超出坡的余量时才削或垫，没超出的（连上面的树）不动。
 * <p>
 * 包围盒：水平方向撑满镇加外圈（这样区块落块时才会调到它），竖直方向压在世界最底下往上一格（minY+1）：
 * 原版落结构时每个区块的可写范围（ChunkGenerator.getWritableArea）从 minY+1 起，压在 minY 就和它不相交、整地块根本不跑。
 * 铺路避让（结构部件包围盒，只看路面上下几格）看不见它，路照样能铺到城门外平台上。
 */
public final class TownGround extends StructurePiece {
    /** 地面往上最多削多高（够削掉树冠）。 */
    static final int CUT = 48;

    private final BlockPos origin;
    private final TownTerrace.Ground ground;
    /** 每扇正门外的石级：门前头一格的 x、z 和往外的方向 dx、dz（相对坐标），四个数一组。 */
    private final int[] doors;
    /** 大铺面门前到大街那一片（相对坐标），铺石砖。 */
    private final List<TownLayout.Box> fronts;

    /** minY：世界最低一格（包围盒压在它上面一格）。 */
    TownGround(BlockPos origin, TownTerrace.Ground ground, int[] doors, List<TownLayout.Box> fronts, int minY) {
        super(TownMod.GROUND, 0, box(origin, ground.side(), minY + 1));
        this.origin = origin.atY(0);
        this.ground = ground;
        this.doors = doors.clone();
        this.fronts = List.copyOf(fronts);
    }

    public TownGround(CompoundTag tag) {
        super(TownMod.GROUND, tag);
        this.origin = tag.read("Origin", BlockPos.CODEC).orElse(BlockPos.ZERO);
        int side = tag.getIntOr("Side", 0);
        int[] zoneData = tag.getIntArray("Zones").orElse(new int[0]);
        List<TownTerrace.Zone> zones = new ArrayList<>();
        for (int i = 0; i + 5 < zoneData.length + 1; i += 6) {
            zones.add(new TownTerrace.Zone(new TownLayout.Box(zoneData[i], zoneData[i + 1], zoneData[i + 2], zoneData[i + 3]),
                    zoneData[i + 4], zoneData[i + 5]));
        }
        this.doors = tag.getIntArray("Doors").orElse(new int[0]);
        this.fronts = boxes(tag, "Fronts");
        this.ground = new TownTerrace.Ground(side, zones, boxes(tag, "Lots"), tag.getIntArray("NorthSouth").orElse(new int[side]),
                tag.getIntArray("EastWest").orElse(new int[side]), tag.getIntArray("Levels").orElse(new int[0]),
                tag.getIntOr("Relief", 0), tag.getIntOr("Wet", 0), leads(tag.getIntArray("Leads").orElse(new int[0])), boxes(tag, "Lanes"));
    }

    private static List<TownLayout.Box> boxes(CompoundTag tag, String key) {
        int[] data = tag.getIntArray(key).orElse(new int[0]);
        List<TownLayout.Box> out = new ArrayList<>();
        for (int i = 0; i + 3 < data.length; i += 4) {
            out.add(new TownLayout.Box(data[i], data[i + 1], data[i + 2], data[i + 3]));
        }
        return out;
    }

    private static int[] flat(List<TownLayout.Box> boxes) {
        return boxes.stream().flatMapToInt(box -> java.util.stream.IntStream.of(box.x0(), box.z0(), box.x1(), box.z1())).toArray();
    }

    /** 引道存成一串：每条先写格数，再写逐格的 x、z、高。 */
    private static List<int[]> leads(int[] data) {
        List<int[]> leads = new ArrayList<>();
        for (int i = 0; i < data.length; i += 1 + 3 * data[i]) {
            leads.add(java.util.Arrays.copyOfRange(data, i + 1, i + 1 + 3 * data[i]));
        }
        return leads;
    }

    private static BoundingBox box(BlockPos origin, int side, int floorY) {
        int ring = TownTerrace.RING;
        return new BoundingBox(origin.getX() - ring, floorY, origin.getZ() - ring, origin.getX() + side - 1 + ring, floorY,
                origin.getZ() + side - 1 + ring);
    }

    public BlockPos origin() {
        return origin;
    }

    public TownTerrace.Ground ground() {
        return ground;
    }

    @Override
    protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
        tag.store("Origin", BlockPos.CODEC, origin);
        tag.putInt("Side", ground.side());
        int[] zones = new int[ground.zones().size() * 6];
        int i = 0;
        for (TownTerrace.Zone zone : ground.zones()) {
            zones[i++] = zone.box().x0();
            zones[i++] = zone.box().z0();
            zones[i++] = zone.box().x1();
            zones[i++] = zone.box().z1();
            zones[i++] = zone.level();
            zones[i++] = zone.raw();
        }
        tag.putIntArray("Zones", zones);
        tag.putIntArray("Lots", flat(ground.lots()));
        tag.putIntArray("Lanes", flat(ground.lanes()));
        tag.putIntArray("Doors", doors);
        tag.putIntArray("Fronts", flat(fronts));
        tag.putIntArray("Leads", ground.leads().stream().flatMapToInt(lead -> java.util.stream.IntStream.concat(
                java.util.stream.IntStream.of(lead.length / 3), java.util.Arrays.stream(lead))).toArray());
        tag.putIntArray("NorthSouth", ground.northSouth());
        tag.putIntArray("EastWest", ground.eastWest());
        tag.putIntArray("Levels", ground.levels());
        tag.putInt("Relief", ground.relief());
        tag.putInt("Wet", ground.wet());
    }

    @Override
    public void postProcess(WorldGenLevel level, StructureManager structureManager, ChunkGenerator generator, RandomSource random,
                            BoundingBox chunkBB, ChunkPos chunkPos, BlockPos referencePos) {
        int side = ground.side();
        int ring = TownTerrace.RING;
        int fromX = Math.max(chunkBB.minX(), origin.getX() - ring);
        int toX = Math.min(chunkBB.maxX(), origin.getX() + side - 1 + ring);
        int fromZ = Math.max(chunkBB.minZ(), origin.getZ() - ring);
        int toZ = Math.min(chunkBB.maxZ(), origin.getZ() + side - 1 + ring);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = fromX; x <= toX; x++) {
            for (int z = fromZ; z <= toZ; z++) {
                int rx = x - origin.getX();
                int rz = z - origin.getZ();
                if (ground.outside(rx, rz) == 0) {
                    boolean bare = barren(level, pos.set(x, ground.at(rx, rz), z));
                    shape(level, pos, x, z, ground.at(rx, rz), true, surface(rx, rz, x, z, bare), chunkBB);
                    retain(level, pos, x, z, rx, rz, bare);
                    if (road(rx, rz)) {
                        roadStep(level, new BlockPos(x, ground.at(rx, rz) + 1, z), rx, rz, chunkBB);
                    }
                    continue;
                }
                int[] range = ground.range(rx, rz);
                boolean paved = ground.paved(rx, rz);
                int top = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
                int natural = surface(level, pos, x, top, z);
                int target = Math.clamp(natural, range[0], range[1]);
                boolean liquid = !level.getBlockState(pos.set(x, natural, z)).getFluidState().isEmpty();
                if (target == natural && !paved || liquid && target < natural && natural <= level.getSeaLevel()) {
                    // 原地面在坡的余量里（树也留着）；或者是比坡高的江海水面（镇外的水不抽干）。山泉不算，不然会留下一根根水柱。
                    fringe(level, pos.set(x, natural, z), ground.outside(rx, rz));
                    continue;
                }
                BlockState road = ground.apron(rx, rz) ? street(rx, rz, x, z, barren(level, pos.set(x, target, z)))
                        : paved ? Paver.trunkSurface(level, new BlockPos(x, target, z)) : null;
                shape(level, pos, x, z, target, false, road, chunkBB);
                fringe(level, pos.set(x, target, z), ground.outside(rx, rz));
            }
        }
        steps(level, chunkBB);
    }

    /** 台与台之间露出来的土坎砌成石挡墙，顶上压一道石沿；街巷、门前路和屋占的地留着自己的地面，只砌下面。 */
    private void retain(WorldGenLevel level, BlockPos.MutableBlockPos pos, int x, int z, int rx, int rz, boolean dry) {
        int top = ground.at(rx, rz);
        int foot = ground.foot(rx, rz);
        if (foot == Integer.MAX_VALUE) {
            return;
        }
        boolean facesX = top - Math.min(ground.at(rx - 1, rz), ground.at(rx + 1, rz)) > 1;
        for (int y = foot + 1; y < top; y++) {
            level.setBlock(pos.set(x, y, z), TownPaving.wall(x, y, z, facesX ? z : x, y <= foot + (top - foot) / 2, dry), 2);
        }
        if (!road(rx, rz) && !walked(rx, rz) && !gutter(rx, rz) && ground.lots().stream().noneMatch(lot -> lot.contains(rx, rz))
                && fronts.stream().noneMatch(front -> front.contains(rx, rz))) {
            level.setBlock(pos.set(x, top, z), TownPaving.coping(x, z), 2);
        }
    }

    /** 横巷，或正门到街巷之间那几格。 */
    private boolean walked(int x, int z) {
        for (TownLayout.Box lane : ground.lanes()) {
            if (lane.contains(x, z)) {
                return true;
            }
        }
        for (int i = 0; i + 3 < doors.length; i += 4) {
            int out = (x - doors[i]) * doors[i + 2] + (z - doors[i + 1]) * doors[i + 3];
            int across = Math.abs((x - doors[i]) * doors[i + 3]) + Math.abs((z - doors[i + 1]) * doors[i + 2]);
            if (out >= 0 && out < TownLayout.FRONT && across <= STEP_HALF) {
                return true;
            }
        }
        return false;
    }

    /** 镇里 (rx, rz) 这一格的地面；null 是照当地的来（沙漠、恶地除了石砖路都这样）。 */
    private BlockState surface(int rx, int rz, int x, int z, boolean bare) {
        if (ground.street(rx, rz)) {
            return street(rx, rz, x, z, bare);
        }
        if (gutter(rx, rz)) {
            return TownPaving.gutter(x, z);
        }
        if (fronts.stream().anyMatch(front -> front.contains(rx, rz))) {
            return TownPaving.flags(x, z, bare);
        }
        if (bare) {
            return null;
        }
        return walked(rx, rz) ? TownPaving.lane(x, z) : TownPaving.earth(x, z);
    }

    private BlockState street(int rx, int rz, int x, int z, boolean bare) {
        int mid = ground.side() / 2;
        int across = Math.min(Math.abs(rx - mid), Math.abs(rz - mid));
        return TownPaving.street(x, z, across, bare);
    }

    /** 紧挨大街、和街面一样高的一溜，巷口断开。 */
    private boolean gutter(int rx, int rz) {
        int mid = ground.side() / 2;
        int edge = TownLayout.STREET / 2 + 1;
        int dx = rx - mid;
        int dz = rz - mid;
        if (Math.min(Math.abs(dx), Math.abs(dz)) != edge || road(rx, rz)) {
            return false;
        }
        boolean beside = Math.abs(dx) == edge && ground.at(rx - Integer.signum(dx), rz) == ground.at(rx, rz);
        return beside || Math.abs(dz) == edge && ground.at(rx, rz - Integer.signum(dz)) == ground.at(rx, rz);
    }

    /** 镇外头几格：草皮零零落落换成土，越往外越少，不在镇边切出一道方框。 */
    private static void fringe(WorldGenLevel level, BlockPos at, int out) {
        if (level.getBlockState(at).is(Blocks.GRASS_BLOCK) && TownPaving.worn(at.getX(), at.getZ(), out)) {
            level.setBlock(at, TownPaving.fringe(at.getX(), at.getZ()), 2);
        }
    }

    /** 门前石级中线两边各铺几格。 */
    private static final int STEP_HALF = 1;

    /** 正门外往街巷走的那几格，地面差一格的地方，在低的那格上垫一级石阶，朝高的那边上。 */
    private void steps(WorldGenLevel level, BoundingBox area) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int i = 0; i + 3 < doors.length; i += 4) {
            int dx = doors[i + 2];
            int dz = doors[i + 3];
            Direction inward = Direction.getNearest(-dx, 0, -dz, Direction.NORTH);
            for (int across = -STEP_HALF; across <= STEP_HALF; across++) {
                // k = -1 是屋占地的边沿，高就是屋基；再往外 FRONT 格是空地，再外一格是街巷。
                for (int k = 0; k <= TownLayout.FRONT; k++) {
                    int x = doors[i] + dx * k + dz * across;
                    int z = doors[i + 1] + dz * k + dx * across;
                    int here = ground.at(x, z);
                    int inner = ground.at(x - dx, z - dz);
                    if (inner - here == 1) {
                        step(level, pos.set(origin.getX() + x, here + 1, origin.getZ() + z), inward, area);
                    } else if (here - inner == 1 && k > 0) {
                        step(level, pos.set(origin.getX() + x - dx, inner + 1, origin.getZ() + z - dz), inward.getOpposite(), area);
                    }
                }
            }
        }
    }

    /** 大街或巷子。 */
    private boolean road(int x, int z) {
        return ground.street(x, z) || ground.lanes().stream().anyMatch(lane -> lane.contains(x, z));
    }

    /** 大街和巷子升一格的地方在低的那格上垫石阶，不留一道齐膝的土坎横在路心。 */
    private void roadStep(WorldGenLevel level, BlockPos above, int x, int z, BoundingBox area) {
        for (Direction uphill : Direction.Plane.HORIZONTAL) {
            int nx = x + uphill.getStepX();
            int nz = z + uphill.getStepZ();
            if (ground.outside(nx, nz) == 0 && road(nx, nz) && ground.at(nx, nz) == ground.at(x, z) + 1) {
                step(level, above, uphill, area);
                return;
            }
        }
    }

    private static void step(WorldGenLevel level, BlockPos pos, Direction uphill, BoundingBox area) {
        if (area.isInside(pos)) {
            level.setBlock(pos, Blocks.STONE_BRICK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, uphill), 2);
        }
    }

    /**
     * 削开的这一格四邻（本区块里的）有岩浆，或者高过海面的水，就换成石头：山里的岩浆洞、泉眼被接坡和台坎切开会流到坡面和街上。
     */
    private static void seal(WorldGenLevel level, int x, int y, int z, BoundingBox area) {
        BlockPos.MutableBlockPos next = new BlockPos.MutableBlockPos();
        int[][] sides = {{1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}, {0, 1, 0}};
        for (int[] side : sides) {
            next.set(x + side[0], y + side[1], z + side[2]);
            var fluid = area.isInside(next) ? level.getFluidState(next) : net.minecraft.world.level.material.Fluids.EMPTY.defaultFluidState();
            if (fluid.is(net.minecraft.tags.FluidTags.LAVA) || !fluid.isEmpty() && next.getY() > level.getSeaLevel()) {
                level.setBlock(next, Blocks.STONE.defaultBlockState(), 2);
            }
        }
    }

    /** 一列从顶往下第一格地面（不算树、草花、雪层、空气；水面算）。 */
    static int surface(WorldGenLevel level, BlockPos.MutableBlockPos pos, int x, int top, int z) {
        int y = top;
        while (y > level.getMinY()) {
            BlockState state = level.getBlockState(pos.set(x, y, z));
            if (!loose(state) || !state.getFluidState().isEmpty()) {
                return y;
            }
            y--;
        }
        return y;
    }

    /** 地面以上可以削掉、垫地时可以盖掉的东西：空气、树干树叶、草花雪层这类。 */
    static boolean loose(BlockState state) {
        return state.isAir() || state.canBeReplaced() || state.is(BlockTags.LEAVES) || state.is(BlockTags.LOGS)
                || !state.getFluidState().isEmpty() || state.is(Blocks.BAMBOO) || state.getBlock() instanceof net.minecraft.world.level.block.VegetationBlock;
    }

    /**
     * 一列整成 target 高：上面的削掉（镇里连水一起削；镇外不碰水），下面的空当垫成和底下实地一样的土石，
     * 地面那一格铺 paving、底下垫两格土；paving 为 null 时照当地的来：草皮，沙漠和恶地露沙、露陶瓦。
     */
    private static void shape(WorldGenLevel level, BlockPos.MutableBlockPos pos, int x, int z, int target, boolean town,
                              BlockState paving, BoundingBox area) {
        int top = Math.max(level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1, target);
        top = Math.min(top, target + CUT);
        for (int y = top; y > target; y--) {
            BlockState state = level.getBlockState(pos.set(x, y, z));
            if (state.isAir() || !town && y <= level.getSeaLevel() && !state.getFluidState().isEmpty()) {
                continue;
            }
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
            seal(level, x, y, z, area);
        }
        int bottom = target;
        while (bottom > level.getMinY() && loose(level.getBlockState(pos.set(x, bottom, z)))) {
            bottom--;
        }
        BlockState below = level.getBlockState(pos.set(x, bottom, z));
        BlockState soil = soil(below);
        for (int y = bottom + 1; y < target; y++) {
            level.setBlock(pos.set(x, y, z), soil, 2);
        }
        BlockState ground = bottom == target ? below : soil;
        boolean bare = barren(level, pos.set(x, target, z));
        BlockState face = paving != null ? paving : bare ? face(ground) : Blocks.GRASS_BLOCK.defaultBlockState();
        if (town && face.is(Blocks.GRASS_BLOCK)) {
            face = Blocks.COARSE_DIRT.defaultBlockState();
        }
        // 削进山里露出来的石头、煤脉、砂砾盖上土，不然半座镇是灰的。
        for (int y = target - 1; !bare && y >= target - TOPSOIL; y--) {
            BlockState under = level.getBlockState(pos.set(x, y, z));
            if (under.isSolid() && !under.is(BlockTags.DIRT)) {
                level.setBlock(pos, Blocks.DIRT.defaultBlockState(), 2);
            }
        }
        if (bottom < target || face != ground) {
            level.setBlock(pos.set(x, target, z), face, 2);
        }
    }

    /** 草皮底下垫几格土。 */
    private static final int TOPSOIL = 2;

    /** 本来就不长草的地方：沙漠、恶地。 */
    static boolean barren(WorldGenLevel level, BlockPos pos) {
        var biome = level.getBiome(pos);
        return biome.is(net.minecraft.world.level.biome.Biomes.DESERT) || biome.is(BiomeTags.IS_BADLANDS);
    }

    /** 垫地用的土石：和底下实地一样（石头、沙、沙砾、陶瓦）；草皮、菌丝这类地皮和看不出来的一律泥土。 */
    static BlockState soil(BlockState below) {
        if (below.is(BlockTags.BASE_STONE_OVERWORLD) || below.is(BlockTags.SAND) || below.is(Blocks.GRAVEL)
                || below.is(BlockTags.TERRACOTTA) || below.is(Blocks.COARSE_DIRT)) {
            return below.getBlock().defaultBlockState();
        }
        return Blocks.DIRT.defaultBlockState();
    }

    /** 地面那一格：泥土类换成草皮，沙、石头、沙砾这类照旧。 */
    static BlockState face(BlockState ground) {
        boolean earthy = ground.is(Blocks.DIRT) || ground.is(Blocks.GRASS_BLOCK) || ground.is(Blocks.COARSE_DIRT)
                || ground.is(Blocks.PODZOL) || ground.is(Blocks.MYCELIUM) || ground.is(Blocks.ROOTED_DIRT) || ground.is(Blocks.MUD)
                || ground.is(Blocks.DIRT_PATH);
        return earthy ? Blocks.GRASS_BLOCK.defaultBlockState() : ground;
    }
}
