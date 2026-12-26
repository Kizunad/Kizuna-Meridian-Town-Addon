package dev.kizuna.meridian.town.api;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.kizuna.meridian.town.world.TownSites;
import dev.kizuna.meridian.wildhouses.api.WildSettlement;
import java.util.Locale;
import java.util.Optional;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.StringRepresentable;

/**
 * 一座镇的脾性：什么类型、什么风格、多少年头、富不富、太不太平、谁说了算。镇址挑定时定下，随存档存，别的模组用 {@link #of} 读。
 *
 * @param layout 按第几版排布落的镇；排布算法换新版时加一，已经落下的镇照存着的这版认
 * @param name   镇名；还没起名的为空
 * @param wealth 富裕，1–5
 * @param order  治安，1–5
 */
public record TownTraits(int layout, Optional<String> name, Type type, Style style, Age age, int wealth, int order, Power power) {
    public static final int LOWEST = 1;
    public static final int HIGHEST = 5;
    private static final Codec<Integer> GRADE = Codec.intRange(LOWEST, HIGHEST);

    /** 逐项写全、不设缺省：缺省值日后一改，老存档里的镇就跟着变了。 */
    public static final Codec<TownTraits> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.INT.fieldOf("layout").forGetter(TownTraits::layout),
            Codec.STRING.optionalFieldOf("name").forGetter(TownTraits::name),
            Type.CODEC.fieldOf("type").forGetter(TownTraits::type),
            Style.CODEC.fieldOf("style").forGetter(TownTraits::style),
            Age.CODEC.fieldOf("age").forGetter(TownTraits::age),
            GRADE.fieldOf("wealth").forGetter(TownTraits::wealth),
            GRADE.fieldOf("order").forGetter(TownTraits::order),
            Power.CODEC.fieldOf("power").forGetter(TownTraits::power)
    ).apply(instance, TownTraits::new));

    /** 第一版的镇一律这样：寻常的商埠小镇，镖局主导。 */
    public static final TownTraits FIRST = new TownTraits(1, Optional.of("青石镇"), Type.SMALL_TOWN, Style.TRADE, Age.SETTLED, 3, 3, Power.ESCORT);

    /** 这座聚落的脾性；不是江湖城镇的为空。主线程上调。 */
    public static Optional<TownTraits> of(ServerLevel level, WildSettlement settlement) {
        // 起名之前落下的镇存着空名，照第一版的镇名补上。
        return TownSites.traits(level, settlement).map(traits -> traits.name().isPresent() ? traits
                : new TownTraits(traits.layout(), FIRST.name(), traits.type(), traits.style(), traits.age(), traits.wealth(), traits.order(), traits.power()));
    }

    /** 类型：小镇、中型、大型、都城、边防城。 */
    public enum Type implements StringRepresentable {
        SMALL_TOWN, TOWN, CITY, CAPITAL, FORTRESS;
        public static final Codec<Type> CODEC = StringRepresentable.fromEnum(Type::values);

        @Override
        public String getSerializedName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** 风格：商埠、边防、水乡、山城、绿洲。 */
    public enum Style implements StringRepresentable {
        TRADE, FRONTIER, WATERSIDE, MOUNTAIN, OASIS;
        public static final Codec<Style> CODEC = StringRepresentable.fromEnum(Style::values);

        @Override
        public String getSerializedName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** 年头：新镇、寻常、老镇。 */
    public enum Age implements StringRepresentable {
        NEW, SETTLED, OLD;
        public static final Codec<Age> CODEC = StringRepresentable.fromEnum(Age::values);

        @Override
        public String getSerializedName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** 主导的一方：官府、镖局、帮派、门派下院、大族、边军。 */
    public enum Power implements StringRepresentable {
        COURT, ESCORT, GANG, SECT, CLAN, GARRISON;
        public static final Codec<Power> CODEC = StringRepresentable.fromEnum(Power::values);

        @Override
        public String getSerializedName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }
}
