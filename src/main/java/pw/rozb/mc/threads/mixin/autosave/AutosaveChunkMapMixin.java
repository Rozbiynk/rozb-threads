package pw.rozb.mc.threads.mixin.autosave;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Util;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import pw.rozb.mc.threads.save.SpreadSave;
import pw.rozb.mc.threads.save.SpreadSchedule;

/**
 * : плановое автосохранение чанков — проходом со сроком ({@link SpreadSave}). Ставится только при
 * {@code autosave.spread: true}.
 *
 * <p>Точка — {@code @WrapMethod} на {@code saveAllChunks(boolean)}: при плановом автосохранении ({@code flush=false},
 * флаг {@code AutosaveServerMixin}, главный поток) тело метода не исполняется, вместо него — то же, что делает его
 * ветка без {@code flush} в начале (сброс {@code nextChunkSaveTime}) и снимок набора; сами чанки пишет ванильный
 * {@code saveChunkIfNeeded} порциями. Обёртка всего метода не спорит с чужими вставками внутрь него (Debugify MC-224729
 * правит только ветку {@code flush}, её правка {@code saveChunkIfNeeded} действует и на наши порции; C2ME в этот метод
 * не встаёт, а свой постепенный автосейв ведёт через тот же {@code saveChunkIfNeeded}). Во всех прочих вызовах тело
 * исполняется как есть, после него недописанный проход снимается: полное сохранение записало всё изменённое.
 */
@Mixin(ChunkMap.class)
public abstract class AutosaveChunkMapMixin implements SpreadSave.Host {
	@Shadow
	private volatile Long2ObjectLinkedOpenHashMap<ChunkHolder> visibleChunkMap;
	@Shadow
	@Final
	private Long2LongMap nextChunkSaveTime;
	@Shadow
	@Final
	private PoiManager poiManager;
	@Shadow
	@Final
	private ServerLevel level;

	@Shadow
	protected abstract boolean saveChunkIfNeeded(ChunkHolder chunk, long now);

	@Shadow
	protected abstract @Nullable ChunkHolder getVisibleChunkIfPresent(long key);

	/** Недописанный проход; только главный поток. */
	@Unique
	private @Nullable SpreadSchedule rozbThreads$spread;
	@Unique
	private int rozbThreads$spreadSaved;
	/** Проход стоит: запись мира выключена ({@code /save-off}) с момента {@link #rozbThreads$pausedAt}. */
	@Unique
	private boolean rozbThreads$paused;
	@Unique
	private long rozbThreads$pausedAt;

	@WrapMethod(method = "saveAllChunks", require = 1)
	private void rozbThreads$spreadAutosave(boolean flushStorage, Operation<Void> original) {
		boolean main = level.getServer().isSameThread();
		if (!flushStorage && main && SpreadSave.plannedNow()) {
			rozbThreads$startSpread();
			return;
		}
		original.call(flushStorage);
		if (main && rozbThreads$spread != null) {
			SpreadSave.superseded(level, rozbThreads$spread.remaining());
			rozbThreads$spread = null;
			rozbThreads$paused = false;
		}
	}

	/**
	 * Снимок: изменённые чанки, которые ванильный проход без {@code flush} довёл бы до {@code saveChunkIfNeeded} с
	 * записью ({@code LevelChunk} или {@code ImposterProtoChunk}, {@code isUnsaved}). POI каждого чанка сбрасываются
	 * в {@link #rozbThreads$spreadStep} прямо перед записью этого чанка, как в ванильном {@code save}.
	 */
	@Unique
	private void rozbThreads$startSpread() {
		long now = Util.getNanos();
		nextChunkSaveTime.clear();
		SpreadSchedule s = rozbThreads$spread;
		// прошлый проход не дописан (срок длиннее промежутка между автосохранениями, /tick sprint): новые чанки — в
		// него же, срок прежний (уже стоящие в нём не получают отсрочки)
		if (s == null) {
			s = new SpreadSchedule(now, SpreadSave.durationNanos());
			rozbThreads$spreadSaved = 0;
			rozbThreads$paused = false;
		}
		int chunks = 0, added = 0;
		for (ChunkHolder holder : visibleChunkMap.values()) {
			ChunkAccess chunk = holder.getLatestChunk();
			if (!(chunk instanceof LevelChunk) && !(chunk instanceof ImposterProtoChunk) || !chunk.isUnsaved()) continue;
			chunks++;
			if (s.add(holder.getPos().pack())) added++;
		}
		if (s.isEmpty()) {
			rozbThreads$spread = null;
			return;
		}
		rozbThreads$spread = s;
		SpreadSave.started(level, chunks, added, s.remaining(), Util.getNanos() - now);
	}

	@Override
	public void rozbThreads$spreadStep(long nowNanos, long budgetEndNanos) {
		SpreadSchedule s = rozbThreads$spread;
		if (s == null) return;
		// /save-off: ваниль не пишет чанки вовсе (резервная копия), ждём /save-on. Расписание стоит: срок сдвигается на
		// время паузы, остаток после /save-on идёт тем же темпом — простой не опоздание и не повод писать всё разом
		if (level.noSave()) {
			if (!rozbThreads$paused) {
				rozbThreads$paused = true;
				rozbThreads$pausedAt = nowNanos;
				SpreadSave.paused(level, s.remaining());
			}
			return;
		}
		if (rozbThreads$paused) {
			rozbThreads$paused = false;
			long pause = nowNanos - rozbThreads$pausedAt;
			s.pause(pause);
			SpreadSave.resumed(level, pause, s.remaining());
		}
		boolean overdue = s.overdue(nowNanos);
		int due = s.due(nowNanos);
		if (overdue) {
			int late = s.lateAt(nowNanos);
			if (late > 0) SpreadSave.late(level, late, due);
		}
		long nowMillis = Util.getMillis();
		for (int i = 0; i < due; i++) {
			// бюджет тика — до срока и не раньше первого чанка: проход не стоит, даже если бюджет съели другие миры
			if (!overdue && i > 0 && Util.getNanos() - budgetEndNanos >= 0) break;
			ChunkHolder holder = getVisibleChunkIfPresent(s.poll());
			// нет в карте — выгружен, а выгрузка пишет чанк и его POI сама
			if (holder != null) {
				poiManager.flush(holder.getPos());
				if (saveChunkIfNeeded(holder, nowMillis)) rozbThreads$spreadSaved++;
			}
		}
		if (s.isEmpty()) {
			rozbThreads$spread = null;
			SpreadSave.finished(level, s, rozbThreads$spreadSaved, Util.getNanos());
		}
	}
}
