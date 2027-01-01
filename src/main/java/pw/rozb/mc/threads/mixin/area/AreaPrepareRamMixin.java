package pw.rozb.mc.threads.mixin.area;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.behavior.PrepareRamNearestTarget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pw.rozb.mc.threads.area.AreaNavigationGuard;
import pw.rozb.mc.threads.area.AreaPhase;

/**
 * Защита замка 3×3 в {@link PrepareRamNearestTarget#isWalkableBlock}: внутри вызываются {@code isStableDestination}
 * и {@code WalkNodeEvaluator.getPathTypeStatic}, который обходит соседей {@code x ± 1, z ± 1}. Если позиция у границы
 * замка 3×3 и окрестность выходит за его пределы, блок считается непроходимым.
 */
@Mixin(PrepareRamNearestTarget.class)
public abstract class AreaPrepareRamMixin {
	@Inject(method = "isWalkableBlock(Lnet/minecraft/world/entity/PathfinderMob;Lnet/minecraft/core/BlockPos;)Z",
		at = @At("HEAD"), cancellable = true, require = 1)
	private void rozbThreads$guardWalkable(PathfinderMob mob, BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
		if (!(Thread.currentThread() instanceof AreaPhase.Worker w) || !w.inWork()) return;
		if (AreaNavigationGuard.canReadBlockWithNeighbors(w.area(), pos.getX(), pos.getZ(), w.areaSize())) return;
		cir.setReturnValue(false);
	}
}
