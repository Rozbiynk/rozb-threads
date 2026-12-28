package pw.rozb.mc.threads.area.util;

import it.unimi.dsi.fastutil.longs.AbstractLong2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectFunction;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.objects.AbstractObjectCollection;
import it.unimi.dsi.fastutil.objects.AbstractObjectSet;
import it.unimi.dsi.fastutil.objects.ObjectCollection;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import it.unimi.dsi.fastutil.objects.ObjectSet;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.function.LongFunction;

/**
 * Потокобезопасная примитивная карта {@code long → V} с интерфейсом fastutil — без упаковки {@code long} в
 * {@code Long} и без блокировок на чтении ({@link #get}, {@link #containsKey}). Для общих на мир реестров, которые
 * читаются потоками областей на каждом шаге и редко меняются (секции сущностей, кэш игроков у чанка).
 *
 * <p><b>Устройство.</b> Хэш-таблица цепочек: чтение без блокировок и аллокаций через {@code volatile}-массив и
 * {@code acquire}-чтение головы цепочки; редкие записи и расширение — под монитором карты. При расширении в новую
 * таблицу создаются новые узлы, поэтому старая таблица остаётся неизменяемым снимком для идущих в этот момент чтений
 * и обходов. При удалении {@code next} удалённого узла не зануляется, чтобы читатель на этом узле не потерял хвост
 * цепочки. Обходы слабо согласованы, как у {@code ConcurrentHashMap}. Значения {@code null} не хранит. Чистая Java.
 */
public final class ConcurrentLong2ObjectMap<V> extends AbstractLong2ObjectMap<V> {
	private static final int INITIAL_CAPACITY = 64;
	private static final int MAX_CAPACITY = 1 << 30;
	private static final VarHandle TABLE_VH = MethodHandles.arrayElementVarHandle(Node[].class);

	private static final class Node<V> {
		final long key;
		volatile V val;
		volatile Node<V> next;

		Node(long key, V val, Node<V> next) {
			this.key = key;
			this.val = val;
			this.next = next;
		}
	}

	private volatile Node<V>[] table = newTable(INITIAL_CAPACITY);
	private volatile int size;
	private int threshold = INITIAL_CAPACITY - (INITIAL_CAPACITY >>> 2);

	@SuppressWarnings("unchecked")
	private static <V> Node<V>[] newTable(int cap) {
		return (Node<V>[]) new Node[cap];
	}

	private static int index(long key, int mask) {
		long h = key * 0x9E3779B97F4A7C15L;
		return (int) (h ^ (h >>> 32)) & mask;
	}

	@SuppressWarnings("unchecked")
	private static <V> Node<V> getSlot(Node<V>[] tab, int idx) {
		return (Node<V>) TABLE_VH.getAcquire(tab, idx);
	}

	private static <V> void setSlot(Node<V>[] tab, int idx, Node<V> node) {
		TABLE_VH.setRelease(tab, idx, node);
	}

	@Override
	public V get(long key) {
		Node<V>[] tab = table;
		for (Node<V> e = getSlot(tab, index(key, tab.length - 1)); e != null; e = e.next) {
			if (e.key == key) {
				V v = e.val;
				return v != null ? v : defRetValue;
			}
		}
		return defRetValue;
	}

	@Override
	public boolean containsKey(long key) {
		Node<V>[] tab = table;
		for (Node<V> e = getSlot(tab, index(key, tab.length - 1)); e != null; e = e.next) {
			if (e.key == key) return e.val != null;
		}
		return false;
	}

	@Override
	public synchronized V put(long key, V value) {
		Objects.requireNonNull(value);
		Node<V>[] tab = table;
		int idx = index(key, tab.length - 1);
		Node<V> head = tab[idx];
		for (Node<V> e = head; e != null; e = e.next) {
			if (e.key == key) {
				V old = e.val;
				e.val = value;
				return old != null ? old : defRetValue;
			}
		}
		setSlot(tab, idx, new Node<>(key, value, head));
		int n = size + 1;
		size = n;
		if (n > threshold) resize(tab);
		return defRetValue;
	}

	@Override
	public synchronized V remove(long key) {
		Node<V>[] tab = table;
		int idx = index(key, tab.length - 1);
		Node<V> prev = null;
		for (Node<V> e = tab[idx]; e != null; prev = e, e = e.next) {
			if (e.key == key) {
				V old = e.val;
				e.val = null;
				if (prev == null) setSlot(tab, idx, e.next);
				else prev.next = e.next;
				size--;
				return old != null ? old : defRetValue;
			}
		}
		return defRetValue;
	}

	@Override
	public V computeIfAbsent(long key, LongFunction<? extends V> mapping) {
		Objects.requireNonNull(mapping);
		V v = findPresent(key);
		if (v != null) return v;
		synchronized (this) {
			v = findPresentLocked(key);
			if (v != null) return v;
			v = mapping.apply(key);
			if (v == null) return defRetValue;
			return insertIfStillAbsent(key, v);
		}
	}

	@Override
	public V computeIfAbsent(long key, Long2ObjectFunction<? extends V> mapping) {
		Objects.requireNonNull(mapping);
		V v = findPresent(key);
		if (v != null) return v;
		synchronized (this) {
			v = findPresentLocked(key);
			if (v != null) return v;
			if (!mapping.containsKey(key)) return defRetValue;
			v = mapping.get(key);
			if (v == null) return defRetValue;
			return insertIfStillAbsent(key, v);
		}
	}

