package dev.kizuna.meridian.town.world;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * 镇里地面用什么方块：大街和大铺面门前石砖，巷子夯土，屋间院后是踩实的土，都不长草。
 * 按世界坐标定，一个区块只管自己也接得上。同一种料成片出现（{@link #patch}），不是一格一换的麻点。
 * 不用普通泥土：旁边有草皮时草会爬过来，过些日子又成了草地。
 */
final class TownPaving {
    private TownPaving() { }

    /** 大街、城门外平台。across 是离街心几格：街心一溜磨过的安山岩多些，两侧石砖为主，破损和青苔成片。 */
    static BlockState street(int x, int z, int across, boolean dry) {
        int roll = roll(x, z, 11);
        if (across == 0) {
            return state(roll < 52 ? Blocks.POLISHED_ANDESITE : roll < 90 ? Blocks.STONE_BRICKS : Blocks.CRACKED_STONE_BRICKS);
        }
        return flags(x, z, roll, dry);
    }

    /** 大铺面门前那一片。 */
    static BlockState flags(int x, int z, boolean dry) {
        return flags(x, z, roll(x, z, 11), dry);
    }

    private static BlockState flags(int x, int z, int roll, boolean dry) {
        int patch = patch(x, z, 23);
        if (roll < 22 && patch < 40) {
            return state(Blocks.CRACKED_STONE_BRICKS);
        }
        if (roll < 26 && patch > 70 && !dry) {
            return state(Blocks.MOSSY_STONE_BRICKS);
        }
        return state(roll < 86 ? Blocks.STONE_BRICKS : roll < 95 ? Blocks.ANDESITE : Blocks.POLISHED_ANDESITE);
    }

    /** 大街两边的排水沟：一溜深色的砖。 */
    static BlockState gutter(int x, int z) {
        return state(roll(x, z, 31) < 80 ? Blocks.DEEPSLATE_TILES : Blocks.CRACKED_DEEPSLATE_TILES);
    }

    /** 横巷、夹巷和正门到街巷那几格：夯过的土路。 */
    static BlockState lane(int x, int z) {
        int roll = roll(x, z, 41);
        int patch = patch(x, z, 43);
        if (roll < 14) {
            return state(patch < 45 ? Blocks.GRAVEL : patch < 65 ? Blocks.ROOTED_DIRT : Blocks.COARSE_DIRT);
        }
        return state(roll < 86 ? Blocks.DIRT_PATH : Blocks.PACKED_MUD);
    }

    /** 屋和屋之间、屋后、镇边：踩实的土，砂土为主。 */
    static BlockState earth(int x, int z) {
        int roll = roll(x, z, 53);
        int patch = patch(x, z, 59);
        if (roll < 3) {
            return state(Blocks.GRAVEL);
        }
        if (roll < 7) {
            return state(Blocks.ROOTED_DIRT);
        }
        return state(roll < (patch < 40 ? 70 : 16) ? Blocks.PACKED_MUD : Blocks.COARSE_DIRT);
    }

    /** 挡墙隔几格砌一根石柱。 */
    private static final int PIER = 7;

    /** 台坎的挡墙，along 是顺着墙走到第几格：毛石为主，下半截长青苔，隔一段一根磨过的石柱。 */
    static BlockState wall(int x, int y, int z, int along, boolean foot, boolean dry) {
        if (Math.floorMod(along, PIER) == 0) {
            return state(Blocks.POLISHED_ANDESITE);
        }
        int roll = roll(x * 31 + y, z * 17 - y, 83);
        if (!dry && roll < (foot ? 45 : 12) && patch(x, z, 89) < 60) {
            return state(Blocks.MOSSY_COBBLESTONE);
        }
        return state(roll < 82 ? Blocks.COBBLESTONE : Blocks.STONE_BRICKS);
    }

    /** 挡墙顶上压的一道石沿。 */
    static BlockState coping(int x, int z) {
        return state(roll(x, z, 97) < 88 ? Blocks.STONE_BRICKS : Blocks.CRACKED_STONE_BRICKS);
    }

    /** 镇外往原地面过渡的几格宽。 */
    static final int FRINGE = 6;

    /** 镇外第 out 格的草皮要不要换成土：越往外越少。 */
    static boolean worn(int x, int z, int out) {
        return out <= FRINGE && (roll(x, z, 61) + patch(x, z, 67)) / 2 < 100 - 100 * out / (FRINGE + 1);
    }

    /** 过渡那几格用的土：只用草花还站得住的。 */
    static BlockState fringe(int x, int z) {
        return state(roll(x, z, 71) < 80 ? Blocks.COARSE_DIRT : Blocks.ROOTED_DIRT);
    }

    private static BlockState state(Block block) {
        return block.defaultBlockState();
    }

    /** 每格一个 0–99。 */
    private static int roll(int x, int z, int salt) {
        int h = x * 0x2F0B4C47 + z * 0x5C8E1D35 + salt * 0x1F3D5B79;
        h = (h ^ h >>> 15) * 0x2C1B3C6D;
        h = (h ^ h >>> 12) * 0x297A2D39;
        return Math.floorMod(h ^ h >>> 15, 100);
    }

    /** 四五格大小的片一个 0–99，片的边是错落的。 */
    private static int patch(int x, int z, int salt) {
        int jx = x + roll(x, z, salt + 1) % 3;
        int jz = z + roll(x, z, salt + 2) % 3;
        return roll(Math.floorDiv(jx, 5), Math.floorDiv(jz, 5), salt);
    }
}
