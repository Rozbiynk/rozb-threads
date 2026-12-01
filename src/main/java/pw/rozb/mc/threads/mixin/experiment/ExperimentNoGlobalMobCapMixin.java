package pw.rozb.mc.threads.mixin.experiment;

import net.minecraft.world.entity.MobCategory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Опыт для тестового сервера, не для рабочего: общий лимит мобов мира выключен, остаётся только лимит на игрока. Так выглядит центр толпы
 * на этапе 2 (лимит области — полный ванильный лимит мира, в одной области он не достигается). Ставится
 * только со свойством JVM {@code -Drozb.threads.experiment.noGlobalMobCap=true}.
 */
@Mixin(targets = "net.minecraft.world.level.NaturalSpawner$SpawnState")
public abstract class ExperimentNoGlobalMobCapMixin {
	@Inject(method = "canSpawnForCategoryGlobal", at = @At("HEAD"), cancellable = true, require = 1)
	private void rozbThreads$noGlobalCap(MobCategory category, CallbackInfoReturnable<Boolean> cir) {
		cir.setReturnValue(true);
	}
}
