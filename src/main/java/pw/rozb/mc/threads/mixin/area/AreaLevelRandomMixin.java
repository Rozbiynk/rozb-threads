package pw.rozb.mc.threads.mixin.area;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.area.AreaRandom;

/**
 * Этап 2.2: случайность мира на поток. Поле {@code Level.random} читают напрямую сотни мест, поэтому подменяется сам
 * объект в поле — на обёртку, выбирающую экземпляр по потоку ({@link AreaRandom}). Только серверные миры.
 */
@Mixin(Level.class)
public abstract class AreaLevelRandomMixin {
	@Shadow
	@Final
	@Mutable
	protected RandomSource random;

	@Inject(method = "<init>", at = @At("TAIL"), require = 1)
	private void rozbThreads$randomPerThread(CallbackInfo ci) {
		if ((Object) this instanceof ServerLevel) random = new AreaRandom(random);
	}
}
