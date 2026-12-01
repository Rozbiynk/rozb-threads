package pw.rozb.mc.threads.area;

/**
 * Одноразовая памятка «значение, только что посчитанное для точки»: {@link #remember} кладёт, первое же
 * {@link #recall} забирает и стирает — совпал ключ или нет. Ключ — два объекта (сравниваются по ссылке) и координаты
 * блока. Для повторного расчёта, который идёт сразу за первым ({@link AreaSpawn}: список мобов точки); одноразовость
 * и есть защита от устаревшего значения. Один поток. Чистая Java.
 */
public final class PosMemo<V> {
	private Object a, b;
	private int x, y, z;
	private V value;

	public void remember(Object a, Object b, int x, int y, int z, V value) {
		this.a = a;
		this.b = b;
		this.x = x;
		this.y = y;
		this.z = z;
		this.value = value;
	}

	/** Значение, если последним запомнено оно и для этого же ключа; памятка после вызова пуста в любом случае. */
	public V recall(Object a, Object b, int x, int y, int z) {
		V v = value;
		if (v == null) return null;
		boolean same = this.a == a && this.b == b && this.x == x && this.y == y && this.z == z;
		value = null;
		this.a = this.b = null;
		return same ? v : null;
	}
}
