package pw.rozb.mc.threads.mixin.area;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.area.AreaBarrier;

/**
 * Этап 2.2: block event из потока области . Очередь событий мира —
 * общая; из области событие только записывается и попадает в неё на барьере (исполнится в следующем тике).
 */
@Mixin(value = ServerLevel.class, priority = 500)
public abstract class AreaServerLevelBlocksMixin {
	@Shadow
	public abstract void blockEvent(BlockPos pos, Block block, int b0, int b1);

	@Inject(method = "blockEvent", at = @At("HEAD"), cancellable = true, require = 1)
	private void rozbThreads$deferBlockEvent(BlockPos pos, Block block, int b0, int b1, CallbackInfo ci) {
		if (!AreaBarrier.worker()) return;
		BlockPos at = pos.immutable();
		AreaBarrier.blocks(() -> blockEvent(at, block, b0, b1));
		ci.cancel();
	}
}
