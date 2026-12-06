package pw.rozb.mc.threads.tracker;

import net.minecraft.server.level.ChunkMap;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;

/**
 * Единственная точка рефлексии и проверки сигнатур VMP для фазы трекера (этап 1).
 *
 * <p>Собирает в одном месте проверку всех классов/методов VMP, от которых зависит порт цикла трекера
 * ({@link #checkSignatures}), и кешированный {@link MethodHandle}-доступ к закрытой записи
 * {@code NearbyEntityTracking$StagedTracker}.
 */
final class VmpBridge {
	private static volatile MethodHandle stagedTracker, stagedTickAdded;

	private VmpBridge() {
	}

	/**
	 * Проверка всех классов и методов VMP, которые вызывает {@link TrackerPhase}: если VMP обновился и
	 * переименовал/сменил сигнатуру любого из них, этап 1 не включается до первого тика вместо падения на ходу.
	 */
	static String checkSignatures() {
		try {
			Class<?> staged = Class.forName("com.ishland.vmp.common.playerwatching.NearbyEntityTracking$StagedTracker");
			staged.getDeclaredMethod("tracker");
			staged.getDeclaredMethod("tickAdded");
			Class<?> areaMap = Class.forName("com.ishland.vmp.common.maps.AreaMap");
			areaMap.getMethod("getObjectsInRange", long.class);
			areaMap.getMethod("update", Object.class, int.class, int.class, int.class);
			Class<?> trackerExt = Class.forName("com.ishland.vmp.common.playerwatching.EntityTrackerExtension");
			trackerExt.getMethod("isPositionUpdated");
			trackerExt.getMethod("tryTick");
			trackerExt.getMethod("updatePosition");
			Class<?> playerExt = Class.forName("com.ishland.vmp.common.playerwatching.ServerPlayerEntityExtension");
			playerExt.getMethod("vmpTracking$isPositionUpdated");
			playerExt.getMethod("vmpTracking$updatePosition");
			Class<?> tacs = Class.forName("com.ishland.vmp.mixins.access.IThreadedAnvilChunkStorage");
			tacs.getMethod("getWorld");
			tacs.getMethod("invokeGetViewDistance", net.minecraft.server.level.ServerPlayer.class);
			Class<?> tacsTracker = Class.forName("com.ishland.vmp.mixins.access.IThreadedAnvilChunkStorageEntityTracker");
			tacsTracker.getMethod("getTrackedSection");
			tacsTracker.getMethod("setTrackedSection", net.minecraft.core.SectionPos.class);
			tacsTracker.getMethod("invokeGetMaxTrackDistance");
			Class<?> tacsLm = Class.forName("com.ishland.vmp.mixins.access.IThreadedAnvilChunkStorageLevelManager");
			tacsLm.getMethod("getField_17443");
			return "";
		} catch (ReflectiveOperationException | LinkageError e) {
			return "сигнатуры VMP не совпали: " + e;
		}
	}

	static ChunkMap.TrackedEntity stagedTracker(Object rec) {
		try {
			if (stagedTracker == null) initHandles(rec);
			return (ChunkMap.TrackedEntity) (Object) stagedTracker.invokeExact(rec);
		} catch (Throwable e) {
			throw new IllegalStateException("не прочитать запись staging VMP", e);
		}
	}

	static long stagedTickAdded(Object rec) {
		try {
			if (stagedTickAdded == null) initHandles(rec);
			return (long) stagedTickAdded.invokeExact(rec);
		} catch (Throwable e) {
			throw new IllegalStateException("не прочитать запись staging VMP", e);
		}
	}

	/** Закрытая запись VMP {@code StagedTracker}: её методы {@code tracker()} и {@code tickAdded()} — один раз. */
	private static synchronized void initHandles(Object rec) throws ReflectiveOperationException {
		if (stagedTracker != null && stagedTickAdded != null) return;
		Method mt = rec.getClass().getDeclaredMethod("tracker");
		Method ma = rec.getClass().getDeclaredMethod("tickAdded");
		mt.setAccessible(true);
		ma.setAccessible(true);
		MethodHandles.Lookup l = MethodHandles.lookup();
		stagedTickAdded = l.unreflect(ma).asType(MethodType.methodType(long.class, Object.class));
		stagedTracker = l.unreflect(mt).asType(MethodType.methodType(Object.class, Object.class));
	}
}
