package pw.rozb.mc.threads.mixin.area;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pw.rozb.mc.threads.area.AreaNavigationGuard;
import pw.rozb.mc.threads.area.AreaPhase;

/**
 * Защита замка 3×3 в {@link PathNavigation}:
 * <ul>
 *   <li>{@code recomputePath}: мобов из внешнего кольца замка 3×3 переводит в отложенный пересчёт
 *       ({@code hasDelayedRecomputation}), чтобы {@code PathNavigationRegion} не выходил за замок 3×3;</li>
 *   <li>{@code getGroundY}: не читает блок под точкой пути, если следующая точка оказалась за замком 3×3;</li>
 *   <li>{@code isStableDestination}: не читает блок под целевой позицией, если она оказалась за замком 3×3.</li>
 * </ul>
 */
@Mixin(PathNavigation.class)
public abstract class AreaPathNavigationMixin {
	@Shadow
	@Final
	protected Mob mob;

	@Shadow
	protected boolean hasDelayedRecomputation;

	@Inject(method = "recomputePath()V", at = @At("HEAD"), cancellable = true, require = 1)
	private void rozbThreads$deferNeighborRecompute(CallbackInfo ci) {
		if (!(Thread.currentThread() instanceof AreaPhase.Worker w) || !w.inWork()) return;
		ChunkPos p = mob.chunkPosition();
		AreaNavigationGuard.RecomputeAction action = AreaNavigationGuard.recomputeAction(
			w.area(), p.x(), p.z(), w.areaSize());
		if (action == AreaNavigationGuard.RecomputeAction.RUN_NOW) return;
		if (action == AreaNavigationGuard.RecomputeAction.DEFER) {
			hasDelayedRecomputation = true;
		}
		ci.cancel();
	}

	@Inject(method = "getGroundY(Lnet/minecraft/world/phys/Vec3;)D", at = @At("HEAD"), cancellable = true, require = 1)
	private void rozbThreads$guardGroundY(Vec3 pos, CallbackInfoReturnable<Double> cir) {
		if (!(Thread.currentThread() instanceof AreaPhase.Worker w) || !w.inWork()) return;
		if (AreaNavigationGuard.canReadGroundY(w.area(), pos.x, pos.z, w.areaSize())) return;
		cir.setReturnValue(pos.y);
	}

	@Inject(method = "isStableDestination(Lnet/minecraft/core/BlockPos;)Z", at = @At("HEAD"), cancellable = true, require = 1)
	private void rozbThreads$guardStableDestination(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
		if (!(Thread.currentThread() instanceof AreaPhase.Worker w) || !w.inWork()) return;
		if (AreaNavigationGuard.canReadBlock(w.area(), pos.getX(), pos.getZ(), w.areaSize())) return;
		cir.setReturnValue(false);
	}
}
