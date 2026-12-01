package pw.rozb.mc.threads.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import pw.rozb.mc.threads.dryrun.DryRun;
import pw.rozb.mc.threads.dryrun.DryRunMc;
import pw.rozb.mc.threads.dryrun.DryRunPoint;
import pw.rozb.mc.threads.dryrun.DryRunRecorder;

/**
 * Сухой прогон: фаза трекера сущностей ({@code ChunkMap.tick()} без аргументов). Метод целиком заменяет VMP
 * ({@code @Overwrite}), Async оборачивает его своим {@code @WrapMethod}; наша обёртка меряет то, что в итоге стоит в
 * методе. В области трекер не уходит — это этап 1.
 */
@Mixin(ChunkMap.class)
public abstract class DryRunChunkMapMixin {
	@Shadow
	@Final
	ServerLevel level;

	@WrapMethod(method = "tick()V", require = 0)
	private void rozbThreads$dryRunTracker(Operation<Void> original) {
		DryRunRecorder r = DryRun.REC;
		if (!r.on) {
			original.call();
			return;
		}
		long t = r.now();
		int ph = r.phaseEnter(DryRunRecorder.PHASE_TRACKER);
		try {
			original.call();
		} finally {
			r.phaseExit(ph);
			r.phase(DryRunMc.world(level), DryRunPoint.TRACKER, r.now() - t);
		}
	}
}
