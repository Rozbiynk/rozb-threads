package pw.rozb.mc.threads.mixin.area;

import net.minecraft.advancements.triggers.SimpleCriterionTrigger;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.area.AreaBarrier;

import java.util.function.Predicate;

/**
 * Этап 2.2: достижения из потока области (п. 6). Срабатывание критерия выдаёт достижение —
 * сообщение в чат всем, награды, функции-команды, а игрок-получатель может стоять где угодно в мире (убийство стрелой
 * или питомцем, излеченный житель). Из потока области срабатывание целиком откладывается главному потоку на барьер.
 */
@Mixin(SimpleCriterionTrigger.class)
public abstract class AreaCriterionTriggerMixin<T extends SimpleCriterionTrigger.SimpleInstance> {
	@Shadow
	protected abstract void trigger(ServerPlayer player, Predicate<T> matcher);

	@Inject(method = "trigger", at = @At("HEAD"), cancellable = true, require = 1)
	private void rozbThreads$deferTrigger(ServerPlayer player, Predicate<T> matcher, CallbackInfo ci) {
		if (!AreaBarrier.worker()) return;
		AreaBarrier.data(() -> trigger(player, matcher));
		ci.cancel();
	}
}
