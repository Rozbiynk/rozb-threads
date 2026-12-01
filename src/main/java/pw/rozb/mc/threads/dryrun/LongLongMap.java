package pw.rozb.mc.threads.dryrun;

import java.util.Arrays;

/**
 * Словарь «long → сумма long» с открытой адресацией: без упаковки чисел в объекты, только сложение. Ключ
 * {@link Long#MIN_VALUE} зарезервирован под пустую ячейку (ключи сухого прогона его не дают). Не потокобезопасен.
 */
final class LongLongMap {
	static final long EMPTY = Long.MIN_VALUE;

	private long[] keys;
	private long[] vals;
	private int size;
	private int mask;

	LongLongMap(int expected) {
		int cap = Integer.highestOneBit(Math.max(16, expected * 2) - 1) << 1;
		keys = new long[cap];
		vals = new long[cap];
		Arrays.fill(keys, EMPTY);
		mask = cap - 1;
	}

	private static int slot(long k, int mask) {
		long h = k * 0x9E3779B97F4A7C15L;
		return (int) (h ^ (h >>> 32)) & mask;
	}

	/** Прибавить {@code v} к значению ключа (нет ключа — завести с {@code v}). */
	void add(long k, long v) {
		if (k == EMPTY) throw new IllegalArgumentException("зарезервированный ключ");
		int i = slot(k, mask);
		while (true) {
			long kk = keys[i];
			if (kk == k) {
				vals[i] += v;
				return;
			}
			if (kk == EMPTY) {
				keys[i] = k;
				vals[i] = v;
				if (++size * 2 > keys.length) grow();
				return;
			}
			i = (i + 1) & mask;
		}
	}

	/** Значение ключа; нет ключа — 0. */
	long get(long k) {
		int i = slot(k, mask);
		while (true) {
			long kk = keys[i];
			if (kk == k) return vals[i];
			if (kk == EMPTY) return 0;
			i = (i + 1) & mask;
		}
	}

	boolean contains(long k) {
		int i = slot(k, mask);
		while (true) {
			long kk = keys[i];
			if (kk == k) return true;
			if (kk == EMPTY) return false;
			i = (i + 1) & mask;
		}
	}

	int size() {
		return size;
	}

	interface Visitor {
		void accept(long key, long value);
	}

	void forEach(Visitor v) {
		for (int i = 0; i < keys.length; i++) if (keys[i] != EMPTY) v.accept(keys[i], vals[i]);
	}

	private void grow() {
		long[] ok = keys, ov = vals;
		int cap = ok.length * 2;
		keys = new long[cap];
		vals = new long[cap];
		Arrays.fill(keys, EMPTY);
		mask = cap - 1;
		for (int j = 0; j < ok.length; j++) {
			if (ok[j] == EMPTY) continue;
			int i = slot(ok[j], mask);
			while (keys[i] != EMPTY) i = (i + 1) & mask;
			keys[i] = ok[j];
			vals[i] = ov[j];
		}
	}
}
