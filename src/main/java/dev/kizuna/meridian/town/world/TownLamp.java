package dev.kizuna.meridian.town.world;

import dev.kizuna.meridian.town.TownMod;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.TemplateStructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockIgnoreProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;

/**
 * 一盏灯。模板里只有灯柱那一格落地，其余都悬着，所以不当屋子落：屋子会把整片占地垫平铺草、削高，
 * 灯脚边高低不一的街沿和台坎就成了一块块草墩。这里只放灯自己的方块，四周照原样；柱脚那格地面已经整过，是实的。
 */
public final class TownLamp extends TemplateStructurePiece {
    private final String name;

    TownLamp(StructureTemplateManager templates, Identifier template, String name, BlockPos at, Rotation rotation) {
        super(TownMod.LAMP, 0, templates, template, template.toString(), settings(rotation), at);
        this.name = name;
    }

    public TownLamp(StructureTemplateManager templates, CompoundTag tag) {
        super(TownMod.LAMP, tag, templates, id -> settings(Rotation.values()[Math.floorMod(tag.getIntOr("Rot", 0), Rotation.values().length)]));
        this.name = tag.getStringOr("Name", "");
    }

    private static StructurePlaceSettings settings(Rotation rotation) {
        return new StructurePlaceSettings().setRotation(rotation).setMirror(Mirror.NONE).setKnownShape(true)
                .addProcessor(BlockIgnoreProcessor.STRUCTURE_AND_AIR);
    }

    /** 哪类灯，同类第二盏起带编号。 */
    public String name() {
        return name;
    }

    @Override
    protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
        super.addAdditionalSaveData(context, tag);
        tag.putString("Name", name);
        tag.putInt("Rot", placeSettings.getRotation().ordinal());
    }

    @Override
    protected void handleDataMarker(String marker, BlockPos pos, ServerLevelAccessor level, RandomSource random, BoundingBox area) {
        // 灯上没有标记。
    }
}
