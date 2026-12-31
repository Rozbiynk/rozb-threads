package pw.rozb.mc.threads.mixin.area;

import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import pw.rozb.mc.threads.ForeignMixinGuards;
import pw.rozb.mc.threads.area.AreaChunkSource;
import pw.rozb.mc.threads.area.AreaPhase;

/**
 * Чтение чанка потоком области на входе {@code Level.getChunk} (ключ конфига {@code areaChunkCache}, опытный; без
 * ключа миксин не ставится, {@code ThreadsMixinPlugin}). Через {@code Level.getChunk} идут {@code getBlockState},
 * {@code getChunkAt}, проверка жидкости у сущности ({@code EntityFluidInteraction}), столкновения, структуры —
 * по профилю «90 ботов» 2026-12-01 это 12,4 % работы потоков областей. Из них около 44 % — обёртка C2ME вокруг всего
 * {@code ServerChunkCache.getChunk} (учёт синхронных загрузок для чужих потоков: стек работ под замком, замер времени,
 * аллокации), она стоит раньше нашей вставки и платится даже на попадании в памятку; ещё около 40 % — промахи памятки на
 * 4 записи (поиск holder в картах C2ME).
 *
 * <p>Здесь вызов {@code ChunkSource.getChunk} потоком области уходит сразу в наш путь
 * ({@link AreaChunkSource#rozbThreads$areaChunk} — тот же, что вставка в начало {@code getChunk}: кэш 64×64, проверка
 * замка, holder, загрузка через точку безопасности). Обёртка C2ME только записывает, что поток ждёт загрузку, — без неё
 * меняется лишь отчёт C2ME о зависшем потоке. Остальным потокам и выключенному кэшу — исходный вызов. Перехват вызова, а
 * не вставка в начало метода: вставке с отменой нужен объект {@code CallbackInfoReturnable} на каждый вызов, в том
 * числе главного потока; этот вызов больше никто из модов сервера не перехватывает (проверено 2026-12-01), при чужом
 * перехвате миксин молча не встанет ({@code require = 0}) и чтение пойдёт прежним путём.
 */
@Mixin(Level.class)
public abstract class AreaLevelChunkMixin {
	@Redirect(method = "getChunk(IILnet/minecraft/world/level/chunk/status/ChunkStatus;Z)Lnet/minecraft/world/level/chunk/ChunkAccess;",
		at = @At(value = "INVOKE",
			target = "Lnet/minecraft/world/level/chunk/ChunkSource;getChunk(IILnet/minecraft/world/level/chunk/status/ChunkStatus;Z)Lnet/minecraft/world/level/chunk/ChunkAccess;"),
		require = 0)
	private ChunkAccess rozbThreads$areaChunkRead(ChunkSource source, int x, int z, ChunkStatus status, boolean load) {
		if (Thread.currentThread() instanceof AreaPhase.Worker w && w.inWork() && w.chunkCache()
				&& ForeignMixinGuards.levelChunkBypassSafe() && source instanceof AreaChunkSource s) {
			return s.rozbThreads$areaChunk(w, x, z, status, load);
		}
		return source.getChunk(x, z, status, load);
	}
}
