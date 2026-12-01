package pw.rozb.mc.threads.tracker;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Кого фаза трекера выпустила из staging VMP в зону ({@code areaMap}) в этом тике — для учёта «призраков VMP»
 * ({@link TrackerCheck#afterPhase}). Только главный поток. Чистая Java.
 *
 * <p>Два источника:
 * <ul>
 *   <li>выпуск делает наш порт начала {@code tickStaging} — он сам называет выпущенных ({@link #released}), обходить
 *       staging не нужно (на живом в staging сотни трекеров, а выпускаются единицы за тик);</li>
 *   <li>выпуск делает исходный код VMP (фаза пошла исходным путём) — выпущенные находятся сравнением снимков staging:
 *       были в снимке до, нет в staging после. Снимок «до» — снимок после прошлой фазы, если она тоже шла исходным
 *       путём (между фазами в staging только добавляются новые трекеры — им до выпуска 200 тиков — и уходят снятые из
 *       мира, которых отсекает проверка «в зоне»); иначе он снимается прямо перед исходным путём
 *       ({@link #beforeOriginal}).</li>
 * </ul>
 * В одном тике могут сработать оба (ошибка посреди нашего выпуска — остальное выпускает VMP); трекер, названный
 * дважды, отдаётся дважды — учёт призраков к этому безразличен.
 *
 * @param <T> трекер (сравнение по ссылке)
 */
final class StagingWatch<T> {
	private final ArrayList<T> released = new ArrayList<>();
	private Set<T> prev = Collections.newSetFromMap(new IdentityHashMap<>());
	private Set<T> now = Collections.newSetFromMap(new IdentityHashMap<>());
	/** {@link #prev} — снимок staging после прошлой фазы (она шла исходным путём) или перед исходным путём этой. */
	private boolean prevValid;
	private boolean originalRan;

	/** Наш порт выпустил трекер из staging в зону. */
	void released(T tracker) {
		released.add(tracker);
	}

	/** Прямо перед исходным путём VMP: {@code staging} — записи staging, {@code tracker} — трекер записи. */
	<R> void beforeOriginal(Iterable<R> staging, Function<? super R, T> tracker) {
		if (!prevValid) {
			prev.clear();
			for (R rec : staging) prev.add(tracker.apply(rec));
			prevValid = true;
		}
		originalRan = true;
	}

	/**
	 * После фазы: каждый выпущенный в этой фазе трекер, который сейчас в зоне ({@code inArea}), отдаётся в {@code out}.
	 * Staging обходится, только если в этой фазе шёл исходный путь VMP.
	 */
	<R> void afterPhase(Iterable<R> staging, Function<? super R, T> tracker, Predicate<T> inArea, Consumer<T> out) {
		if (!released.isEmpty()) {
			for (T t : released) {
				if (inArea.test(t)) out.accept(t);
			}
			released.clear();
		}
		if (!originalRan) {
			// выпускал только наш порт: снимок не нужен; следующему исходному пути — свежий снимок перед ним
			if (prevValid) {
				prev.clear();
				now.clear();
				prevValid = false;
			}
			return;
		}
		originalRan = false;
		now.clear();
		for (R rec : staging) now.add(tracker.apply(rec));
		for (T t : prev) {
			if (!now.contains(t) && inArea.test(t)) out.accept(t);
		}
		Set<T> x = prev;
		prev = now;
		now = x;
	}
}
