package dev.kizuna.meridian.town.world;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;

/** 门楣上的字号：模板里只挂牌子，店名、镇名写在结构 JSON 里，屋子落地时写上去。 */
final class TownSigns {
    private TownSigns() {
    }

    /** 正面写成 lines（不足四行的留空），深色木牌上用发亮的黄字，上蜡不让改。那一格不是告示牌就不动。 */
    static void write(WorldGenLevel level, BlockPos at, List<String> lines) {
        if (!(level.getBlockEntity(at) instanceof SignBlockEntity sign)) {
            return;
        }
        SignText front = new SignText().setColor(DyeColor.YELLOW).setHasGlowingText(true);
        for (int i = 0; i < lines.size(); i++) {
            front = front.setMessage(i, Component.literal(lines.get(i)));
        }
        // 区块生成里方块实体还没有所属的世界，改字的方法会去通知客户端而空指针，所以走存档数据重载。
        TagValueOutput out = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level.registryAccess());
        sign.saveWithoutMetadata(out);
        out.store("front_text", SignText.DIRECT_CODEC, front);
        out.putBoolean("is_waxed", true);
        sign.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), out.buildResult()));
        sign.setChanged();
    }
}
