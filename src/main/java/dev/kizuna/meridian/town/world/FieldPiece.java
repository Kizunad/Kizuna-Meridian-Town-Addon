package dev.kizuna.meridian.town.world;

import dev.kizuna.meridian.town.TownMod;
import dev.kizuna.meridian.town.layout.RuralLayout;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.FarmlandBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;

/**
 * 庄子的一块田：整成一个平面，外圈是长草的田埂，当中一条水沟，两边各四垄，沟水都浇得到。
 * 沟的四面、底下都由这一块自己填实，水不往外淌。
 */
public final class FieldPiece extends StructurePiece {
    /** 庄稼最高一格，再留一格走动。 */
    private static final int HEIGHT = 2;
    /** 地面低了最多垫几格。 */
    private static final int FILL = 8;
    private static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
    private static final Block[] CROPS = {Blocks.WHEAT, Blocks.BEETROOTS, Blocks.WHEAT, Blocks.CARROTS};
    private final boolean alongX;
    private final int crop;

    FieldPiece(RuralLayout.Field field) {
        super(TownMod.FIELD, 0, new BoundingBox(field.minX(), field.y(), field.minZ(), field.maxX(), field.y() + HEIGHT, field.maxZ()));
        this.alongX = field.alongX();
        this.crop = field.crop();
    }

    public FieldPiece(CompoundTag tag) {
        super(TownMod.FIELD, tag);
        this.alongX = tag.getBooleanOr("AlongX", true);
        this.crop = tag.getIntOr("Crop", 0);
    }

    @Override
    protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
        tag.putBoolean("AlongX", alongX);
        tag.putInt("Crop", crop);
    }

    /** 下地的口子：长边田埂正中，站人的那一格。 */
    BlockPos entrance() {
        return new BlockPos(alongX ? (boundingBox.minX() + boundingBox.maxX()) / 2 : boundingBox.minX(), boundingBox.minY() + 1,
                alongX ? boundingBox.minZ() : (boundingBox.minZ() + boundingBox.maxZ()) / 2);
    }

    boolean alongX() {
        return alongX;
    }

    @Override
    public void postProcess(WorldGenLevel level, StructureManager structureManager, ChunkGenerator generator, RandomSource random,
                            BoundingBox chunkBB, ChunkPos chunkPos, BlockPos referencePos) {
        int floor = boundingBox.minY();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = Math.max(boundingBox.minX(), chunkBB.minX()); x <= Math.min(boundingBox.maxX(), chunkBB.maxX()); x++) {
            for (int z = Math.max(boundingBox.minZ(), chunkBB.minZ()); z <= Math.min(boundingBox.maxZ(), chunkBB.maxZ()); z++) {
                clear(level, pos, x, floor, z);
                for (int y = floor - 1; y > floor - FILL && y > level.getMinY() && soft(level.getBlockState(pos.set(x, y, z))); y--) {
                    level.setBlock(pos, Blocks.DIRT.defaultBlockState(), FLAGS);
                }
                plant(level, pos, x, floor, z);
            }
        }
    }

    /** 地面以上的土、草和树干清掉，树冠从上往下一起去；碰到别家的东西就停。 */
    private static void clear(WorldGenLevel level, BlockPos.MutableBlockPos pos, int x, int floor, int z) {
        for (int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z); y > floor; y--) {
            BlockState state = level.getBlockState(pos.set(x, y, z));
            if (!state.isAir() && (soft(state) || state.is(BlockTags.LOGS) || state.is(BlockTags.SUBSTRATE_OVERWORLD) || state.is(BlockTags.SAND)
                    || state.is(BlockTags.BASE_STONE_OVERWORLD) || state.is(Blocks.GRAVEL))) {
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), FLAGS);
            }
        }
    }

    private static boolean soft(BlockState state) {
        return state.isAir() || state.liquid() || state.canBeReplaced() || state.is(BlockTags.LEAVES) && !state.getValue(LeavesBlock.PERSISTENT);
    }

    private void plant(WorldGenLevel level, BlockPos.MutableBlockPos pos, int x, int floor, int z) {
        int along = alongX ? x - boundingBox.minX() : z - boundingBox.minZ();
        int across = alongX ? z - boundingBox.minZ() : x - boundingBox.minX();
        int length = alongX ? boundingBox.getXSpan() : boundingBox.getZSpan();
        int width = alongX ? boundingBox.getZSpan() : boundingBox.getXSpan();
        if (along == 0 || across == 0 || along == length - 1 || across == width - 1) {
            level.setBlock(pos.set(x, floor, z), Blocks.GRASS_BLOCK.defaultBlockState(), FLAGS);
            return;
        }
        if (across == width / 2) {
            level.setBlock(pos.set(x, floor, z), Blocks.WATER.defaultBlockState(), FLAGS);
            return;
        }
        level.setBlock(pos.set(x, floor, z), Blocks.FARMLAND.defaultBlockState().setValue(FarmlandBlock.MOISTURE, FarmlandBlock.MAX_MOISTURE), FLAGS);
        CropBlock plant = (CropBlock) CROPS[Math.floorMod(crop, CROPS.length)];
        // 同一块田一道种下的，长势差不多，只有高矮参差。
        int ripe = plant.getMaxAge() - Math.floorMod(crop / CROPS.length + boundingBox.minX(), 3);
        int behind = Math.floorMod(Mth.getSeed(x, 0, z) >> 16, 3) == 0 ? 1 : 0;
        level.setBlock(pos.set(x, floor + 1, z), plant.getStateForAge(Math.max(0, ripe - behind)), FLAGS);
    }
}
