package dev.kizuna.meridian.town.world;

import dev.kizuna.meridian.story.api.NoticeBoards;
import dev.kizuna.meridian.town.TownMod;
import dev.kizuna.meridian.town.layout.TownLayout;
import dev.kizuna.meridian.town.layout.TownTerrace;
import dev.kizuna.meridian.wildhouses.api.WildHouse;
import dev.kizuna.meridian.wildhouses.api.WildSettlement;
import dev.kizuna.meridian.wildhouses.api.WildSettlements;
import dev.kizuna.meridian.wildhouses.world.SettlementGroundwork;
import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 整地清树之后再扫一遍半空的零碎：邻区块的大树会往已经削平的镇里伸，树干树叶由清树收走，
 * 剩下树根底下那块泥、垂着的苔和藤悬在街上。被削开、又在隔壁区块里的泉眼整地时封不到，也在这里堵，
 * 不然水顺着接坡淌上街。一个世界只扫一遍；每刻只扫一小块，扫过的记进存档，这一块四周的树还没清完、区块没载入就等着。
 * 告示板不等扫完，它那一处的树清好了就立：视距低的玩家身边从来凑不齐整座镇。
 * <p>
 * 更远的山泉会顺着山坡淌过来，刚生成时水还没流到，扫的时候看不见：镇边分成一段一段，挨着的小块扫过了、这一段载入着，
 * 就隔一阵看一回，有水正往镇里淌就顺着水找到源头堵上；源头是一片湖的不动。每段看几回、管多久见 {@link EdgeWatch}，
 * 过了期再也不碰水，玩家那以后引水进镇不受影响。
 */
public final class TownSweep {
    /** 一刻扫一小块，每边几格；镇、连外圈各按小块排。只要这一小块载入着就能扫，不等整座镇都在视距里。 */
    private static final int TILE = 16;
    private static final int COLUMNS_PER_TICK = TILE * TILE;
    /** 从最高处往下看多少格。 */
    private static final int DEPTH = 64;
    private static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_SUPPRESS_DROPS | Block.UPDATE_KNOWN_SHAPE;

    /** 功能点「告示板」：板子的下半格。 */
    private static final String BOARD = "board";
    private static final Identifier BOARD_BLOCK = Identifier.fromNamespaceAndPath("meridian_story", "town_board");

    /** 告示板没立齐时，隔这么多刻看一回。 */
    private static final int BOARD_INTERVAL = 20;

    private static final Logger LOGGER = LoggerFactory.getLogger(TownMod.MOD_ID);

    /** 下一刻先看哪一块。 */
    private static int cursor;
    /** 记过「水是从湖里来的」的镇边段：一段只记一行。 */
    private static final BitSet LAKES = new BitSet();

    private TownSweep() { }

    public static void forget() {
        cursor = 0;
        LAKES.clear();
    }

    /** 每刻末调。 */
    public static void tick(ServerLevel level) {
        TownSites data = TownSites.data(level);
        // 一刻最多看一段，每段隔 WATCH_INTERVAL 刻轮到一回。
        long time = level.getGameTime();
        int edge = (int) (time % WATCH_INTERVAL);
        boolean watching = edge < edges() && data.edges().open(edge, time);
        if (data.swept() && !watching) {
            return;
        }
        Optional<BlockPos> site = data.center();
        if (site.isEmpty()) {
            return;
        }
        // 只管挑定的那一座，别处（比如用指令放下的）镇不归它扫。
        Optional<WildSettlement> town = WildSettlements.nearest(level, site.get(), TownStructure.KIND)
                .filter(found -> found.center().getX() == site.get().getX() && found.center().getZ() == site.get().getZ());
        if (watching && town.isPresent() && (data.swept() || beside(edge).allMatch(data.tiles()::get))
                && watch(level, town.get(), data.edges(), edge, time)) {
            data.setDirty();
        }
        if (town.isPresent() && !data.swept()) {
            if (level.getGameTime() % BOARD_INTERVAL == 0) {
                boards(level, town.get());
            }
            BitSet swept = data.tiles();
            int next = swept.nextClearBit(cursor);
            if (next >= tiles()) {
                next = swept.nextClearBit(0);
            }
            if (next < tiles()) {
                if (SettlementGroundwork.done(level, town.get().id(), middle(town.get(), next))
                        && advance(level, town.get(), next * COLUMNS_PER_TICK) != next * COLUMNS_PER_TICK) {
                    data.sweptTile(next);
                }
                // 树没清完、没载入的先跳过，轮一圈再来看它。
                cursor = (next + 1) % tiles();
            } else if (boards(level, town.get())) {
                cursor = 0;
                data.finishSweep();
            }
        }
    }

