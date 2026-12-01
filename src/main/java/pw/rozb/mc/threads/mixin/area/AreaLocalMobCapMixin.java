package pw.rozb.mc.threads.mixin.area;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.LocalMobCapCalculator;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.area.util.ConcurrentLong2ObjectMap;

import java.util.List;

/**
 * Этап 2.2: лимит мобов на игрока. Ванильный калькулятор кэширует «игроки рядом с чанком» в общей карте — её
 * пополняют потоки разных областей (у VMP путь свой, карта не используется; тогда замена ничего не стоит). Строки
 * счётчиков игроков заводит главный поток до фазы ({@code AreaChunks}).
 */
@Mixin(LocalMobCapCalculator.class)
public abstract class AreaLocalMobCapMixin {
	@Shadow
	@Final
	@Mutable
	private Long2ObjectMap<List<ServerPlayer>> playersNearChunk;

	@Inject(method = "<init>", at = @At("TAIL"), require = 1)
	private void rozbThreads$concurrentNearCache(CallbackInfo ci) {
		playersNearChunk = new ConcurrentLong2ObjectMap<>();
	}
}
