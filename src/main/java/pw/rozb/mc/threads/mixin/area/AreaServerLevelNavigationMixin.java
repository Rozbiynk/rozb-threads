package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.ServerLevel;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import pw.rozb.mc.threads.area.AreaBarrier;

/**
 * Этап 2.2: флаг «идёт обход мобов с путём» в {@code sendBlockUpdated} — один на мир. Два потока областей, меняющие
 * блоки одновременно, видели бы флаг друг друга и писали в лог «recursive call to sendBlockUpdated». Для потока
 * области флаг не читается и не ставится: его обход — только свои мобы (см. {@code AreaNavigationSet}).
 */
@Mixin(ServerLevel.class)
public abstract class AreaServerLevelNavigationMixin {
	@WrapOperation(method = "sendBlockUpdated", at = @At(value = "FIELD",
		target = "Lnet/minecraft/server/level/ServerLevel;isUpdatingNavigations:Z", opcode = Opcodes.GETFIELD), require = 1)
	private boolean rozbThreads$flagRead(ServerLevel level, Operation<Boolean> original) {
		return !AreaBarrier.worker() && original.call(level);
	}

	@WrapOperation(method = "sendBlockUpdated", at = @At(value = "FIELD",
		target = "Lnet/minecraft/server/level/ServerLevel;isUpdatingNavigations:Z", opcode = Opcodes.PUTFIELD), require = 1)
	private void rozbThreads$flagWrite(ServerLevel level, boolean value, Operation<Void> original) {
		if (!AreaBarrier.worker()) original.call(level, value);
	}
}
