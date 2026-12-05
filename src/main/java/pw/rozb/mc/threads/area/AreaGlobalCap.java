package pw.rozb.mc.threads.area;

import java.util.ArrayList;
import java.util.List;
import java.util.function.ToIntFunction;

/**
 * Опциональный общий лимит мобов мира ({@code globalMobCap}, по умолчанию выключен): поверх лимита области и лимита на
 * игрока проверяется ванильный предел мира {@code maxInstancesPerChunk * spawnableChunks / 289} с учётом мобов,
 * заспавненных областями с последнего пересчёта {@code createState}. Чистая Java.
 */
public final class AreaGlobalCap {
	/** Ванильная константа {@code NaturalSpawner.MAGIC_NUMBER} (17 × 17 чанков). */
	public static final int MAGIC_NUMBER = 289;

	private AreaGlobalCap() {
	}

	/** Ванильный потолок мира для категории: {@code maxPerChunk * spawnableChunks / 289}. */
	public static int limit(int maxPerChunk, int spawnableChunks) {
		if (maxPerChunk <= 0 || spawnableChunks <= 0) return 0;
		return (int) Math.min(Integer.MAX_VALUE, (long) maxPerChunk * spawnableChunks / MAGIC_NUMBER);
	}

	/** Проходит ли категория общий предел мира с учётом уже насчитанных и добавленных между пересчётами мобов. */
	public static boolean canSpawn(int globalCount, int addedSinceRecount, int maxPerChunk, int spawnableChunks) {
		return globalCount + Math.max(0, addedSinceRecount) < limit(maxPerChunk, spawnableChunks);
	}

	/**
	 * Отфильтровать список категорий (уже прошедших ванильный {@code getFilteredSpawningCategories} по глобальному
	 * состоянию): оставить только те, что ещё не исчерпали предел с учётом {@code added[ordinal]}.
	 */
	public static <T> List<T> filter(List<T> candidates, ToIntFunction<T> ordinal, ToIntFunction<T> globalCount,
			int[] added, ToIntFunction<T> maxPerChunk, int spawnableChunks) {
		if (candidates.isEmpty()) return candidates;
		ArrayList<T> kept = null;
		for (int i = 0, n = candidates.size(); i < n; i++) {
			T cat = candidates.get(i);
			int ord = ordinal.applyAsInt(cat);
			int add = ord >= 0 && ord < added.length ? added[ord] : 0;
			boolean ok = add <= 0 || canSpawn(globalCount.applyAsInt(cat), add, maxPerChunk.applyAsInt(cat), spawnableChunks);
			if (!ok) {
				if (kept == null) {
					kept = new ArrayList<>(n - 1);
					for (int j = 0; j < i; j++) kept.add(candidates.get(j));
				}
			} else if (kept != null) {
				kept.add(cat);
			}
		}
		return kept == null ? candidates : kept.isEmpty() ? List.of() : List.copyOf(kept);
	}
}
