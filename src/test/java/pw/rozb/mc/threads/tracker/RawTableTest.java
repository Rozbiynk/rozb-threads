package pw.rozb.mc.threads.tracker;

import it.unimi.dsi.fastutil.objects.Reference2LongMap;
import it.unimi.dsi.fastutil.objects.Reference2LongOpenHashMap;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RawTableTest {
	/** Обход таблицы по убыванию ячейки — те же записи в том же порядке, что итератор fastutil (порядок VMP). */
	@Test
	void descendingCellsMatchIterator() {
		assertEquals("", RawTable.problem());
		Random rnd = new Random(42);
		for (int round = 0; round < 200; round++) {
			Reference2LongOpenHashMap<Object> m = new Reference2LongOpenHashMap<>();
			List<Object> live = new ArrayList<>();
			int ops = 1 + rnd.nextInt(5000);
			for (int k = 0; k < ops; k++) {
				// добавления и удаления вперемешку: удаление сдвигает ключи, рост и сжатие пересоздают таблицу
				if (live.isEmpty() || rnd.nextInt(3) != 0) {
					Object o = new Object();
					m.put(o, rnd.nextLong());
					live.add(o);
				} else {
					m.removeLong(live.remove(rnd.nextInt(live.size())));
				}
			}
			assertTrue(RawTable.usable(m));
			Object[] keys = RawTable.keys(m);
			long[] vals = RawTable.values(m);
			assertEquals(keys.length, vals.length);
			List<Object> byIterator = new ArrayList<>();
			List<Long> valsByIterator = new ArrayList<>();
			for (Reference2LongMap.Entry<Object> e : m.reference2LongEntrySet()) {
				byIterator.add(e.getKey());
				valsByIterator.add(e.getLongValue());
			}
			List<Object> byCells = new ArrayList<>();
			List<Long> valsByCells = new ArrayList<>();
			for (int i = keys.length - 2; i >= 0; i--) {
				if (keys[i] == null) continue;
				byCells.add(keys[i]);
				valsByCells.add(vals[i]);
			}
			assertEquals(byIterator.size(), byCells.size(), "раунд " + round);
			for (int i = 0; i < byCells.size(); i++) assertSame(byIterator.get(i), byCells.get(i), "раунд " + round + ", запись " + i);
			assertEquals(valsByIterator, valsByCells);
			assertEquals(m.size(), byCells.size());
		}
	}

	/** Запись в ячейку значений — то же, что {@code put} имеющегося ключа: таблица та же, карта видит новое значение. */
	@Test
	void valueWriteIsPut() {
		Reference2LongOpenHashMap<Object> m = new Reference2LongOpenHashMap<>();
		Object[] objs = new Object[3000];
		for (int i = 0; i < objs.length; i++) m.put(objs[i] = new Object(), i);
		Object[] keys = RawTable.keys(m);
		long[] vals = RawTable.values(m);
		for (int i = keys.length - 2; i >= 0; i--) if (keys[i] != null) vals[i] = vals[i] * 10 + 7;
		assertSame(keys, RawTable.keys(m));
		for (int i = 0; i < objs.length; i++) assertEquals(i * 10L + 7, m.getLong(objs[i]));
	}

	@Test
	void notUsableWithNullKeyOrSubclass() {
		Reference2LongOpenHashMap<Object> m = new Reference2LongOpenHashMap<>();
		m.put(new Object(), 1);
		m.put(null, 2);
		assertFalse(RawTable.usable(m));
		m.removeLong(null);
		assertTrue(RawTable.usable(m));
		assertFalse(RawTable.usable(new Reference2LongOpenHashMap<Object>() {
		}));
	}
}
