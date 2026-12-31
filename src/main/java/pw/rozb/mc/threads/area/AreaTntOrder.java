package pw.rozb.mc.threads.area;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import java.util.Arrays;
import java.util.List;
import java.util.Queue;
import java.util.function.Consumer;
import java.util.function.ObjIntConsumer;
import java.util.function.ObjLongConsumer;
import java.util.function.ToLongFunction;

/**
 * Общий порядок тиков с зажжённым динамитом. Внутри области уже действует порядок списка мира, между областями
 * и главным потоком — нет. Поэтому забираем на главный поток конфликтующие области целиком, до запуска работников.
 * Смотрим весь путь за тик в XZ, в том числе у целей взрыва. Высота и оставшееся время до взрыва не отсекают цель.
 *
 * <p>Один экземпляр на главном потоке, буферы переиспользуются между мирами. Чистая Java.
 */
final class AreaTntOrder {
	/** У главного потока нет исходной области. X = Integer.MIN_VALUE недостижим делением координаты блока на сторону. */
	private static final long MAIN = Long.MIN_VALUE;
	private final LongOpenHashSet promotedAreas = new LongOpenHashSet();
	private final LongArrayList promotedQueue = new LongArrayList();
	private final LongOpenHashSet checkedNeighbors = new LongOpenHashSet();
	/** Область → начало четвёрки minX, minZ, maxX, maxZ в общем массиве. */
	private final Long2IntOpenHashMap index = new Long2IntOpenHashMap();
	/** Ключи нынешнего тика, чтобы после большого карьера не обходить всю ёмкость карты. */
	private final LongArrayList boxAreas = new LongArrayList();
	private double[] boxes = new double[4 * 16];
	private int tntCount, remaining;
	private double side, speedLimit;
	private boolean fallbackAll;

	AreaTntOrder() {
		index.defaultReturnValue(-1);
	}

	boolean active() {
		return tntCount != 0;
	}

	/**
	 * Первый шаг совмещён с раскладкой. Динамит главного потока (даже единственный в мире) и взрыв через границу
	 * забирают все задетые области. Объединённую коробку храним и у них — к ним тоже может въехать сосед.
	 * У пассажира движение берём от корневого транспорта, силу — от самого динамита.
	 */
	void tnt(int size, boolean main, double x, double y, double z, double vx, double vy, double vz, float power) {
		if (tntCount++ == 0) {
			side = 16.0 * size;
			speedLimit = AreaSpeed.limit(size);
		}
		if (fallbackAll) return;
		// Помимо коробки взрыва и полосы у края оставляем три блока на толчок до своей очереди (pushedOut).
		double pad = 2.0 * power + 1.0 + AreaSpeed.BORDER_BLOCKS + 3.0;
		if (!(power >= 0 && power <= 32) || !Double.isFinite(y) || !Double.isFinite(vy)
				|| unsafe(x, z, vx, vz, pad) || pad + Math.max(Math.abs(vx), Math.abs(vz)) > side) {
			fallbackAll = true;
			return;
		}
		double x0 = Math.min(x, x + vx) - pad, x1 = Math.max(x, x + vx) + pad;
		double z0 = Math.min(z, z + vz) - pad, z1 = Math.max(z, z + vz) + pad;
		int ax0 = area(x0), ax1 = area(x1), az0 = area(z0), az1 = area(z1);
		boolean move = main || ax0 != ax1 || az0 != az1;
		for (int ax = ax0; ax <= ax1; ax++) {
			for (int az = az0; az <= az1; az++) {
				long a = AreaGrid.key(ax, az);
				include(a, x0, z0, x1, z1);
				if (move) promote(a);
			}
		}
	}

	private void include(long a, double x0, double z0, double x1, double z1) {
		int i = index.get(a);
		if (i < 0) {
			i = index.size() * 4;
			index.put(a, i);
			boxAreas.add(a);
			remaining++;
			if (i == boxes.length) boxes = Arrays.copyOf(boxes, i * 2);
			boxes[i] = x0;
			boxes[i + 1] = z0;
			boxes[i + 2] = x1;
			boxes[i + 3] = z1;
		} else {
			boxes[i] = Math.min(boxes[i], x0);
			boxes[i + 1] = Math.min(boxes[i + 1], z0);
			boxes[i + 2] = Math.max(boxes[i + 2], x1);
			boxes[i + 3] = Math.max(boxes[i + 3], z1);
		}
	}

	private int area(double block) {
		return (int) Math.floor(block / side);
	}

	private boolean unsafe(double x, double z, double vx, double vz, double pad) {
		// За пределами координат блока не допускаем насыщения int и переполнения счётчика обхода.
		return !(Math.abs(x) <= Integer.MAX_VALUE && Math.abs(z) <= Integer.MAX_VALUE && pad >= 0 && pad <= side)
			|| AreaSpeed.fast(vx, vz, speedLimit);
	}

	private void promote(long a) {
		if (!promotedAreas.add(a)) return;
		promotedQueue.add(a);
		if (index.containsKey(a)) remaining--;
	}

	/** MinecartTNT.explode: к базе из NBT прибавляется до factor × 1,5 × min(скорость, 5). */
	static double minecartExtra(float base, float factor) {
		return Math.max(16.0, 2.0 * (float) (base + 7.5 * factor) + 1.0);
	}

