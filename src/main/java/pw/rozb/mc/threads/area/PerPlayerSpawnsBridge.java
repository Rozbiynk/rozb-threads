package pw.rozb.mc.threads.area;

import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.world.level.NaturalSpawner;

/**
 * Мост к fabric-per-player-spawns. Здесь нет ни одного {@code dev.lambdacraft.*}: класс грузится всегда, даже когда
 * мод не установлен, а вся работа с типами мода отложена до {@link PerPlayerSpawnsHook} (его JVM подтягивает только
 * при {@code active == true}).
 */
public final class PerPlayerSpawnsBridge {
	private static volatile boolean active;

	private PerPlayerSpawnsBridge() {
	}

	/** Включает совместимость: дальше состояние спавна чистится и связывается с менеджером чанков. */
	public static void activate() {
		active = true;
	}

	/** @return включена ли совместимость */
	public static boolean active() {
		return active;
	}

	/** Перед повторным использованием состояния сбрасывает накопленные счётчики мода. */
	public static void beforeReuse(NaturalSpawner.SpawnState state) {
		if (active && state != null) PerPlayerSpawnsHook.clearCounts(state);
	}

	/** Привязывает состояние области к менеджеру чанков и забирает счётчики глобального состояния. */
	public static void attach(ServerChunkCache cache, NaturalSpawner.SpawnState global, NaturalSpawner.SpawnState areaState) {
		if (active && cache != null && global != null && areaState != null) PerPlayerSpawnsHook.attach(cache, global, areaState);
	}
}