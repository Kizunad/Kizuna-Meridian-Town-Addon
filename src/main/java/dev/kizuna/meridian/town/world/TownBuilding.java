package dev.kizuna.meridian.town.world;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.kizuna.meridian.decor.prop.PropPlacement;
import dev.kizuna.meridian.town.layout.TownLayout;
import dev.kizuna.meridian.wildhouses.world.HousePiece;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.Identifier;

/**
 * 结构 JSON 里的一类建筑。模板 nbt 照建筑工具导出的原样进仓、一格不改；正门朝向、功能点和摆件写在这张表里
 * （由 scripts/import-buildings.py 从旁挂的 anchors.json 抄进来），坐标都是模板坐标，写脚所在的那一格。
 */
public record TownBuilding(String id, TownLayout.Place place, int min, int max, int weight, List<Model> models) {
    private static final Codec<TownLayout.Place> PLACE = Codec.STRING.xmap(
            name -> TownLayout.Place.valueOf(name.toUpperCase(Locale.ROOT)), place -> place.name().toLowerCase(Locale.ROOT));
    public static final Codec<TownBuilding> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.fieldOf("id").forGetter(TownBuilding::id),
            PLACE.fieldOf("place").forGetter(TownBuilding::place),
            Codec.INT.optionalFieldOf("min", 0).forGetter(TownBuilding::min),
            Codec.INT.optionalFieldOf("max", 1).forGetter(TownBuilding::max),
            Codec.INT.optionalFieldOf("weight", 0).forGetter(TownBuilding::weight),
            Model.CODEC.listOf(1, 16).fieldOf("models").forGetter(TownBuilding::models)
    ).apply(instance, TownBuilding::new));

    /** 功能点「正门」：门板里侧、进门站的那一格。 */
    public static final String DOOR = "door";

    /**
     * 一个样子：一份模板。
     * @param size    模板尺寸（布局在工作线程上只看它，不为排布局去读模板）
     * @param front   正门在模板里朝哪边
     * @param anchors 功能点名字 → 模板坐标
     * @param signs   牌子上的字：模板坐标 → 从上往下几行
     * @param props   屋里屋外摆的摆件，模板坐标
     * @param water   临水的才有：哪一片是水、哪几根桩接到水底
     */
    public record Model(Identifier template, Vec3i size, Direction front, int weight, Map<String, List<BlockPos>> anchors, List<Sign> signs,
                        List<PropPlacement> props, Optional<HousePiece.Water> water) {
        public static final Codec<Model> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Identifier.CODEC.fieldOf("template").forGetter(Model::template),
                Vec3i.CODEC.fieldOf("size").forGetter(Model::size),
                Direction.CODEC.optionalFieldOf("front", Direction.NORTH).forGetter(Model::front),
                Codec.INT.optionalFieldOf("weight", 1).forGetter(Model::weight),
                Codec.unboundedMap(Codec.STRING, BlockPos.CODEC.listOf()).optionalFieldOf("anchors", Map.of()).forGetter(Model::anchors),
                Sign.CODEC.listOf().optionalFieldOf("signs", List.of()).forGetter(Model::signs),
                PropPlacement.CODEC.listOf().optionalFieldOf("props", List.of()).forGetter(Model::props),
                HousePiece.Water.CODEC.optionalFieldOf("water").forGetter(Model::water)
        ).apply(instance, Model::new));

        /** 正门那一格；没有门的（牌坊、街灯）为空。 */
        public Optional<BlockPos> door() {
            return anchors.getOrDefault(DOOR, List.of()).stream().findFirst();
        }

        /** 门面宽、进深。 */
        TownLayout.Variant variant() {
            boolean sideways = front.getAxis() == Direction.Axis.X;
            return new TownLayout.Variant(template.toString(), sideways ? size.getZ() : size.getX(),
                    sideways ? size.getX() : size.getZ(), weight);
        }
    }

    /** 一块牌子：哪一格、写什么。 */
    public record Sign(BlockPos at, List<String> lines) {
        static final Codec<Sign> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                BlockPos.CODEC.fieldOf("at").forGetter(Sign::at),
                Codec.STRING.listOf(1, 4).fieldOf("lines").forGetter(Sign::lines)
        ).apply(instance, Sign::new));
    }

    /** 头一版一百九十二格的镇用的样子。带摆件的民居是后来添的，地块更深，只进五百格的镇；老存档里没落完的镇照旧。 */
    TownLayout.Kind kind() {
        return new TownLayout.Kind(id, place, min, max, weight, models.stream().filter(model -> model.props().isEmpty()).map(Model::variant).toList());
    }

    Optional<Model> model(String template) {
        return models.stream().filter(model -> model.template().toString().equals(template)).findFirst();
    }
}
