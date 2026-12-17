package pw.rozb.mc.threads.mixin.area;

import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.RozbThreads;
import pw.rozb.mc.threads.area.AreaBarrier;
import pw.rozb.mc.threads.area.ChunkMapTrackingGuard;
import pw.rozb.mc.threads.debugreport.DebugReporter;

/**
 * Страховка и диагностика трекера сущностей на входе {@link ChunkMap#addEntity} и {@link ChunkMap#removeEntity}.
 *
 * <p>Обычно {@code ServerLevel.EntityCallbacks} уже откладывает эти вызовы из потока области через
 * {@link AreaEntityCallbacksMixin}, но сторонние моды могут вызывать {@code ChunkMap.addEntity}/{@code removeEntity}
 * напрямую. Из рабочего потока области вызов откладывается на барьер, а из постороннего асинхронного потока —
 * логируется со стеком, чтобы можно было поймать источник повреждения {@code tracker2ChunkPos} у VMP.
 */
@Mixin(value = ChunkMap.class, priority = 500)
public abstract class AreaChunkMapTrackingMixin {
	@Shadow
	@Final
	private ServerLevel level;

	@Shadow
	protected abstract void addEntity(Entity entity);

	@Shadow
	protected abstract void removeEntity(Entity entity);

	@Inject(method = "addEntity(Lnet/minecraft/world/entity/Entity;)V", at = @At("HEAD"), cancellable = true, require = 1)
	private void rozbThreads$guardAddEntity(Entity entity, CallbackInfo ci) {
		rozbThreads$guardTracking("addEntity", entity, () -> {
			if (!entity.isRemoved()) addEntity(entity);
		}, ci);
	}

	@Inject(method = "removeEntity(Lnet/minecraft/world/entity/Entity;)V", at = @At("HEAD"), cancellable = true, require = 1)
	private void rozbThreads$guardRemoveEntity(Entity entity, CallbackInfo ci) {
		rozbThreads$guardTracking("removeEntity", entity, () -> removeEntity(entity), ci);
	}

	@Unique
	private void rozbThreads$guardTracking(String op, Entity entity, Runnable deferred, CallbackInfo ci) {
		if (AreaBarrier.worker()) {
			long n = ChunkMapTrackingGuard.nextWorkerHit();
			if (ChunkMapTrackingGuard.shouldReport(n)) {
				Throwable where = new Throwable("worker ChunkMap." + op);
				RozbThreads.LOG.warn("Прямой вызов ChunkMap.{} из потока области (мимо EntityCallbacks) для {} — откладываем до барьера",
					op, entity.getType(), where);
				DebugReporter.violation("прямой вызов ChunkMap." + op + " из потока области: " + entity.getType(), n, where);
			}
			AreaBarrier.tracking(deferred);
			ci.cancel();
			return;
		}
		if (level != null && level.getServer() != null && !level.getServer().isSameThread()) {
			long n = ChunkMapTrackingGuard.nextForeignHit();
			if (ChunkMapTrackingGuard.shouldReport(n)) {
				Throwable where = new Throwable("off-thread ChunkMap." + op);
				RozbThreads.LOG.warn("Внепотоковый вызов ChunkMap.{} из потока {} для {} (может повредить VMP tracker2ChunkPos)",
					op, Thread.currentThread().getName(), entity.getType(), where);
				DebugReporter.violation("внепотоковый вызов ChunkMap." + op + " из потока " + Thread.currentThread().getName()
					+ ": " + entity.getType(), n, where);
			}
		}
	}
}
