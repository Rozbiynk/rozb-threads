package pw.rozb.mc.threads.mixin.tracker;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.ChunkMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import pw.rozb.mc.threads.tracker.TrackerHost;
import pw.rozb.mc.threads.tracker.TrackerPhase;
import pw.rozb.mc.threads.tracker.TrackerRuntime;

/**
 * Этап 1: точка фазы трекера. VMP заменяет {@code ChunkMap.tick()} ({@code @Overwrite}) вызовом
 * {@code NearbyEntityTracking.tick(DistanceManager)} в {@code try/catch Throwable}; фаза целиком идёт на главном
 * потоке. Обёртка — именно {@code tick(DistanceManager)}, а не закрытый {@code tick0()}: {@code tick0} VMP ещё зовёт
 * синхронно из {@code removeEntityTracker} при выходе игрока, и тот вызов должен остаться исходным.
 *
 * <p>Ставится только при {@code stages.tracker = true} ({@code ThreadsMixinPlugin}); без VMP — молча пропускается
 * ({@code @Pseudo}), в сводке «VMP не найден». Что делать на тике (параллельно, исходным путём, исходным путём в обход
 * зависших трекеров), решает {@link TrackerRuntime}.
 */
@Pseudo
@Mixin(targets = "com.ishland.vmp.common.playerwatching.NearbyEntityTracking")
public abstract class TrackerNearbyMixin implements TrackerHost {
	@Unique
	private TrackerPhase rozbThreads$phase;

	@WrapMethod(method = "tick(Lnet/minecraft/server/level/ChunkMap$DistanceManager;)V", require = 0)
	private void rozbThreads$trackerTick(ChunkMap.DistanceManager dm, Operation<Void> original) {
		TrackerRuntime.tick(this, dm, () -> original.call(dm));
	}

	@Override
	public TrackerPhase rozbThreads$phase() {
		return rozbThreads$phase;
	}

	@Override
	public void rozbThreads$phase(TrackerPhase p) {
		rozbThreads$phase = p;
	}
}
