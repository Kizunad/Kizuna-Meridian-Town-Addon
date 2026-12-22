package dev.kizuna.meridian.town.world;

import dev.kizuna.meridian.town.TownMod;
import dev.kizuna.meridian.town.layout.TownLayout;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;

/**
 * 镇的整片占地：不落任何方块，只记镇西北角和镇心地面高，登记聚落时据此算城门；它的范围就是整座镇，
 * 路网、别的结构按它避让。
 */
public final class TownMark extends StructurePiece {
    private final BlockPos origin;

    /** origin 的 y 是镇心十字口的地面高；包围盒从最低一级台面下 4 格到最高一级上 12 格。 */
    TownMark(BlockPos origin, int lowest, int highest) {
        super(TownMod.MARK, 0, new BoundingBox(origin.getX(), lowest - 4, origin.getZ(),
                origin.getX() + TownLayout.SIDE - 1, highest + 12, origin.getZ() + TownLayout.SIDE - 1));
        this.origin = origin;
    }

    public TownMark(CompoundTag tag) {
        super(TownMod.MARK, tag);
        this.origin = tag.read("Origin", BlockPos.CODEC).orElse(BlockPos.ZERO);
    }

    BlockPos origin() {
        return origin;
    }

    @Override
    protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
        tag.store("Origin", BlockPos.CODEC, origin);
    }

    @Override
    public void postProcess(WorldGenLevel level, StructureManager structureManager, ChunkGenerator generator, RandomSource random,
                            BoundingBox chunkBB, ChunkPos chunkPos, BlockPos referencePos) {
        // 不落方块。
    }
}
