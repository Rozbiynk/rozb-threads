package pw.rozb.mc.threads.mixin.area;

import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.area.AreaBarrier;

/**
 * Этап 2.2: появление и исчезновение сущности из потока области (п. 3). Колбэки мира трогают
 * общие на мир структуры — трекер ({@code ChunkMap.entityMap}, структуры VMP), табло, маяки локатора, список мобов с
 * путём, слушателей игровых событий, а в них стоят обработчики чужих модов (события Fabric API {@code ENTITY_LOAD} и
 * {@code ENTITY_UNLOAD}). Из потока области вызов целиком откладывается до барьера и исполняется главным потоком.
 * Начало отслеживания сущности, которая успела умереть в той же фазе, пропускается.
 */
// приоритет ниже обычного: наш HEAD должен стоять раньше чужих (ENTITY_UNLOAD Fabric API тоже стоит в HEAD)
@Mixin(targets = "net.minecraft.server.level.ServerLevel$EntityCallbacks", priority = 500)
public abstract class AreaEntityCallbacksMixin {
	@Shadow
	public abstract void onCreated(Entity entity);

	@Shadow
	public abstract void onDestroyed(Entity entity);

	@Shadow
	public abstract void onTrackingStart(Entity entity);

	@Shadow
	public abstract void onTrackingEnd(Entity entity);

	@Shadow
	public abstract void onSectionChange(Entity entity);

	@Inject(method = "onCreated(Lnet/minecraft/world/entity/Entity;)V", at = @At("HEAD"), cancellable = true, require = 1)
	private void rozbThreads$deferCreated(Entity entity, CallbackInfo ci) {
		if (!AreaBarrier.worker()) return;
		AreaBarrier.tracking(() -> onCreated(entity));
		ci.cancel();
	}

	@Inject(method = "onDestroyed(Lnet/minecraft/world/entity/Entity;)V", at = @At("HEAD"), cancellable = true, require = 1)
	private void rozbThreads$deferDestroyed(Entity entity, CallbackInfo ci) {
		if (!AreaBarrier.worker()) return;
		AreaBarrier.tracking(() -> onDestroyed(entity));
		ci.cancel();
	}

	@Inject(method = "onTrackingStart(Lnet/minecraft/world/entity/Entity;)V", at = @At("HEAD"), cancellable = true, require = 1)
	private void rozbThreads$deferTrackingStart(Entity entity, CallbackInfo ci) {
		if (!AreaBarrier.worker()) return;
		AreaBarrier.tracking(() -> {
			if (!entity.isRemoved()) onTrackingStart(entity);
		});
		ci.cancel();
	}

	@Inject(method = "onTrackingEnd(Lnet/minecraft/world/entity/Entity;)V", at = @At("HEAD"), cancellable = true, require = 1)
	private void rozbThreads$deferTrackingEnd(Entity entity, CallbackInfo ci) {
		if (!AreaBarrier.worker()) return;
		AreaBarrier.tracking(() -> onTrackingEnd(entity));
		ci.cancel();
	}

	@Inject(method = "onSectionChange(Lnet/minecraft/world/entity/Entity;)V", at = @At("HEAD"), cancellable = true, require = 1)
	private void rozbThreads$deferSectionChange(Entity entity, CallbackInfo ci) {
		if (!AreaBarrier.worker()) return;
		AreaBarrier.tracking(() -> onSectionChange(entity));
		ci.cancel();
	}
}
