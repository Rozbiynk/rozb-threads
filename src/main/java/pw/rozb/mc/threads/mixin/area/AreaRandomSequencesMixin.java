package pw.rozb.mc.threads.mixin.area;

import net.minecraft.resources.Identifier;
import net.minecraft.world.RandomSequence;
import net.minecraft.world.RandomSequences;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Этап 2.2: случайные последовательности лут-таблиц — карта на сервер, строку в ней заводит первая же смерть моба с
 * такой таблицей, из любой области . Гонка по зерну одной последовательности принята.
 */
@Mixin(RandomSequences.class)
public abstract class AreaRandomSequencesMixin {
	@Shadow
	@Final
	@Mutable
	private Map<Identifier, RandomSequence> sequences;

	@Inject(method = "<init>*", at = @At("TAIL"), require = 1)
	private void rozbThreads$concurrentSequences(CallbackInfo ci) {
		if (!(sequences instanceof ConcurrentHashMap)) sequences = new ConcurrentHashMap<>(sequences);
	}
}
