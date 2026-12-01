package pw.rozb.mc.threads.mixin.area;

import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.area.AreaBarrier;

/**
 * Этап 2.2: тикер блок-сущности, которую поставил {@code setBlock} из потока области (эндермен, поршень). Список
 * тикеров мира — общий; до этапа 3 блок-сущности тикает главный поток, поэтому тикер добавляется на барьере.
 */
@Mixin(value = Level.class, priority = 500)
public abstract class AreaLevelTickersMixin {
	@Shadow
	public abstract void addBlockEntityTicker(TickingBlockEntity ticker);

	@Inject(method = "addBlockEntityTicker", at = @At("HEAD"), cancellable = true, require = 1)
	private void rozbThreads$deferTicker(TickingBlockEntity ticker, CallbackInfo ci) {
		if (!AreaBarrier.worker()) return;
		AreaBarrier.blocks(() -> addBlockEntityTicker(ticker));
		ci.cancel();
	}
}
