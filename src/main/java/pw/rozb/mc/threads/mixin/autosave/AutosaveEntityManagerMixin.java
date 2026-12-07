package pw.rozb.mc.threads.mixin.autosave;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Util;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import net.minecraft.world.level.entity.Visibility;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import pw.rozb.mc.threads.save.SpreadSave;
import pw.rozb.mc.threads.save.SpreadSchedule;

import java.util.function.Consumer;

/**
 * Растянутое плановое автосохранение чанков сущностей ({@code autosave.spread && autosave.spreadEntities}): при
 * {@code autoSave()} запоминает набор из {@code getAllChunksToSave()} и пишет чанки порциями в конце тиков сервера
 * через те же {@code processChunkUnload}/{@code storeChunkSections}. При {@code saveAll()} или {@code close()}
 * недописанный проход снимается — полное сохранение записывает всё само.
 */
@Mixin(PersistentEntitySectionManager.class)
public abstract class AutosaveEntityManagerMixin<T extends EntityAccess> implements SpreadSave.EntityHost {
	@Shadow
	@Final
	private Long2ObjectMap<Visibility> chunkVisibility;

	@Shadow
	protected abstract LongSet getAllChunksToSave();

	@Shadow
	protected abstract boolean processChunkUnload(long chunkKey);

	@Shadow
	protected abstract boolean storeChunkSections(long chunkKey, Consumer<T> consumer);

	@Unique
	private @Nullable SpreadSchedule rozbThreads$spread;
	@Unique
	private int rozbThreads$spreadSaved;
	@Unique
	private boolean rozbThreads$paused;
	@Unique
	private long rozbThreads$pausedAt;

	@WrapMethod(method = "autoSave", require = 1)
	private void rozbThreads$spreadEntities(Operation<Void> original) {
		if (SpreadSave.plannedEntitiesNow()) {
			rozbThreads$startSpread();
			return;
		}
		original.call();
		if (rozbThreads$spread != null) {
			SpreadSave.entitiesSuperseded(rozbThreads$spread.remaining());
			rozbThreads$spread = null;
			rozbThreads$paused = false;
		}
	}

	@WrapMethod(method = "saveAll", require = 1)
	private void rozbThreads$afterSaveAll(Operation<Void> original) {
		original.call();
		if (rozbThreads$spread != null) {
			SpreadSave.entitiesSuperseded(rozbThreads$spread.remaining());
			rozbThreads$spread = null;
			rozbThreads$paused = false;
		}
	}

	@WrapMethod(method = "close", require = 1)
	private void rozbThreads$beforeClose(Operation<Void> original) {
		rozbThreads$spread = null;
		rozbThreads$paused = false;
		original.call();
	}

	@Unique
	private void rozbThreads$startSpread() {
		long now = Util.getNanos();
		SpreadSchedule s = rozbThreads$spread;
		if (s == null) {
			s = new SpreadSchedule(now, SpreadSave.durationNanos());
			rozbThreads$spreadSaved = 0;
			rozbThreads$paused = false;
		}
		int chunks = 0, added = 0;
		for (LongIterator it = getAllChunksToSave().iterator(); it.hasNext();) {
			chunks++;
			if (s.add(it.nextLong())) added++;
		}
		if (s.isEmpty()) {
			rozbThreads$spread = null;
			return;
		}
		rozbThreads$spread = s;
		SpreadSave.entitiesStarted(chunks, added, s.remaining());
	}

	@Override
	public void rozbThreads$spreadEntitiesStep(ServerLevel level, long nowNanos, long budgetEndNanos) {
		SpreadSchedule s = rozbThreads$spread;
		if (s == null) return;
		if (level.noSave()) {
			if (!rozbThreads$paused) {
				rozbThreads$paused = true;
				rozbThreads$pausedAt = nowNanos;
				SpreadSave.entitiesPaused(level, s.remaining());
			}
			return;
		}
		if (rozbThreads$paused) {
			rozbThreads$paused = false;
			long pause = nowNanos - rozbThreads$pausedAt;
			s.pause(pause);
			SpreadSave.entitiesResumed(level, pause, s.remaining());
		}
		boolean overdue = s.overdue(nowNanos);
		int due = s.due(nowNanos);
		if (overdue) {
			int late = s.lateAt(nowNanos);
			if (late > 0) SpreadSave.entitiesLate(level, late, due);
		}
		for (int i = 0; i < due; i++) {
			if (!overdue && i > 0 && Util.getNanos() - budgetEndNanos >= 0) break;
			long pos = s.poll();
			boolean ok = chunkVisibility.get(pos) == Visibility.HIDDEN ? processChunkUnload(pos)
				: storeChunkSections(pos, e -> {
				});
			if (ok) rozbThreads$spreadSaved++;
		}
		if (s.isEmpty()) {
			rozbThreads$spread = null;
			SpreadSave.entitiesFinished(level, s, rozbThreads$spreadSaved, Util.getNanos());
		}
	}
}
