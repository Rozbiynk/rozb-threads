package pw.rozb.mc.threads;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Кэш итоговых прав Axiom по игрокам (этап 0, п. 0.8): результат настоящей проверки живёт {@code ttl}, сброс по
 * событию смены прав — для одного игрока ({@link #invalidate}) или для всех ({@link #invalidateAll}). Чистая Java без
 * классов Minecraft: тип результата — параметр, время — наносекунды, их передаёт вызывающий.
 *
 * <p>Потокобезопасен: проверка идёт в главном потоке (а изредка — из обработки пакетов Axiom), события LuckPerms
 * приходят из его пула. Гонка «проверка началась до сброса, а закончилась после» закрыта номерами: перед проверкой
 * вызывающий берёт {@link #begin()}, сброс выдаёт новый номер, и {@link #put} не кладёт результат, начатый раньше
 * сброса этого игрока или общего сброса, — иначе старые права прожили бы ещё срок.
 */
public final class AxiomPermCache<V> {
	/** Запись: значение (null — метка сброса), номер, с которым начата проверка (или номер сброса), и время. */
	private record Entry<V>(V value, long seq, long atNanos) {
	}

	private final long ttlNanos;
	private final AtomicLong seq = new AtomicLong();
	/** Номер последнего общего сброса: записи и проверки, начатые раньше, не в счёт. */
	private volatile long clearedAt;
	private final ConcurrentHashMap<UUID, Entry<V>> map = new ConcurrentHashMap<>();

	public AxiomPermCache(long ttlNanos) {
		if (ttlNanos <= 0) throw new IllegalArgumentException("срок жизни не больше нуля: " + ttlNanos);
		this.ttlNanos = ttlNanos;
	}

	public long ttlNanos() {
		return ttlNanos;
	}

	/** Свежий результат игрока или null: нет, сброшен или старше срока. */
	public V get(UUID id, long nowNanos) {
		Entry<V> e = map.get(id);
		if (e == null || e.value == null || e.seq < clearedAt || nowNanos - e.atNanos >= ttlNanos) return null;
		return e.value;
	}

	/** Возраст записи игрока в наносекундах; -1 — записи с результатом нет. Для сверки и отладки. */
	public long ageNanos(UUID id, long nowNanos) {
		Entry<V> e = map.get(id);
		return e == null || e.value == null ? -1 : nowNanos - e.atNanos;
	}

	/** Номер начала настоящей проверки — передать в {@link #put}. */
	public long begin() {
		return seq.get();
	}

	/**
	 * Положить результат проверки, начатой с номером {@code startSeq} в момент {@code startNanos} (срок жизни
	 * считается от начала проверки). Возвращает false, если за время проверки игрока или всех сбросили — тогда
	 * результат не кладётся.
	 */
	public boolean put(UUID id, V value, long startSeq, long startNanos) {
		if (value == null) throw new IllegalArgumentException("пустой результат");
		if (startSeq < clearedAt) return false;
		boolean[] stored = {false};
		map.compute(id, (k, old) -> {
			// clearedAt перечитывается под замком записи: общий сброс между проверкой выше и этой строкой
			if ((old != null && old.seq > startSeq) || startSeq < clearedAt) return old;
			stored[0] = true;
			return new Entry<>(value, startSeq, startNanos);
		});
		return stored[0];
	}

	/** Сбросить игрока: права сменились. Проверки, начатые до этого, результат уже не положат. */
	public void invalidate(UUID id, long nowNanos) {
		long s = seq.incrementAndGet();
		map.put(id, new Entry<>(null, s, nowNanos));
	}

	/** Сбросить всех: сменились права группы, игроков которой не перечислить. */
	public void invalidateAll() {
		clearedAt = seq.incrementAndGet();
		map.clear();
	}

	/** Забыть игрока (вышел с сервера). */
	public void forget(UUID id) {
		map.remove(id);
	}

	/**
	 * Убрать записи и метки сброса старше двух сроков: вышедшие без события выхода, сброшенные по событию для
	 * игрока не в сети. Метка нужна только против проверки, начатой до сброса, а проверка идёт доли миллисекунды.
	 */
	public int prune(long nowNanos) {
		int before = map.size();
		map.values().removeIf(e -> nowNanos - e.atNanos > 2 * ttlNanos);
		return before - map.size();
	}

	public int size() {
		return map.size();
	}
}
