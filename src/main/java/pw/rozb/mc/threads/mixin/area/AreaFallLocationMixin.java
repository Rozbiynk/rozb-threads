package pw.rozb.mc.threads.mixin.area;

import net.minecraft.core.BlockPos;
import net.minecraft.world.damagesource.FallLocation;
import net.minecraft.world.entity.LivingEntity;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pw.rozb.mc.threads.area.AreaNavigationGuard;
import pw.rozb.mc.threads.area.AreaPhase;

import java.util.Optional;

/**
 * Защита замка 3×3 в {@link FallLocation#getCurrentFallLocation}: если {@code lastClimbablePos} сущности (например,
 * игрока после телепорта или удара мобом) лежит за пределами замка 3×3 потока области, чанк не читается — возвращается
 * ванильный запасной вариант {@link FallLocation#OTHER_CLIMBABLE}.
 */
@Mixin(FallLocation.class)
public abstract class AreaFallLocationMixin {
	@Inject(method = "getCurrentFallLocation(Lnet/minecraft/world/entity/LivingEntity;)Lnet/minecraft/world/damagesource/FallLocation;",
		at = @At("HEAD"), cancellable = true, require = 1)
	private static void rozbThreads$guardLastClimbable(LivingEntity entity, CallbackInfoReturnable<@Nullable FallLocation> cir) {
		if (!(Thread.currentThread() instanceof AreaPhase.Worker w) || !w.inWork()) return;
		Optional<BlockPos> last = entity.getLastClimbablePos();
		if (last.isEmpty()) return;
		BlockPos pos = last.get();
		if (AreaNavigationGuard.canReadBlock(w.area(), pos.getX(), pos.getZ(), w.areaSize())) return;
		cir.setReturnValue(FallLocation.OTHER_CLIMBABLE);
	}
}
