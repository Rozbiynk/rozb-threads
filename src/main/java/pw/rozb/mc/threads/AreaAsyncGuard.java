package pw.rozb.mc.threads;

import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pw.rozb.mc.threads.area.AreaGate;

/**
 * : мод при старте не включает этап 2 (сущности и чанки по областям), если загружен Async. Оба мода занимают
 * одни и те же точки тика (`ServerLevel.tick`, `tickChunks`, `getChunk`) и вместе не уживутся. То же — при Fabrolia,
 * Moonrise и fabric-per-player-spawns ({@link ThreadsConflicts#entities}). Причина идёт в одну строку WARN и в
 * {@code /threads} через {@link AreaGate#block}. Чистая часть — {@link #conflict}, её проверяют тесты.
 */
public final class AreaAsyncGuard {
	private static final Logger LOG = LoggerFactory.getLogger("rozb-threads");

	private AreaAsyncGuard() {
	}

	/** Причина отказа, если этап запрошен конфигом, а Async загружен; иначе {@code null}. */
	public static String conflict(boolean entitiesRequested, boolean asyncLoaded) {
		return conflict(entitiesRequested, id -> asyncLoaded && id.equals(ThreadsConflicts.ASYNC));
	}

	/** Причина отказа, если этап запрошен конфигом, а загружен несовместимый мод; иначе {@code null}. */
	public static String conflict(boolean entitiesRequested, java.util.function.Predicate<String> loaded) {
		return entitiesRequested ? ThreadsConflicts.entities(loaded) : null;
	}

	private static Boolean decided;

	/** Включён ли этап 2 с учётом Async; первое решение запоминается, отказ пишется в лог и в {@link AreaGate}. */
	public static synchronized boolean entities(boolean requested) {
		if (decided != null) return decided;
		String why = conflict(requested, FabricLoader.getInstance()::isModLoaded);
		if (why != null) {
			AreaGate.block(why);
			LOG.warn("Этап 2 (сущности и чанки по областям) не включён: {}. Тик мира как без этапа 2, тот мод работает как раньше", why);
		}
		decided = why == null && requested;
		return decided;
	}
}
