package pw.rozb.mc.threads.mixin.area;

import it.unimi.dsi.fastutil.objects.Reference2BooleanMap;
import it.unimi.dsi.fastutil.objects.Reference2BooleanMaps;
import net.minecraft.world.level.block.Block;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Этап 2.2, lazy-ai: кэш «у блока есть столкновение» — статическая карта fastutil без защиты, а пишут в неё и жители из
 * потоков областей, и потоки генерации C2ME (через {@code updatePOIOnBlockStateChange}). Первый же прогон «баз» без
 * Async упал на {@code ArrayIndexOutOfBoundsException} в её {@code rehash} — и в тике жителя, и в генерации чанка.
 * Карта заменяется синхронизированной обёрткой fastutil (её замок — сама обёртка, на ней же синхронизируется
 * начальное заполнение у lazy-ai). Без lazy-ai миксин не ставится.
 */
@Pseudo
@Mixin(targets = "com.pixelindiedev.lazy_ai_pixelindiedev.LazyAI$BlockChecker", remap = false)
public abstract class AreaLazyAiCacheMixin {
	@Shadow
	@Final
	@Mutable
	private static Reference2BooleanMap<Block> blockSolidCollisionCheckCache;

	@Inject(method = "<clinit>", at = @At("TAIL"), require = 1)
	private static void rozbThreads$synchronizedCache(CallbackInfo ci) {
		blockSolidCollisionCheckCache = Reference2BooleanMaps.synchronize(blockSolidCollisionCheckCache);
	}
}
