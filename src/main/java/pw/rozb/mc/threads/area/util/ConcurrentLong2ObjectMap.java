package pw.rozb.mc.threads.area.util;

import it.unimi.dsi.fastutil.longs.AbstractLong2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectFunction;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.objects.AbstractObjectSet;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import it.unimi.dsi.fastutil.objects.ObjectSet;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongFunction;

/**
 * Потокобезопасная карта {@code long → V} с интерфейсом fastutil поверх {@link ConcurrentHashMap} — для общих на мир
 * реестров, которые читают и меняют потоки разных областей (секции сущностей). Обходы слабо согласованы, как у
 * {@code ConcurrentHashMap}. Значения {@code null} не хранит. Чистая Java.
 */
public final class ConcurrentLong2ObjectMap<V> extends AbstractLong2ObjectMap<V> {
	private final ConcurrentHashMap<Long, V> map = new ConcurrentHashMap<>();

	@Override
	public V get(long key) {
		V v = map.get(key);
		return v == null ? defRetValue : v;
	}

	@Override
	public boolean containsKey(long key) {
		return map.containsKey(key);
	}

	@Override
	public V put(long key, V value) {
		V old = map.put(key, value);
		return old == null ? defRetValue : old;
	}

	@Override
	public V remove(long key) {
		V old = map.remove(key);
		return old == null ? defRetValue : old;
	}

	@Override
	public V computeIfAbsent(long key, LongFunction<? extends V> mapping) {
		V v = map.get(key);
		if (v != null) return v;
		v = map.computeIfAbsent(key, k -> mapping.apply(k));
		return v == null ? defRetValue : v;
	}

	@Override
	public V computeIfAbsent(long key, Long2ObjectFunction<? extends V> mapping) {
		V v = map.get(key);
		if (v != null) return v;
		v = map.computeIfAbsent(key, k -> mapping.containsKey(k) ? mapping.get(k.longValue()) : null);
		return v == null ? defRetValue : v;
	}

	@Override
	public int size() {
		return map.size();
	}

	@Override
	public boolean isEmpty() {
		return map.isEmpty();
	}

	@Override
	public void clear() {
		map.clear();
	}

	@Override
	public ObjectSet<Long2ObjectMap.Entry<V>> long2ObjectEntrySet() {
		return new AbstractObjectSet<>() {
			@Override
			public ObjectIterator<Long2ObjectMap.Entry<V>> iterator() {
				Iterator<Map.Entry<Long, V>> it = map.entrySet().iterator();
				return new ObjectIterator<>() {
					@Override
					public boolean hasNext() {
						return it.hasNext();
					}

					@Override
					public Long2ObjectMap.Entry<V> next() {
						Map.Entry<Long, V> e = it.next();
						return new BasicEntry<>(e.getKey(), e.getValue());
					}

					@Override
					public void remove() {
						it.remove();
					}
				};
			}

			@Override
			public int size() {
				return map.size();
			}
		};
	}
}
