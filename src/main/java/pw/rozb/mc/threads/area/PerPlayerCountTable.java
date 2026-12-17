package pw.rozb.mc.threads.area;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Потокобезопасная таблица счётчиков «игрок × категория».
 *
 * <p>Каждому игроку соответствует строка {@code int[categories]}, инкременты выполняются атомарно
 * через {@link VarHandle} по элементу массива, что дешевле синхронизации на всю строку.
 */
public final class PerPlayerCountTable {
	/** Атомарный доступ к элементам {@code int[]} без синхронизации. */
	private static final VarHandle INT_ARRAY = MethodHandles.arrayElementVarHandle(int[].class);

	private final ConcurrentHashMap<Object, int[]> counts = new ConcurrentHashMap<>();
	private final int categories;

	/**
	 * @param categories число категорий счётчиков, должно быть больше нуля
	 */
	public PerPlayerCountTable(int categories) {
		if (categories <= 0) throw new IllegalArgumentException("categories must be > 0");
		this.categories = categories;
	}

	/**
	 * Возвращает значение счётчика для игрока и категории.
	 *
	 * @param player игрок или {@code null}
	 * @param category индекс категории
	 * @return значение счётчика либо 0 при отсутствии строки или некорректном индексе
	 */
	public int get(Object player, int category) {
		if (player == null || category < 0 || category >= categories) return 0;
		int[] row = counts.get(player);
		return row == null ? 0 : (int) INT_ARRAY.getVolatile(row, category);
	}

	/**
	 * Атомарно увеличивает счётчик игрока в категории на единицу.
	 *
	 * @param player игрок или {@code null}
	 * @param category индекс категории
	 */
	public void increment(Object player, int category) {
		if (player == null || category < 0 || category >= categories) return;
		int[] row = counts.get(player);
		if (row == null) row = counts.computeIfAbsent(player, k -> new int[categories]);
		INT_ARRAY.getAndAdd(row, category, 1);
	}

	/** Полностью очищает таблицу. */
	public void clear() {
		counts.clear();
	}
}