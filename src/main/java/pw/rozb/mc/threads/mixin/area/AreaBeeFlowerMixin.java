package pw.rozb.mc.threads.mixin.area;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.entity.animal.bee.Bee;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.area.AreaBarrier;
import pw.rozb.mc.threads.area.AreaGrid;
import pw.rozb.mc.threads.area.AreaPhase;
import pw.rozb.mc.threads.area.AreaRuntime;

/**
 * Этап 2.2: пчела раз в 20–40 тиков проверяет, что запомненный цветок на месте, — читает блок в его чанке без проверки
 * расстояния (нарушение замка, замеченное на рабочем сервере). Пчелу могли увести или
 * унести от цветка, и он оказывается дальше замка 3×3 её области. Тогда проверка откладывается главному потоку на
 * барьер; срок следующей проверки ставится сразу, как в ванили. Если до барьера пчела запомнила другой цветок или
 * исчезла, отложенная проверка не применяется. Улей пчела читает только в пределах 48 блоков — это внутри замка.
 */
@Mixin(targets = "net.minecraft.world.entity.animal.bee.Bee$ValidateFlowerGoal")
public abstract class AreaBeeFlowerMixin {
	@Shadow
	@Final
	Bee this$0;

	@Shadow
	private long lastValidateTick;

	@Inject(method = "start", at = @At("HEAD"), cancellable = true, require = 1)
	private void rozbThreads$deferFlowerCheck(CallbackInfo ci) {
		if (!(Thread.currentThread() instanceof AreaPhase.Worker w) || !w.inWork()) return;
		Bee bee = this$0;
		BlockPos flower = bee.getSavedFlowerPos();
		if (flower == null) return;
		int cx = SectionPos.blockToSectionCoord(flower.getX()), cz = SectionPos.blockToSectionCoord(flower.getZ());
		if (AreaGrid.owns(w.area(), cx, cz, AreaRuntime.areaSize())) return;
		AreaBarrier.world(() -> {
			if (bee.isRemoved() || bee.getSavedFlowerPos() != flower) return;
			Level level = bee.level();
			if (level.isLoaded(flower) && !Bee.attractsBees(level.getBlockState(flower))) {
				((AreaBeeAccess) bee).rozbThreads$dropFlower();
			}
		});
		lastValidateTick = bee.level().getGameTime();
		ci.cancel();
	}
}
