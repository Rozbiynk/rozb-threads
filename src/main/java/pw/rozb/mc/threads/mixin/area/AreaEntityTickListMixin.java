package pw.rozb.mc.threads.mixin.area;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityTickList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.area.AreaBarrier;

/**
 * Этап 2.2: состав списка тика сущностей в фазе областей не меняется.
 * Добавление и удаление из потока области откладываются до барьера: новая сущность в тике своего
 * появления не тикает и в ваниле, удалённую пропускает проверка {@code isRemoved} перед тиком.
 */
@Mixin(value = EntityTickList.class, priority = 500)
public abstract class AreaEntityTickListMixin {
	@Shadow
	public abstract void add(Entity entity);

	@Shadow
	public abstract void remove(Entity entity);

	@Inject(method = "add", at = @At("HEAD"), cancellable = true, require = 1)
	private void rozbThreads$deferAdd(Entity entity, CallbackInfo ci) {
		if (!AreaBarrier.worker()) return;
		AreaBarrier.tickList(() -> add(entity));
		ci.cancel();
	}

	@Inject(method = "remove", at = @At("HEAD"), cancellable = true, require = 1)
	private void rozbThreads$deferRemove(Entity entity, CallbackInfo ci) {
		if (!AreaBarrier.worker()) return;
		AreaBarrier.tickList(() -> remove(entity));
		ci.cancel();
	}
}
