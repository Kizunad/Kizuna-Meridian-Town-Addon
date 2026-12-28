package dev.kizuna.meridian.town;

import dev.kizuna.meridian.roads.api.RoadTowns;
import dev.kizuna.meridian.story.api.JianghuSites;
import dev.kizuna.meridian.town.layout.TownTerrace;
import dev.kizuna.meridian.town.world.FieldPiece;
import dev.kizuna.meridian.town.world.RuralStructure;
import dev.kizuna.meridian.town.world.TownGround;
import dev.kizuna.meridian.town.world.TownLamp;
import dev.kizuna.meridian.town.world.TownMark;
import dev.kizuna.meridian.town.world.TownSites;
import dev.kizuna.meridian.town.world.TownStructure;
import dev.kizuna.meridian.town.world.TownSweep;
import dev.kizuna.meridian.wildhouses.api.WildWorldgen;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType;

/** 江湖城镇：结构登记，接进野外房屋（镇址台账、避让、清树、模板预读）和铺路（官道接城门、榜文报镇讯）。 */
public final class TownMod implements ModInitializer {
    public static final String MOD_ID = "meridian_town";
    public static final StructureType<TownStructure> TOWN =
            Registry.register(BuiltInRegistries.STRUCTURE_TYPE, id("town"), () -> TownStructure.CODEC);
    public static final StructureType<RuralStructure> RURAL =
            Registry.register(BuiltInRegistries.STRUCTURE_TYPE, id("rural_hamlet"), () -> RuralStructure.CODEC);
    public static final StructurePieceType FIELD = Registry.register(BuiltInRegistries.STRUCTURE_PIECE, id("field"),
            (StructurePieceType.ContextlessType) FieldPiece::new);
    public static final StructurePieceType MARK = Registry.register(BuiltInRegistries.STRUCTURE_PIECE, id("town_mark"),
            (StructurePieceType.ContextlessType) TownMark::new);
    public static final StructurePieceType GROUND = Registry.register(BuiltInRegistries.STRUCTURE_PIECE, id("town_ground"),
            (StructurePieceType.ContextlessType) TownGround::new);
    public static final StructurePieceType LAMP = Registry.register(BuiltInRegistries.STRUCTURE_PIECE, id("town_lamp"),
            (StructurePieceType.StructureTemplateType) TownLamp::new);
    /** 柴家村、驿站离镇的候选点至少这么多区块：镇半边 6 区块，加外圈和村子自己的半径。 */
    private static final int KEEP_CLEAR = 12;
    /** 庄子离柴家村、驿站、镇，野外地点离庄子，都至少这么多区块：庄子半边不到 5 区块。 */
    private static final int KEEP_CLEAR_OF_HAMLETS = 8;
    /** 隔多少刻看一眼镇址挑定没有。 */
    private static final int SAVE_INTERVAL = 100;
    /** 路标、榜文上的镇名。 */
    private static final String NAME = "青石镇";

    public static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(MOD_ID, path);
    }

    @Override
    public void onInitialize() {
        WildWorldgen.registerSites(TownStructure.KIND, new TownSites());
        WildWorldgen.keepClear(TownStructure.SET, KEEP_CLEAR);
        WildWorldgen.keepClear(RuralStructure.SET, KEEP_CLEAR_OF_HAMLETS);
        WildWorldgen.giveWay(RuralStructure.SET);
        // 镇里和镇外接坡那一圈的树整棵清：整地削掉了树干的，树冠不留在半空。
        WildWorldgen.clearTrees(TownStructure.KIND, TownTerrace.RING);
        WildWorldgen.preloadTemplates(MOD_ID);
        JianghuSites.keepClear(TownSites::claim);
        // 本仓同时依赖剧情和野外房屋，两边互相认不得，让野外地点避开剧情场地由这里接。
        WildWorldgen.reserve((seed, bounds) -> TownSites.onStory(JianghuSites.snapshot(), bounds));
        RoadTowns.register(TownStructure.SET, TownStructure.KIND, NAME);
        ServerLevelEvents.LOAD.register((server, level) -> TownSites.load(level));
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (server.getTickCount() % SAVE_INTERVAL == 0) {
                TownSites.save(server.overworld());
            }
            TownSweep.tick(server.overworld());
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> TownSites.save(server.overworld()));
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            TownSites.forget();
            TownSweep.forget();
        });
    }
}
