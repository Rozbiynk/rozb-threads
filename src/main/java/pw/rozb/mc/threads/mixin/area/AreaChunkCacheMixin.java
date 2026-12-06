package pw.rozb.mc.threads.mixin.area;

import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pw.rozb.mc.threads.area.AreaChunkMemo;
import pw.rozb.mc.threads.area.AreaChunkSource;
import pw.rozb.mc.threads.area.AreaGrid;
import pw.rozb.mc.threads.area.AreaPhase;
import pw.rozb.mc.threads.area.AreaRuntime;
import pw.rozb.mc.threads.area.AreaViolations;

/**
 * Путь чтения чанков потока области (этап 2.1, и «Главный поток в фазе областей»): готовый
 * чанк — из holder, без кэша и очереди главного потока; чанка нет и {@code load=false} — {@code null}; чанка нет и
 * {@code load=true} — точка безопасности (грузит главный поток, пока все потоки областей стоят). {@code getChunkNow} —
 * тот же готовый чанк из holder (ваниль вне главного потока отдаёт {@code null}). Обращение вне замка 3×3
 * потока — нарушение. Готовые чанки своего замка поток помнит в короткой памятке ({@code AreaPhase.Worker.chunkMemo}), как
 * главный поток — в ванильном кэше последних чанков. Приоритет 800: наш HEAD идёт раньше обработчиков C2ME (1000) и Async (1500), которые для чужих
 * потоков делают своё. Остальным потокам миксин не мешает — одна проверка класса потока.
 *
 * <p>Сам путь — {@link AreaChunkSource#rozbThreads$areaChunk}: с ключом {@code areaChunkCache} его зовёт напрямую
 * {@code Level.getChunk} ({@code AreaLevelChunkMixin}), мимо обёртки C2ME вокруг всего {@code getChunk}.
 */
@Mixin(value = ServerChunkCache.class, priority = 800)
public abstract class AreaChunkCacheMixin implements AreaChunkSource {
	@Shadow
	protected abstract @Nullable ChunkHolder getVisibleChunkIfPresent(long key);

	@Inject(method = "getChunk(IILnet/minecraft/world/level/chunk/status/ChunkStatus;Z)Lnet/minecraft/world/level/chunk/ChunkAccess;",
		at = @At("HEAD"), cancellable = true, require = 1)
	private void rozbThreads$areaGetChunk(int x, int z, ChunkStatus status, boolean load, CallbackInfoReturnable<ChunkAccess> cir) {
		if (!(Thread.currentThread() instanceof AreaPhase.Worker w) || !w.inWork()) return;
		cir.setReturnValue(rozbThreads$areaChunk(w, x, z, status, load));
	}

	@Override
	public ChunkAccess rozbThreads$areaChunk(AreaPhase.Worker w, int x, int z, ChunkStatus status, boolean load) {
		// проверка замка 3×3 до кэша: кэш живёт на всю фазу и может содержать чанки прошлых областей потока
		boolean owned = AreaGrid.owns(w.area(), x, z, AreaRuntime.areaSize());
		// старты структур читаются и за замком: после генерации они не меняются (спавнер ищет структуру в 8+ чанках)
		if (!owned && status != ChunkStatus.STRUCTURE_STARTS) AreaViolations.chunk(w, x, z, "чтение чанка");
		long key = ChunkPos.pack(x, z);
		boolean full = status == ChunkStatus.FULL;
		// кэш потока: готовый чанк (или его отсутствие при load=false) в пределах фазы до точки безопасности
		if (full && owned) {
			Object memo = w.chunkMemo(this, key);
			if (memo != null) {
				if (memo != AreaChunkMemo.ABSENT) return (ChunkAccess) memo;
				if (!load) return null;
			}
		}
		ChunkHolder h = getVisibleChunkIfPresent(key);
		ChunkAccess c = h == null ? null : h.getChunkIfPresent(status);
		if (c == null && load) c = AreaRuntime.loadChunk((ServerChunkCache) (Object) this, x, z, status);
		// чужой чанк не запоминается: каждое обращение за замок должно попасть в учёт нарушений
		if (full && owned) {
			if (c != null) w.chunkMemo(this, key, c);
			else if (!load) w.chunkMemo(this, key, AreaChunkMemo.ABSENT);
		}
		return c;
	}

	/** {@code getChunkNow} вне главного потока молча отдаёт {@code null}: потоку области — готовый чанк из holder. */
	@Inject(method = "getChunkNow(II)Lnet/minecraft/world/level/chunk/LevelChunk;", at = @At("HEAD"), cancellable = true, require = 1)
	private void rozbThreads$areaGetChunkNow(int x, int z, CallbackInfoReturnable<LevelChunk> cir) {
		if (!(Thread.currentThread() instanceof AreaPhase.Worker w) || !w.inWork()) return;
		boolean owned = AreaGrid.owns(w.area(), x, z, AreaRuntime.areaSize());
		if (!owned) AreaViolations.chunk(w, x, z, "чтение чанка");
		long key = ChunkPos.pack(x, z);
		if (owned) {
			Object memo = w.chunkMemo(this, key);
			if (memo == AreaChunkMemo.ABSENT) {
				cir.setReturnValue(null);
				return;
			}
			if (memo instanceof LevelChunk lc) {
				cir.setReturnValue(lc);
				return;
			}
		}
		ChunkHolder h = getVisibleChunkIfPresent(key);
		LevelChunk c = h != null && h.getChunkIfPresent(ChunkStatus.FULL) instanceof LevelChunk lc ? lc : null;
		if (owned) w.chunkMemo(this, key, c != null ? c : AreaChunkMemo.ABSENT);
		cir.setReturnValue(c);
	}
}
