package pw.rozb.mc.threads.area;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Взрыв из потока области («TNT и взрывы»): помещается ли он в замок 3×3. Дальность взрыва ограничена
 * сверху его силой {@code r} ({@code ServerExplosion}): луч стартует с силой не больше {@code 1,3 × r} и теряет не меньше
 * 0,225 за шаг 0,3 блока, поэтому блоки ломаются не дальше {@code 1,733 × r}; урон и отброс получают сущности в коробке
 * {@code 2 × r + 1} вокруг центра. Сверху — запас {@link #RESERVE_BLOCKS} на последствия: соседские обновления от снесённых
 * блоков, смерть и дроп задетых сущностей, вибрация. Ванильные взрывы (сила до 7 у иссушителя) помещаются всегда, если
 * центр лежит в своей области; не помещаются сила из NBT и команд (огненный шар до 127, динамит до 128, крипер с
 * {@code ExplosionRadius} до 127) и взрыв у дальнего края замка. Такой взрыв исполняет главный поток на барьере.
 * Чистая Java.
 */
public final class AreaExplosions {
	/** Запас на последствия взрыва, блоков: тот же, что у порога скорости ({@link AreaSpeed}). */
	static final int RESERVE_BLOCKS = AreaSpeed.RESERVE_BLOCKS;

	private static final AtomicLong DEFERRED = new AtomicLong();

	private AreaExplosions() {
	}

	/** Сколько блоков по горизонтали от центра может задеть взрыв силы {@code r} вместе с последствиями. */
	static double reach(float r) {
		return 2.0 * r + 1 + RESERVE_BLOCKS;
	}

	/**
	 * Взрыв силы {@code r} с центром {@code x}, {@code z} целиком в замке области {@code area}. Не-число и бесконечность —
	 * не помещаются.
	 */
	public static boolean fits(long area, double x, double z, float r, int areaSize) {
		if (!(r >= 0) || !Double.isFinite(x) || !Double.isFinite(z)) return false;
		double d = reach(r);
		// замок — прямоугольник из 3×3 областей: хватает четырёх углов коробки
		int x0 = chunk(x - d), x1 = chunk(x + d), z0 = chunk(z - d), z1 = chunk(z + d);
		return AreaGrid.owns(area, x0, z0, areaSize) && AreaGrid.owns(area, x1, z0, areaSize)
			&& AreaGrid.owns(area, x0, z1, areaSize) && AreaGrid.owns(area, x1, z1, areaSize);
	}

	private static int chunk(double block) {
		// за пределом int координата всё равно вне замка: зажать, чтобы не перевернуться через знак
		return (int) Math.floor(Math.max(-1.0e9, Math.min(1.0e9, block)) / 16.0);
	}

	/** Взрыв ушёл на барьер; счётчик — для отчёта. */
	public static void deferred() {
		DEFERRED.incrementAndGet();
	}

	public static long deferredCount() {
		return DEFERRED.get();
	}
}