	/** Цель на главном потоке или из соседней области. Внутри одной области порядок списка уже соблюдён. */
	void entity(long from, double x, double z, double vx, double vz, double width, double minExtra) {
		double extra = Math.max(Math.max(2.0, width * 0.5 + 1.5), minExtra);
		if (unsafe(x, z, vx, vz, extra)) {
			// Неизвестная дальность у цели — забираем её и все оставшиеся области с TNT.
			if (from != MAIN) promote(from);
			for (int i = 0; remaining > 0 && i < boxAreas.size(); i++) promote(boxAreas.getLong(i));
			return;
		}
		double x0 = Math.min(x, x + vx) - extra, x1 = Math.max(x, x + vx) + extra;
		double z0 = Math.min(z, z + vz) - extra, z1 = Math.max(z, z + vz) + extra;
		int ax0 = area(x0), ax1 = area(x1), az0 = area(z0), az1 = area(z1);
		if (from != MAIN && ax0 == ax1 && az0 == az1) return;
		for (int ax = ax0; ax <= ax1; ax++) {
			for (int az = az0; az <= az1; az++) {
				long a = AreaGrid.key(ax, az);
				if (a == from) continue;
				int i = index.get(a);
				if (i >= 0 && x1 >= boxes[i] && z1 >= boxes[i + 1] && x0 <= boxes[i + 2] && z0 <= boxes[i + 3]) {
					promote(a);
					if (from != MAIN) promote(from);
				}
			}
		}
	}

	/**
	 * Второй шаг — исходный список главного потока, третий — очередь забранных областей. Проверять повторно сами
	 * TNT не нужно: коробка, дошедшая до соседней области, уже забрала обе на первом шаге. А вот обычная сущность
	 * из забранной области может въехать в соседнюю. Каждая область попадает в очередь один раз, на сущность —
	 * ограниченное число ключей сетки, без перебора всех TNT. Возвращает число перенесённых сущностей.
	 */
	<T> int promote(Long2ObjectMap<? extends List<T>> byArea, List<T> main, ObjLongConsumer<T> check) {
		if (!active() || byArea.isEmpty()) return 0;
		int moved = 0;
		if (fallbackAll) {
			for (List<T> bucket : byArea.values()) moved += bucket.size();
			byArea.clear();
			return moved;
		}
		for (int i = 0; remaining > 0 && i < main.size(); i++) check.accept(main.get(i), MAIN);
		int head = 0;
		while (head < promotedQueue.size()) {
			// При записи TNT раскладка была ещё не готова. У задетой области могло не оказаться своего списка.
			List<T> bucket = byArea.remove(promotedQueue.getLong(head++));
			if (bucket == null) continue;
			moved += bucket.size();
			for (int i = 0; remaining > 0 && i < bucket.size(); i++) check.accept(bucket.get(i), MAIN);
		}
		if (!byArea.isEmpty()) {
			incoming(byArea, check);
			// Все возможные входящие связи уже проверены с обеих сторон. Осталось снять вновь отмеченные списки.
			while (head < promotedQueue.size()) {
				List<T> bucket = byArea.remove(promotedQueue.getLong(head++));
				if (bucket != null) moved += bucket.size();
			}
		}
		return moved;
	}

	/**
	 * Обратное направление: взрыв до границы не достаёт, но за тик в его радиус въезжает моб из другой области.
	 * При раздаче по весу он может обогнать TNT, даже если оба остались в пуле. Скорость меньше стороны, запас
	 * не больше стороны — хватает двух колец. Каждую оставшуюся область проверяем не более раза, даже если она
	 * граничит с несколькими коробками. Проверяем весь список и после первого совпадения: он может связать два TNT.
	 */
	private <T> void incoming(Long2ObjectMap<? extends List<T>> byArea, ObjLongConsumer<T> check) {
		if (boxAreas.size() == 1 && byArea.size() == 1 && byArea.containsKey(boxAreas.getLong(0))) return;
		for (int k = 0; k < boxAreas.size(); k++) {
			long a = boxAreas.getLong(k);
			for (int dx = -2; dx <= 2; dx++) {
				for (int dz = -2; dz <= 2; dz++) {
					if (dx == 0 && dz == 0) continue;
					long from = AreaGrid.key(AreaGrid.x(a) + dx, AreaGrid.z(a) + dz);
					List<T> bucket = byArea.get(from);
					if (bucket == null || !checkedNeighbors.add(from)) continue;
					for (int i = 0; i < bucket.size(); i++) check.accept(bucket.get(i), from);
				}
			}
		}
	}

	/**
	 * Старый main — подпоследовательность того же обхода по ссылкам. Восстанавливаем порядок без повторной
	 * классификации. Для старой записи передаём её индекс (сохранить причину), для новой — минус один.
	 */
	<T> void merge(Consumer<Consumer<T>> list, List<T> main, ToLongFunction<T> area, ObjIntConsumer<T> append) {
		int[] mi = {0};
		list.accept(e -> {
			if (mi[0] < main.size() && e == main.get(mi[0])) append.accept(e, mi[0]++);
			else if (fallbackAll || promotedAreas.contains(area.applyAsLong(e))) append.accept(e, -1);
		});
		if (mi[0] != main.size()) throw new IllegalStateException("Список тика изменился при раскладке TNT");
	}

	/**
	 * Несколько взрывов до очереди B могут вытолкнуть её за полосу уже внутри тика. Отложив только B в списке
	 * A, B, C, получили бы A, C, B. В области с TNT после барьера доигрываем весь остаток в порядке этой области.
	 * Порядок относительно других областей и главного потока на этом этапе уже не восстановить.
	 *
	 * @return индекс следующей сущности для работника
	 */
	static <T> int deferFrom(List<T> bucket, int from, boolean hasTnt, Queue<T> deferred) {
		int end = hasTnt ? bucket.size() : from + 1;
		for (int i = from; i < end; i++) deferred.add(bucket.get(i));
		return end;
	}

	void clear() {
		if (!active()) return;
		tntCount = remaining = 0;
		fallbackAll = false;
		promotedAreas.clear();
		promotedQueue.clear();
		checkedNeighbors.clear();
		boxAreas.clear();
		index.clear();
	}
}
