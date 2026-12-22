package dev.kizuna.meridian.town.world;

import dev.kizuna.meridian.story.api.NoticeBoards;
import dev.kizuna.meridian.town.layout.TownLayout;
import dev.kizuna.meridian.town.layout.TownTerrace;
import dev.kizuna.meridian.wildhouses.api.WildHouse;
import dev.kizuna.meridian.wildhouses.api.WildSettlement;
import dev.kizuna.meridian.wildhouses.api.WildSettlements;
import dev.kizuna.meridian.wildhouses.world.SettlementGroundwork;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * 整地清树之后再扫一遍半空的零碎：邻区块的大树会往已经削平的镇里伸，树干树叶由清树收走，
 * 剩下树根底下那块泥、垂着的苔和藤悬在街上。被削开、又在隔壁区块里的泉眼整地时封不到，也在这里堵，
 * 不然水顺着接坡淌上街。一个世界只扫一遍，扫完立好告示板、记进存档；每刻只扫一小段，区块没载入就等着。
 */
public final class TownSweep {
    private static final int COLUMNS_PER_TICK = 256;
    /** 从最高处往下看多少格。 */
    private static final int DEPTH = 64;
    private static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_SUPPRESS_DROPS | Block.UPDATE_KNOWN_SHAPE;

    /** 功能点「告示板」：板子的下半格。 */
    private static final String BOARD = "board";
    private static final Identifier BOARD_BLOCK = Identifier.fromNamespaceAndPath("meridian_story", "town_board");

    private static int cursor;

    private TownSweep() { }

    public static void forget() {
        cursor = 0;
    }

    /** 每刻末调。 */
    public static void tick(ServerLevel level) {
        TownSites data = TownSites.data(level);
        if (data.swept()) {
            return;
        }
        Optional<BlockPos> site = data.center();
        if (site.isEmpty()) {
            return;
        }
        Optional<WildSettlement> town = WildSettlements.nearest(level, site.get(), TownStructure.KIND);
        if (town.isPresent() && SettlementGroundwork.done(level, town.get().id())) {
            int next = advance(level, town.get(), cursor);
            if (next >= 0) {
                cursor = next;
            } else if (boards(level, town.get())) {
                cursor = 0;
                data.finishSweep();
            }
        }
    }

    /** 在标了「告示板」功能点的地方立起剧情的告示板，登记成右键能看榜文的；所在区块没载入就返回 false，下一刻再来。 */
    public static boolean boards(ServerLevel level, WildSettlement town) {
        for (WildHouse house : town.houses()) {
            Optional<BlockPos> spot = house.anchor(BOARD);
            if (spot.isEmpty()) {
                continue;
            }
            BlockPos at = spot.get();
            if (!level.isLoaded(at)) {
                return false;
            }
            BlockState lower = BuiltInRegistries.BLOCK.getValue(BOARD_BLOCK).defaultBlockState()
                    .setValue(BlockStateProperties.HORIZONTAL_FACING, house.facing());
            level.setBlock(at, lower, Block.UPDATE_ALL);
            level.setBlock(at.above(), lower.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER), Block.UPDATE_ALL);
            NoticeBoards.register(level, at, town.bounds());
        }
        return true;
    }

    /** 从第 from 列起扫一段；返回下一回从哪列起，全扫完为 -1。 */
    public static int advance(ServerLevel level, WildSettlement town, int from) {
        // 先扫镇里，再扫外圈。外圈只堵泉眼：那里有天然的悬崖，悬着的泥不算零碎。
        int width = TownLayout.SIDE;
        int inside = width * width;
        int wide = width + 2 * SPRINGS;
        int columns = inside + wide * wide;
        for (int i = from; i < Math.min(columns, from + COLUMNS_PER_TICK); i++) {
            boolean ring = i >= inside;
            int across = ring ? (i - inside) % wide - SPRINGS : i % width;
            int down = ring ? (i - inside) / wide - SPRINGS : i / width;
            if (ring && across >= 0 && across < width && down >= 0 && down < width) {
                continue;
            }
            int x = town.center().getX() - width / 2 + across;
            int z = town.center().getZ() - width / 2 + down;
            LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
            if (chunk == null) {
                return i;
            }
            if (!ring) {
                column(level, town, x, z);
            }
            springs(level, town, x, z);
        }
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
            BlockState fill = level.getBlockState(pos.above()).isSolid() ? Blocks.STONE.defaultBlockState()
                    : inside(town, x, z) ? TownPaving.earth(x, z) : TownGround.face(TownGround.soil(level.getBlockState(pos.below())));
            // 要惊动邻格：淌出去的水没了源头才会自己退干。
            level.setBlock(pos, fill, Block.UPDATE_ALL);
        }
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
