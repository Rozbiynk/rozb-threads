package pw.rozb.mc.threads.area;

import java.util.WeakHashMap;

/**
 * Ledger ({@code TransportItemsBetweenContainersMixin}) запоминает цель медного голема в статическом
 * {@code WeakHashMap ledger$entityTargetMap}: кладёт в {@code putDownItem}, убирает в {@code stopTargetingCurrentTarget},
 * читает в {@code addItemsToContainer}. Карта одна на всех големов мира, а големы разных областей тикают одновременно;
 * {@code WeakHashMap} и при чтении меняет себя (вычищает собранные ключи). Плагин миксинов
 * ({@code ThreadsMixinPlugin}) заменяет эти вызовы вызовами отсюда — те же операции под монитором самой карты. Других
 * замков внутри нет, поэтому взаимной блокировки быть не может. Чистая Java.
 */
public final class LedgerGolemMap {
	static final String OWNER = "pw/rozb/mc/threads/area/LedgerGolemMap";

	private LedgerGolemMap() {
	}

	public static Object put(WeakHashMap<Object, Object> map, Object key, Object value) {
		synchronized (map) {
			return map.put(key, value);
		}
	}

	public static Object remove(WeakHashMap<Object, Object> map, Object key) {
		synchronized (map) {
			return map.remove(key);
		}
	}

	public static Object get(WeakHashMap<Object, Object> map, Object key) {
		synchronized (map) {
			return map.get(key);
		}
	}

	public static Object getOrDefault(WeakHashMap<Object, Object> map, Object key, Object fallback) {
		synchronized (map) {
			return map.getOrDefault(key, fallback);
		}
	}

	public static boolean containsKey(WeakHashMap<Object, Object> map, Object key) {
		synchronized (map) {
			return map.containsKey(key);
		}
	}
}