	private V findPresent(long key) {
		Node<V>[] tab = table;
		for (Node<V> e = getSlot(tab, index(key, tab.length - 1)); e != null; e = e.next) {
			if (e.key == key) return e.val;
		}
		return null;
	}

	private V findPresentLocked(long key) {
		Node<V>[] tab = table;
		for (Node<V> e = tab[index(key, tab.length - 1)]; e != null; e = e.next) {
			if (e.key == key) return e.val;
		}
		return null;
	}

	/** Вставка после {@code mapping}: перечитывает {@link #table} на случай рекурсивной правки карты внутри {@code mapping}. */
	private V insertIfStillAbsent(long key, V value) {
		Node<V>[] tab = table;
		int idx = index(key, tab.length - 1);
		Node<V> head = tab[idx];
		for (Node<V> e = head; e != null; e = e.next) {
			if (e.key == key && e.val != null) return e.val;
		}
		setSlot(tab, idx, new Node<>(key, value, head));
		int n = size + 1;
		size = n;
		if (n > threshold) resize(tab);
		return value;
	}

	private void resize(Node<V>[] oldTab) {
		int oldCap = oldTab.length;
		if (oldCap >= MAX_CAPACITY) {
			threshold = Integer.MAX_VALUE;
			return;
		}
		int newCap = oldCap << 1;
		int mask = newCap - 1;
		Node<V>[] nt = newTable(newCap);
		for (Node<V> head : oldTab) {
			for (Node<V> e = head; e != null; e = e.next) {
				V v = e.val;
				if (v == null) continue;
				int idx = index(e.key, mask);
				nt[idx] = new Node<>(e.key, v, nt[idx]);
			}
		}
		threshold = newCap - (newCap >>> 2);
		table = nt;
	}

	@Override
	public int size() {
		return size;
	}

	@Override
	public boolean isEmpty() {
		return size == 0;
	}

	@Override
	public synchronized void clear() {
		table = newTable(INITIAL_CAPACITY);
		threshold = INITIAL_CAPACITY - (INITIAL_CAPACITY >>> 2);
		size = 0;
	}

	@Override
	public ObjectSet<Long2ObjectMap.Entry<V>> long2ObjectEntrySet() {
		return new AbstractObjectSet<>() {
			@Override
			public ObjectIterator<Long2ObjectMap.Entry<V>> iterator() {
				Node<V>[] tab = table;
				return new ObjectIterator<>() {
					private int bucket;
					private Node<V> cur;
					private long nextKey;
					private V nextVal;
					private boolean hasNext = advance();
					private long lastKey;
					private boolean canRemove;

					private boolean advance() {
						while (true) {
							while (cur == null) {
								if (bucket >= tab.length) return false;
								cur = getSlot(tab, bucket++);
							}
							Node<V> n = cur;
							cur = n.next;
							V v = n.val;
							if (v != null) {
								nextKey = n.key;
								nextVal = v;
								return true;
							}
						}
					}

					@Override
					public boolean hasNext() {
						return hasNext;
					}

					@Override
					public Long2ObjectMap.Entry<V> next() {
						if (!hasNext) throw new NoSuchElementException();
						long k = nextKey;
						V v = nextVal;
						lastKey = k;
						canRemove = true;
						hasNext = advance();
						return new BasicEntry<>(k, v);
					}

					@Override
					public void remove() {
						if (!canRemove) throw new IllegalStateException();
						canRemove = false;
						ConcurrentLong2ObjectMap.this.remove(lastKey);
					}
				};
			}

			@Override
			public int size() {
				return size;
			}
		};
	}

	@Override
	public ObjectCollection<V> values() {
		return new AbstractObjectCollection<>() {
			@Override
			public ObjectIterator<V> iterator() {
				Node<V>[] tab = table;
				return new ObjectIterator<>() {
					private int bucket;
					private Node<V> cur;
					private long nextKey;
					private V nextVal;
					private boolean hasNext = advance();
					private long lastKey;
					private boolean canRemove;

					private boolean advance() {
						while (true) {
							while (cur == null) {
								if (bucket >= tab.length) return false;
								cur = getSlot(tab, bucket++);
							}
							Node<V> n = cur;
							cur = n.next;
							V v = n.val;
							if (v != null) {
								nextKey = n.key;
								nextVal = v;
								return true;
							}
						}
					}

					@Override
					public boolean hasNext() {
						return hasNext;
					}

					@Override
					public V next() {
						if (!hasNext) throw new NoSuchElementException();
						long k = nextKey;
						V v = nextVal;
						lastKey = k;
						canRemove = true;
						hasNext = advance();
						return v;
					}

					@Override
					public void remove() {
						if (!canRemove) throw new IllegalStateException();
						canRemove = false;
						ConcurrentLong2ObjectMap.this.remove(lastKey);
					}
				};
			}

			@Override
			public int size() {
				return size;
			}

			@Override
			public boolean isEmpty() {
				return size == 0;
			}

			@Override
			public void clear() {
				ConcurrentLong2ObjectMap.this.clear();
			}
		};
	}
}
