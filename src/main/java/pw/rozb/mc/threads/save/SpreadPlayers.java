package pw.rozb.mc.threads.save;

import java.util.HashMap;
import java.util.UUID;

/**
 * Очередь {@link UUID} игроков поверх {@link SpreadSchedule}: раздаёт игроков равномерно за срок автосохранения с
 * дедупликацией повторного добавления и поддержкой паузы. Чистая Java без классов Minecraft; только главный поток.
 */
public final class SpreadPlayers {
	private final SpreadSchedule schedule;
	private final HashMap<UUID, Long> byUuid = new HashMap<>();
	private final HashMap<Long, UUID> byId = new HashMap<>();
	private long nextId = 1;

	public SpreadPlayers(long startNanos, long durationNanos) {
		this.schedule = new SpreadSchedule(startNanos, durationNanos);
	}

	/** Добавить игрока в конец очереди; уже стоящий в очереди не дублируется ({@code false}). */
	public boolean add(UUID uuid) {
		if (uuid == null || byUuid.containsKey(uuid)) return false;
		long id = nextId++;
		byUuid.put(uuid, id);
		byId.put(id, uuid);
		schedule.add(id);
		return true;
	}

	public int remaining() {
		return schedule.remaining();
	}

	public boolean isEmpty() {
		return schedule.isEmpty();
	}

	public int added() {
		return schedule.added();
	}

	public long start() {
		return schedule.start();
	}

	public long pausedNanos() {
		return schedule.pausedNanos();
	}

	public void pause(long nanos) {
		schedule.pause(nanos);
	}

	public boolean overdue(long nowNanos) {
		return schedule.overdue(nowNanos);
	}

	public int due(long nowNanos) {
		return schedule.due(nowNanos);
	}

	public int lateAt(long nowNanos) {
		return schedule.lateAt(nowNanos);
	}

	/** Следующий {@link UUID} из очереди; очередь не пуста. */
	public UUID poll() {
		long id = schedule.poll();
		UUID uuid = byId.remove(id);
		if (uuid != null) byUuid.remove(uuid);
		return uuid;
	}
}
