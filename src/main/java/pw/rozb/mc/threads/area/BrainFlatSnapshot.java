package pw.rozb.mc.threads.area;

import java.util.Map;
import java.util.Set;

/**
 * Плоский снимок активности мозга для передачи между потоками.
 *
 * <p>Разворачивает вложенную карту {@code byPriority -> byActivity -> activities} в плоский массив
 * {@code [activity, activities, activity, activities, ...]} без создания промежуточных коллекций.
 * Пустые наборы активностей пропускаются — для {@code Brain} это эквивалентно ванильной проверке
 * {@code activeActivities.contains(activity)}, где внутренний цикл просто не выполнится.
 */
public final class BrainFlatSnapshot {
	/** Общий пустой снимок, чтобы не аллоцировать новый массив на каждый пустой вход. */
	private static final Object[] EMPTY = new Object[0];

	private BrainFlatSnapshot() {
	}

	/**
	 * Разворачивает {@code byPriority} в плоский массив пар «деятельность — набор активностей».
	 *
	 * @param byPriority вложенная карта приоритетов и активностей; может быть {@code null}
	 * @return плоский массив {@code [activity, activities, ...]} или {@link #EMPTY}, если элементов нет
	 */
	public static Object[] flatten(Map<Integer, ? extends Map<?, ? extends Set<?>>> byPriority) {
		if (byPriority == null) return EMPTY;
		Object[] result = null;
		int size = 0;
		for (Map<?, ? extends Set<?>> byActivity : byPriority.values()) {
			if (byActivity == null) continue;
			for (Map.Entry<?, ? extends Set<?>> entry : byActivity.entrySet()) {
				Object value = entry.getValue();
				if (value == null || ((Set<?>) value).isEmpty()) continue;
				if (result == null) result = new Object[8];
				if (size + 2 > result.length) {
					Object[] grown = new Object[Math.max(result.length << 1, size + 2)];
					System.arraycopy(result, 0, grown, 0, size);
					result = grown;
				}
				result[size++] = entry.getKey();
				result[size++] = entry.getValue().toArray(new Object[0]);
			}
		}
		if (size == 0) return EMPTY;
		if (size != result.length) {
			Object[] trimmed = new Object[size];
			System.arraycopy(result, 0, trimmed, 0, size);
			return trimmed;
		}
		return result;
	}
}