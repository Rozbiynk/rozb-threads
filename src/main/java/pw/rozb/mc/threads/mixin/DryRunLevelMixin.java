package pw.rozb.mc.threads.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import pw.rozb.mc.threads.dryrun.DryRun;
import pw.rozb.mc.threads.dryrun.DryRunPoint;
import pw.rozb.mc.threads.dryrun.DryRunRecorder;
import pw.rozb.mc.threads.dryrun.DryRunWorld;

/**
 * Сухой прогон: фаза блок-сущностей ({@code Level.tickBlockEntities} целиком — с обходом списка, проверками Lithium и
 * усыплёнными тикерами) и конец фазы сущностей. Сами тикеры меряет {@code DryRunBlockEntityMixin}.
 */
@Mixin(Level.class)
public abstract class DryRunLevelMixin {
	@WrapMethod(method = "tickBlockEntities()V", require = 0)
	private void rozbThreads$dryRunBlockEntities(Operation<Void> original) {
		DryRunRecorder r = DryRun.REC;
		if (!r.on || !((Object) this instanceof DryRunWorld dw)) {
			original.call();
			return;
		}
		int w = dw.rozbThreads$dryRunWorld();
		long t = r.now();
		r.entitiesEnd(w, t);
		try {
			original.call();
		} finally {
			r.phase(w, DryRunPoint.BLOCK_ENTITIES, r.now() - t);
		}
	}
}
