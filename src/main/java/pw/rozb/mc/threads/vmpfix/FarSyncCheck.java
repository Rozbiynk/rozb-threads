package pw.rozb.mc.threads.vmpfix;

import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import pw.rozb.mc.threads.mixin.vmpfix.VmpFixTrackedAccess;

/**
 * Исправление {@code fixes.vmpFarSync} («Б»): решение «дотикать трекер вне зоны симуляции».
 * VMP зовёт {@code sendChanges} только трекерам, чей чанк в зоне тика сущностей; сдвиг сущности вне зоны (телепорт,
 * отбрасывание, последние шаги перед выходом чанка из зоны) клиенты не узнают, пока она не вернётся в зону. Здесь: у
 * трекера есть зрители и позиция, которую клиенты знают ({@code ServerEntity.getPositionBase}), отстала от серверной
 * больше ванильного порога — тогда {@code needsSync} и {@code tryTick}. Блок позиции в {@code sendChanges} при
 * {@code needsSync} шлёт её всегда и тем же вызовом обновляет базу, поэтому на один сдвиг — один лишний вызов.
 *
 * <p>Кто зовёт и на каком потоке: миксин VMP ({@code VmpFarSyncMixin}) и фаза трекера — на том потоке, которому трекер
 * принадлежит в этом шаге (главный или рабочий фазы). {@link #stale} — только чтение: в шаге 1 фазы его зовут рабочие.
 * Аксессор трекера ({@link VmpFixTrackedAccess}) ставится при включённом исправлении; без него сюда не заходят
 * ({@link VmpFixes#farSyncOn}).
 */
public final class FarSyncCheck {
	private FarSyncCheck() {
	}

	/** Позиция сущности у клиентов отстала от серверной (как {@code positionChanged} в {@code sendChanges}). Только чтение. */
	public static boolean stale(ChunkMap.TrackedEntity t) {
		VmpFixTrackedAccess a = (VmpFixTrackedAccess) t;
		ServerEntity se = a.rozbThreads$fixServerEntity();
		Vec3 base = se.getPositionBase();
		Vec3 now = a.rozbThreads$fixEntity().trackingPosition();
		return VmpFixes.positionStale(now.x - base.x, now.y - base.y, now.z - base.z);
	}

	/** У трекера есть зрители ({@code seenBy} не пуст). */
	public static boolean viewed(ChunkMap.TrackedEntity t) {
		return !((VmpFixTrackedAccess) t).rozbThreads$fixSeenBy().isEmpty();
	}

	/** Отметка «дотикать»: {@code needsSync} сущности и счётчик сводки. Поток — владелец трекера; дальше — {@code tryTick}. */
	public static void mark(ChunkMap.TrackedEntity t) {
		Entity e = ((VmpFixTrackedAccess) t).rozbThreads$fixEntity();
		e.needsSync = true;
		VmpFixes.farTicked();
	}

	/**
	 * Трекер вне зоны симуляции: дотикать ли его. Да — если есть зрители и позиция у них отстала; тогда {@code needsSync}
	 * уже стоит, вызывающий зовёт {@code tryTick}.
	 */
	public static boolean markIfDue(ChunkMap.TrackedEntity t) {
		if (!viewed(t) || !stale(t)) return false;
		mark(t);
		return true;
	}
}
