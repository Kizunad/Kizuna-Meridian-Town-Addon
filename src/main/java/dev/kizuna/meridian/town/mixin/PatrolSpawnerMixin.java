package dev.kizuna.meridian.town.mixin;

import dev.kizuna.meridian.town.world.TownSites;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.PatrolSpawner;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** 掠夺者巡逻队不在镇里冒出来：它不看结构的刷怪覆盖表，只在玩家身边挑暗处。从镇外走进来的不拦。 */
@Mixin(PatrolSpawner.class)
abstract class PatrolSpawnerMixin {
    @Inject(method = "spawnPatrolMember", at = @At("HEAD"), cancellable = true)
    private void meridianTown$keepOutOfTown(ServerLevel level, BlockPos pos, RandomSource random, boolean leader,
                                            CallbackInfoReturnable<Boolean> result) {
        if (TownSites.inTown(level, pos)) {
            result.setReturnValue(false);
        }
    }
}