    /** 在标了「告示板」功能点的地方立起剧情的告示板，登记成右键能看榜文的；那一处树没清完、没载入的先不立。每处只立一回，立齐了返回真。 */
    public static boolean boards(ServerLevel level, WildSettlement town) {
        TownSites data = TownSites.data(level);
        boolean all = true;
        for (WildHouse house : town.houses()) {
            Optional<BlockPos> spot = house.anchor(BOARD);
            if (spot.isEmpty() || data.board(spot.get())) {
                continue;
            }
            BlockPos at = spot.get();
            if (level.getChunkSource().getChunkNow(at.getX() >> 4, at.getZ() >> 4) == null || !SettlementGroundwork.done(level, town.id(), at)) {
                all = false;
                continue;
            }
            BlockState lower = BuiltInRegistries.BLOCK.getValue(BOARD_BLOCK).defaultBlockState()
                    .setValue(BlockStateProperties.HORIZONTAL_FACING, house.facing());
            level.setBlock(at, lower, Block.UPDATE_ALL);
            level.setBlock(at.above(), lower.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER), Block.UPDATE_ALL);
            NoticeBoards.register(level, at, town.bounds());
            data.boardUp(at);
        }
        return all;
    }

    /** 每边 blocks 格要几个小块。 */
    private static int across(int blocks) {
        return Math.ceilDiv(blocks, TILE);
    }

    private static int tiles() {
        int inside = across(TownLayout.SIDE);
        int wide = across(TownLayout.SIDE + 2 * SPRINGS);
        return inside * inside + wide * wide;
    }

    /** 第 tile 块正中：整块都在这一格所在区块和四周一圈里。 */
    private static BlockPos middle(WildSettlement town, int tile) {
        int[] corner = corner(tile);
        int half = TownLayout.SIDE / 2;
        return new BlockPos(town.center().getX() - half + corner[0] + TILE / 2, town.center().getY(), town.center().getZ() - half + corner[1] + TILE / 2);
    }

    /** 第 tile 块西北角离镇西北角多远：{东, 南}。先排镇里，再排外圈。 */
    private static int[] corner(int tile) {
        int inside = across(TownLayout.SIDE) * across(TownLayout.SIDE);
        boolean ring = tile >= inside;
        int row = across(ring ? TownLayout.SIDE + 2 * SPRINGS : TownLayout.SIDE);
        int edge = ring ? SPRINGS : 0;
        int index = ring ? tile - inside : tile;
        return new int[] {index % row * TILE - edge, index / row * TILE - edge};
    }

    /** 扫第 from 列起的那一小块（from 是 {@link #COLUMNS_PER_TICK} 的整数倍）；返回下一回从哪列起，全扫完为 -1，这一块有区块没载入就原样返回 from。 */
    public static int advance(ServerLevel level, WildSettlement town, int from) {
        // 先扫镇里，再扫外圈。外圈只堵泉眼：那里有天然的悬崖，悬着的泥不算零碎。
        int width = TownLayout.SIDE;
        int inside = across(width) * across(width);
        int tile = from / COLUMNS_PER_TICK;
        boolean ring = tile >= inside;
        int edge = ring ? SPRINGS : 0;
        int left = corner(tile)[0];
        int top = corner(tile)[1];
        int x0 = town.center().getX() - width / 2;
        int z0 = town.center().getZ() - width / 2;
        for (int corner = 0; corner < 4; corner++) {
            // 看泉眼往不往外淌要问邻格，多看一格。
            int x = x0 + left - 1 + (corner & 1) * (TILE + 1);
            int z = z0 + top - 1 + (corner >> 1) * (TILE + 1);
            if (level.getChunkSource().getChunkNow(x >> 4, z >> 4) == null) {
                return from;
            }
        }
        for (int across = left; across < Math.min(left + TILE, width + edge); across++) {
            for (int down = top; down < Math.min(top + TILE, width + edge); down++) {
                if (ring && across >= 0 && across < width && down >= 0 && down < width) {
                    continue;
                }
                if (!ring) {
                    column(level, town, x0 + across, z0 + down);
                }
                springs(level, town, x0 + across, z0 + down);
            }
        }
        int columns = tiles() * COLUMNS_PER_TICK;
        return from + COLUMNS_PER_TICK >= columns ? -1 : from + COLUMNS_PER_TICK;
    }

    private static void column(ServerLevel level, WildSettlement town, int x, int z) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int top = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
        // 从低往高清：清掉下面的，上面的才算悬着。
        int bottom = Math.max(level.getMinY() + 1, top - DEPTH);
        for (int y = bottom; y <= top; y++) {
            BlockState state = level.getBlockState(pos.set(x, y, z));
            boolean hanging = state.is(Blocks.PALE_HANGING_MOSS) || state.is(Blocks.VINE);
            if (!hanging && !litter(state) || !level.getBlockState(pos.move(0, -1, 0)).isAir()) {
                continue;
            }
            pos.move(0, 1, 0);
            // 屋里的藤和泥是模板自己的，只收垂苔（模板里没有）。
            if (!state.is(Blocks.PALE_HANGING_MOSS) && town.houses().stream().map(WildHouse::bounds).anyMatch(house -> house.isInside(pos))) {
                continue;
            }
            // 露天的才算零碎，山洞顶上的不动。
            if (level.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z) - 1 > y + LITTER_STACK) {
                continue;
            }
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), FLAGS);
        }
    }

    /** 堵泉眼堵到镇边外多少格：接坡那圈再宽一点。 */
    private static final int SPRINGS = TownTerrace.RING + 8;

    /** 一列里高过海面、正往外淌的水源：头上有土的填石头，露天的填成地面。围得住水的池子不动，屋里院里的水缸水池也不动。 */
    private static void springs(ServerLevel level, WildSettlement town, int x, int z) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int top = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
        for (int y = Math.max(level.getSeaLevel(), top - DEPTH); y <= top; y++) {
            BlockState state = level.getBlockState(pos.set(x, y, z));
            if (!state.is(Blocks.WATER) || !state.getFluidState().isSource() || !leaks(level, pos)
                    || town.houses().stream().map(WildHouse::bounds).anyMatch(house -> house.isInside(pos))) {
                continue;
            }
            plug(level, town, pos);
        }
    }

    private static void plug(ServerLevel level, WildSettlement town, BlockPos at) {
        BlockState fill = level.getBlockState(at.above()).isSolid() ? Blocks.STONE.defaultBlockState()
                : inside(town, at.getX(), at.getZ()) ? TownPaving.earth(at.getX(), at.getZ())
                : TownGround.face(TownGround.soil(level.getBlockState(at.below())));
        // 要惊动邻格：淌出去的水没了源头才会自己退干。
        level.setBlock(at, fill, Block.UPDATE_ALL);
    }

    /** 镇边每一段隔多少刻看一回。 */
    private static final int WATCH_INTERVAL = 600;
    /** 顺着水往上找源头最多走几格，一回最多堵几眼。 */
    private static final int TRACE = 4096;
    private static final int PLUGS = 16;
    /** 连成一片的水源有这么多格就算湖，不是泉眼。 */
    private static final int LAKE = 4;

    /** 镇边外一格那一圈分几段：四边各按小块分，北、南、西、东。 */
    public static int edges() {
        return 4 * across(TownLayout.SIDE);
    }

    /** 第 edge 段的第 step 格离镇西北角多远：{东, 南}。 */
    private static int[] rim(int edge, int step) {
        int row = across(TownLayout.SIDE);
        int along = edge % row * TILE + step;
        return switch (edge / row) {
            case 0 -> new int[] {along, -1};
            case 1 -> new int[] {along, TownLayout.SIDE};
            case 2 -> new int[] {-1, along};
            default -> new int[] {TownLayout.SIDE, along};
        };
    }

    /** 挨着这一段的小块：段自己踩着的外圈小块，和镇里贴着它的那一块。 */
    private static IntStream beside(int edge) {
        int row = across(TownLayout.SIDE);
        int wide = across(TownLayout.SIDE + 2 * SPRINGS);
        int[] from = rim(edge, 0);
        int[] to = rim(edge, TILE - 1);
        int inside = Math.clamp(from[1], 0, TownLayout.SIDE - 1) / TILE * row + Math.clamp(from[0], 0, TownLayout.SIDE - 1) / TILE;
        return IntStream.concat(IntStream.of(inside), Stream.of(from, to)
                .mapToInt(at -> row * row + (at[1] + SPRINGS) / TILE * wide + (at[0] + SPRINGS) / TILE));
    }

    /** 轮到这一段：没过期就看一回，记进 watch。这一段没载入、已经过期的不看，返回假。 */
    public static boolean watch(ServerLevel level, WildSettlement town, EdgeWatch watch, int edge, long time) {
        if (!watch.open(edge, time)) {
            return false;
        }
        Optional<Boolean> traced = trace(level, town, edge);
        traced.ifPresent(whole -> watch.looked(edge, time, whole));
        return traced.isPresent();
    }

    /** 沿第 edge 段走一趟，有水正淌着就往上找源头堵上。这一段有区块没载入为空，下回再看；找到半路进了没载入的区块为假。 */
    private static Optional<Boolean> trace(ServerLevel level, WildSettlement town, int edge) {
        int half = TownLayout.SIDE / 2;
        int x0 = town.center().getX() - half;
        int z0 = town.center().getZ() - half;
        ArrayDeque<BlockPos> open = new ArrayDeque<>();
        Set<BlockPos> seen = new HashSet<>();
        for (int step = 0; step < TILE; step++) {
            int[] at = rim(edge, step);
            int x = x0 + at[0];
            int z = z0 + at[1];
            if (!loaded(level, x, z)) {
                return Optional.empty();
            }
            BlockPos top = new BlockPos(x, level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1, z);
            FluidState water = level.getFluidState(top);
            if (water.is(FluidTags.WATER) && !water.isSource() && top.getY() > level.getSeaLevel() && seen.add(top)) {
                open.add(top);
            }
        }
        int plugged = 0;
        boolean cut = false;
        while (!open.isEmpty() && seen.size() < TRACE && plugged < PLUGS) {
            BlockPos at = open.poll();
            FluidState here = level.getFluidState(at);
            if (here.isSource()) {
                if (at.getY() <= level.getSeaLevel() || town.houses().stream().anyMatch(house -> house.bounds().isInside(at))) {
                    continue;
                }
                Pool pool = pool(level, at);
                if (pool == Pool.LAKE) {
                    if (!LAKES.get(edge)) {
                        LAKES.set(edge);
                        LOGGER.info("镇边第 {} 段淌进来的水是从一片湖里来的（{}），不堵", edge, at.toShortString());
                    }
                } else if (pool == Pool.UNKNOWN) {
                    cut = true;
                } else {
                    plug(level, town, at);
                    plugged++;
                }
                continue;
            }
            // 上头有水就是从上头落下来的；没有就往水更满的邻格找。
            BlockPos above = at.above();
            if (level.getFluidState(above).is(FluidTags.WATER)) {
                if (seen.add(above)) {
                    open.add(above);
                }
                continue;
            }
            for (Direction way : Direction.Plane.HORIZONTAL) {
                BlockPos next = at.relative(way);
                if (!loaded(level, next.getX(), next.getZ())) {
                    cut = true;
                    continue;
                }
                FluidState there = level.getFluidState(next);
                if (there.is(FluidTags.WATER) && there.getAmount() > here.getAmount() && seen.add(next)) {
                    open.add(next);
                }
            }
        }
        return Optional.of(!cut);
    }

    private enum Pool { SPRING, LAKE, UNKNOWN }

    /** 这一格水源是单独的泉眼，还是连着一片湖；还没数够就碰到没载入的区块为说不准。 */
    private static Pool pool(ServerLevel level, BlockPos source) {
        ArrayDeque<BlockPos> open = new ArrayDeque<>(List.of(source));
        Set<BlockPos> water = new HashSet<>(open);
        boolean cut = false;
        while (!open.isEmpty()) {
            BlockPos at = open.poll();
            for (Direction way : Direction.values()) {
                BlockPos next = at.relative(way);
                if (!loaded(level, next.getX(), next.getZ())) {
                    cut = true;
                    continue;
                }
                FluidState there = level.getFluidState(next);
                if (there.is(FluidTags.WATER) && there.isSource() && water.add(next)) {
                    if (water.size() >= LAKE) {
                        return Pool.LAKE;
                    }
                    open.add(next);
                }
            }
        }
        return cut ? Pool.UNKNOWN : Pool.SPRING;
    }

    private static boolean loaded(ServerLevel level, int x, int z) {
        return level.getChunkSource().getChunkNow(x >> 4, z >> 4) != null;
    }

    private static boolean inside(WildSettlement town, int x, int z) {
        int dx = x - town.center().getX() + TownLayout.SIDE / 2;
        int dz = z - town.center().getZ() + TownLayout.SIDE / 2;
        return dx >= 0 && dz >= 0 && dx < TownLayout.SIDE && dz < TownLayout.SIDE;
    }

    private static boolean leaks(ServerLevel level, BlockPos at) {
        for (Direction way : Direction.values()) {
            if (way != Direction.UP) {
                BlockState next = level.getBlockState(at.relative(way));
                if (next.isAir() || next.is(Blocks.WATER) && !next.getFluidState().isSource()) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 悬着的一格上面最多还摞着几格（泥上的苔毯、几格泥）。 */
    private static final int LITTER_STACK = 4;

    /** 树留下的零碎：树根下的泥、苔块、苔毯。 */
    private static boolean litter(BlockState state) {
        return state.is(BlockTags.DIRT) || state.is(Blocks.PALE_MOSS_BLOCK) || state.is(Blocks.PALE_MOSS_CARPET)
                || state.is(Blocks.MOSS_BLOCK) || state.is(Blocks.MOSS_CARPET);
    }
}
