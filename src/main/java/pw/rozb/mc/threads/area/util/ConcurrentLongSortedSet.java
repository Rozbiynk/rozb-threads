package pw.rozb.mc.threads.area.util;

import it.unimi.dsi.fastutil.longs.AbstractLongSortedSet;
import it.unimi.dsi.fastutil.longs.LongBidirectionalIterator;
import it.unimi.dsi.fastutil.longs.LongComparator;
import it.unimi.dsi.fastutil.longs.LongSortedSet;

import java.util.Iterator;
import java.util.NavigableSet;
import java.util.concurrent.ConcurrentSkipListSet;

/**
 * Потокобезопасное упорядоченное множество {@code long} с интерфейсом fastutil поверх {@link ConcurrentSkipListSet} —
 * индекс секций сущностей мира: его обходят выборки сущностей всех потоков областей, а меняет любой из них. Обходы
 * слабо согласованы; назад итератор не ходит (ваниль обходит только вперёд). Чистая Java.
 */
public final class ConcurrentLongSortedSet extends AbstractLongSortedSet {
	private final NavigableSet<Long> set;

	public ConcurrentLongSortedSet() {
		this(new ConcurrentSkipListSet<>());
	}

	private ConcurrentLongSortedSet(NavigableSet<Long> set) {
		this.set = set;
	}

	@Override
	public boolean contains(long k) {
		return set.contains(k);
	}

	@Override
	public boolean add(long k) {
		return set.add(k);
	}

	@Override
	public boolean remove(long k) {
		return set.remove(k);
	}

	@Override
	public int size() {
		return set.size();
	}

	@Override
	public boolean isEmpty() {
		return set.isEmpty();
	}

	@Override
	public void clear() {
		set.clear();
	}

	@Override
	public LongBidirectionalIterator iterator() {
		return wrap(set.iterator());
	}

	@Override
	public LongBidirectionalIterator iterator(long from) {
		// как у fastutil: обход начинается с первого элемента больше from
		return wrap(set.tailSet(from, false).iterator());
	}

	private static LongBidirectionalIterator wrap(Iterator<Long> it) {
		return new LongBidirectionalIterator() {
			@Override
			public boolean hasNext() {
				return it.hasNext();
			}

			@Override
			public long nextLong() {
				return it.next();
			}

			@Override
			public boolean hasPrevious() {
				throw new UnsupportedOperationException("обход назад не поддерживается");
			}

			@Override
			public long previousLong() {
				throw new UnsupportedOperationException("обход назад не поддерживается");
			}

			@Override
			public void remove() {
				it.remove();
			}
		};
	}

	@Override
	public LongSortedSet subSet(long from, long to) {
		return new ConcurrentLongSortedSet(set.subSet(from, true, to, false));
	}

	@Override
	public LongSortedSet headSet(long to) {
		return new ConcurrentLongSortedSet(set.headSet(to, false));
	}

	@Override
	public LongSortedSet tailSet(long from) {
		return new ConcurrentLongSortedSet(set.tailSet(from, true));
	}

	@Override
	public LongComparator comparator() {
		return null;
	}

	@Override
	public long firstLong() {
		return set.first();
	}

	@Override
	public long lastLong() {
		return set.last();
	}
}
