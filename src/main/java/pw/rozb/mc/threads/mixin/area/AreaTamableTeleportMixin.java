package pw.rozb.mc.threads.mixin.area;

import net.minecraft.world.entity.TamableAnimal;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.area.AreaBarrier;

/**
 * Этап 2.2: телепорт питомца к владельцу . Владелец может быть где угодно в
 * мире, а телепорт читает блоки вокруг него и переносит питомца — это за пределами замка 3×3. Из потока области
 * попытка целиком (вместе с проверкой места) откладывается главному потоку на барьер.
 */
@Mixin(TamableAnimal.class)
public abstract class AreaTamableTeleportMixin {
	@Shadow
	public abstract void tryToTeleportToOwner();

	@Inject(method = "tryToTeleportToOwner", at = @At("HEAD"), cancellable = true, require = 1)
	private void rozbThreads$deferTeleport(CallbackInfo ci) {
		if (!AreaBarrier.worker()) return;
		AreaBarrier.world(() -> {
			if (!((TamableAnimal) (Object) this).isRemoved()) tryToTeleportToOwner();
		});
		ci.cancel();
	}
}
