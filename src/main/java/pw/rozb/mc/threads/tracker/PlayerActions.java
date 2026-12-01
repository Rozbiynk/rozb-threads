package pw.rozb.mc.threads.tracker;

import java.util.Arrays;

/**
 * Итог шага 1 фазы трекера по одному игроку — список действий в порядке цикла VMP ({@code NearbyEntityTracking.tick0}):
 * сначала обход набора игрока (трекер остался в зоне — «обработать», выпал — «убрать»), затем новые трекеры зоны
 * («обработать» с пометкой «добавить в набор»). Пишет его только поток, считающий этого игрока, читает главный поток
 * после барьера. Массивы переиспользуются между тиками. Чистая Java.
 *
 * <p>Кодировка действия: {@code >= 0} — «обработать» трекер с номером {@code slot}: {@code slot << 2 | новый << 1 |
 * смена}, где «новый» — трекера не было в наборе игрока, «смена» — видимость пары по формуле разошлась с
 * {@code seenBy} (нужен {@code updatePlayer}); {@code < 0} — «убрать» трекер {@code removed[-(код + 1)]}.
 */
public final class PlayerActions {
	public static final int FLIP = 1, NEW = 2;

	int[] acts = new int[64];
	int size;
	Object[] removed = new Object[8];
	int removedSize;
	/** Игрок сдвинулся с прошлого тика (VMP {@code vmpTracking$isPositionUpdated}), прочитано до обновления. */
	boolean moved;
	/** Сколько пар в этом тике требовали {@code updatePlayer} по смене видимости. */
	int flips;
	/** Номера действий, которые что-то меняют («убрать», «смена», «новый») — режиму full не нужно обходить все пары. */
	int[] changes = new int[16];
	int changeCount;

	public void clear() {
		size = 0;
		if (removedSize > 0) Arrays.fill(removed, 0, removedSize, null);
		removedSize = 0;
		moved = false;
		flips = 0;
		changeCount = 0;
	}

	private void change(int index) {
		if (changeCount == changes.length) changes = Arrays.copyOf(changes, changes.length * 2);
		changes[changeCount++] = index;
	}

	public void handle(int slot, boolean isNew, boolean flip) {
		if (slot < 0 || slot > (Integer.MAX_VALUE >> 2)) throw new IllegalArgumentException("номер трекера вне диапазона: " + slot);
		if (size == acts.length) acts = Arrays.copyOf(acts, acts.length * 2);
		if (flip || isNew) change(size);
		acts[size++] = slot << 2 | (isNew ? NEW : 0) | (flip ? FLIP : 0);
		if (flip) flips++;
	}

	public void remove(Object tracker) {
		if (removedSize == removed.length) removed = Arrays.copyOf(removed, removed.length * 2);
		removed[removedSize] = tracker;
		if (size == acts.length) acts = Arrays.copyOf(acts, acts.length * 2);
		change(size);
		acts[size++] = -(removedSize + 1);
		removedSize++;
	}

	public int size() {
		return size;
	}

	/** Сколько действий что-то меняют; {@link #changeAt} — номер такого действия в общем списке (по порядку). */
	public int changeCount() {
		return changeCount;
	}

	public int changeAt(int i) {
		return changes[i];
	}

	public int act(int i) {
		return acts[i];
	}

	public boolean moved() {
		return moved;
	}

	public void moved(boolean m) {
		moved = m;
	}

	public int flips() {
		return flips;
	}

	public int removes() {
		return removedSize;
	}

	public static boolean isRemove(int act) {
		return act < 0;
	}

	public static int slot(int act) {
		return act >>> 2;
	}

	public static boolean isNew(int act) {
		return (act & NEW) != 0;
	}

	public static boolean isFlip(int act) {
		return (act & FLIP) != 0;
	}

	public Object removed(int act) {
		return removed[-act - 1];
	}
}
