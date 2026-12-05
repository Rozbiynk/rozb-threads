package pw.rozb.mc.threads.area;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Цепочка соседских обновлений из потока области у края замка 3×3 («Цепочки соседских обновлений»).
 * Длина цепочки ванилью не ограничена: линия энергорельсов в BUD-состоянии гаснет вся за одно обновление, сколько бы
 * в ней ни было рельсов. Обновление блока читает соседей в пределах {@link #MARGIN_BLOCKS} (энергорельс ищет сигнал
 * на 8 рельсов в каждую сторону) и пишет сам блок; если до края замка меньше этого запаса, обновление и всё, что оно
 * породит, исполняет главный поток на барьере. Чистая Java.
 */
public final class AreaNeighborChains {
	/** Запас до края замка, блоков: поиск сигнала энергорельса (8) плюс соседи и обновления формы вокруг. */
	public static final int MARGIN_BLOCKS = 16;

	/**
	 * Запас до края замка для входа в обработчик проводов Alternate Current, блоков от позиции провода на входе. AC
	 * обсчитывает сеть провода целиком своим {@code InstantNeighborUpdater}, мимо проверки {@link #fits} на каждом
	 * обновлении; поэтому сеть, которая может выйти за запас, проверяется на входе целиком:
	 * <ul>
	 * <li>корни сети — не дальше 2 блоков по горизонтали от провода входа ({@code findRootsAround}: провод →
	 * проводящий блок рядом → провода по сторонам от него);</li>
	 * <li>провод меняет силу, только если его прежняя или новая сила шла через корень: сила не больше 15 и падает на 1
	 * за шаг провода, значит, меняются провода не дальше 14 шагов от корня; шаг провода сдвигает по горизонтали на 1 —
	 * AC пишет провода не дальше 2 + 14 = 16 блоков от входа;</li>
	 * <li>AC обновляет соседей провода до 2 блоков (как ванильный провод: соседи и их соседи) и форму соседей на 1 — блоки
	 * с обновлением от AC не дальше 16 + 2 = 18; сам AC читает до соседа провода на шаг дальше сети и его соседей
	 * (сила через проводящий блок): 2 + 15 + 2 = 19;</li>
	 * <li>блок, получивший обновление, читает и пишет в пределах {@link #MARGIN_BLOCKS} — то же допущение, что у
	 * ванильной цепочки; что он обновит дальше через мир, снова проверяет {@link #fits}.</li>
	 * </ul>
	 * Итого 18 + 16 = 34 (больше 19 — чтения самого AC). Граница верна при согласованной силе проводов (так держит
	 * ваниль); провод с силой из {@code /setblock} может продлить сеть — тогда выход за замок ловит проверка чтения
	 * чанка (нарушение), как и раньше.
	 */
	public static final int WIRE_MARGIN_BLOCKS = 2 + 14 + 2 + MARGIN_BLOCKS;

	private static final AtomicLong DEFERRED = new AtomicLong();

	private AreaNeighborChains() {
	}

	/** Обновление блока {@code x}, {@code z} помещается в замок области {@code area} с запасом. */
	public static boolean fits(long area, int x, int z, int areaSize) {
		return fits(area, x, z, areaSize, MARGIN_BLOCKS);
	}

	/** Сеть провода Alternate Current со входом в {@code x}, {@code z} помещается в замок с запасом {@link #WIRE_MARGIN_BLOCKS}. */
	public static boolean wireFits(long area, int x, int z, int areaSize) {
		return fits(area, x, z, areaSize, WIRE_MARGIN_BLOCKS);
	}

	static boolean fits(long area, int x, int z, int areaSize, int margin) {
		// замок и окрестность — прямоугольники: хватает двух противоположных углов
		return AreaGrid.owns(area, Math.floorDiv(x - margin, 16), Math.floorDiv(z - margin, 16), areaSize)
			&& AreaGrid.owns(area, Math.floorDiv(x + margin, 16), Math.floorDiv(z + margin, 16), areaSize);
	}

	public static void deferred() {
		DEFERRED.incrementAndGet();
	}

	public static long deferredCount() {
		return DEFERRED.get();
	}
}
