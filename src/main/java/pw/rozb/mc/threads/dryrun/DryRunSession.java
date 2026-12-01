package pw.rozb.mc.threads.dryrun;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Один сухой прогон: параметры, собранные тики и итог. Тики пишет только фоновый исполнитель
 * ({@link #encode}), остальное — volatile, читается командой {@code status} из любого потока. Чистая Java.
 */
public final class DryRunSession {
	public static final Pattern LABEL = Pattern.compile("[A-Za-z0-9_-]{1,32}");

	public enum State {
		WAITING, COLLECTING, ANALYZING, DONE, FAILED;

		public String ru() {
			return switch (this) {
				case WAITING -> "ждёт начала тика";
				case COLLECTING -> "идёт сбор";
				case ANALYZING -> "сбор окончен, идёт расчёт";
				case DONE -> "готов";
				case FAILED -> "ошибка расчёта";
			};
		}
	}

	/** Мир за тик: фазы ({@link DryRunPoint#slot()} вида WORLD) и чанки в формате {@link ChunkCostCodec}. */
	public record WorldTick(int world, long[] phases, byte[] blob, int chunks) {
	}

	/** Тик сервера: фазы сервера, миры, число записей (рамок) и вызовы точек за тик. */
	public record TickRecord(int index, long[] serverPhases, List<WorldTick> worlds, long records, long[] points) {
		public long serverNanos() {
			return serverPhases[DryRunPoint.SERVER_TICK.slot()];
		}
	}

	private final String label;
	private final int targetTicks;
	private final long byteBudget;
	private final Map<String, String> meta;
	private final Path outDir;

	private volatile State state = State.WAITING;
	private volatile long startedAtMillis;
	private volatile long collectedAtMillis;
	private volatile String stopReason;
	private volatile int encoded;
	private volatile long bytes;
	private volatile String error;
	private volatile DryRunAnalysis.Result result;
	private volatile List<Path> files = List.of();
	private volatile List<String> worldNames = List.of();
	private final List<TickRecord> ticks = new ArrayList<>();
	private final long[] pointCalls = new long[DryRunPoint.COUNT];

	private final SyncLoadStats syncLoads;

	public DryRunSession(String label, int targetTicks, long byteBudget, Map<String, String> meta, Path outDir) {
		this(label, targetTicks, byteBudget, meta, outDir, null);
	}

	/** {@code syncLoads} — счётчик загрузок из тика ({@link SyncLoadProbe}); {@code null} — без него. */
	public DryRunSession(String label, int targetTicks, long byteBudget, Map<String, String> meta, Path outDir,
			SyncLoadStats syncLoads) {
		this.syncLoads = syncLoads;
		if (targetTicks < 1 || targetTicks > DryRunRecorder.MAX_TICKS) {
			throw new IllegalArgumentException("тиков вне 1.." + DryRunRecorder.MAX_TICKS + ": " + targetTicks);
		}
		if (label != null && !LABEL.matcher(label).matches()) throw new IllegalArgumentException("метка: " + label);
		this.label = label == null ? "" : label;
		this.targetTicks = targetTicks;
		this.byteBudget = byteBudget;
		this.meta = Collections.unmodifiableMap(new LinkedHashMap<>(meta));
		this.outDir = outDir;
	}

	/** Счётчик загрузок из тика; {@code null} — сеанс без него. */
	public SyncLoadStats syncLoads() {
		return syncLoads;
	}

	public String label() {
		return label;
	}

	public int targetTicks() {
		return targetTicks;
	}

	public long byteBudget() {
		return byteBudget;
	}

	public Map<String, String> meta() {
		return meta;
	}

	public Path outDir() {
		return outDir;
	}

	public State state() {
		return state;
	}

	public long startedAtMillis() {
		return startedAtMillis;
	}

	public long collectedAtMillis() {
		return collectedAtMillis;
	}

	public String stopReason() {
		return stopReason;
	}

	/** Сжато тиков (фоновый исполнитель может отставать от главного потока на пару тиков). */
	public int encodedTicks() {
		return encoded;
	}

	public long bytes() {
		return bytes;
	}

	public String error() {
		return error;
	}

	public DryRunAnalysis.Result result() {
		return result;
	}

	public List<Path> files() {
		return files;
	}

	public List<String> worldNames() {
		return worldNames;
	}

	/** Собранные тики; читать только после окончания сбора (из расчёта). */
	public List<TickRecord> ticks() {
		return Collections.unmodifiableList(ticks);
	}

	/** Вызовы точек за весь сбор — по ним видно, сработала ли точка. */
	public synchronized long[] pointCalls() {
		return pointCalls.clone();
	}

	void begin(long nowMillis) {
		startedAtMillis = nowMillis;
		state = State.COLLECTING;
	}

	void collected(String reason, long nowMillis) {
		stopReason = reason;
		collectedAtMillis = nowMillis;
		state = State.ANALYZING;
	}

	/** Сжать тик (фоновый исполнитель). */
	void encode(DryRunRecorder.RawTick raw) {
		Map<Integer, ChunkCostCodec.Builder> builders = new LinkedHashMap<>();
		for (LongLongMap m : raw.maps()) {
			m.forEach((k, v) -> builders.computeIfAbsent(DryRunRecorder.keyWorld(k), w -> new ChunkCostCodec.Builder())
				.add(DryRunRecorder.keyX(k), DryRunRecorder.keyZ(k), DryRunRecorder.keyCat(k), v));
		}
		List<WorldTick> ws = new ArrayList<>();
		long size = 32;
		for (DryRunRecorder.RawWorld rw : raw.worlds()) {
			ChunkCostCodec.Builder b = builders.remove(rw.world());
			ws.add(worldTick(rw.world(), rw.phases(), b));
		}
		// записи мира, который в этом тике сам не тикал (спавн Async дописал после конца прошлого тика и т.п.)
		for (Map.Entry<Integer, ChunkCostCodec.Builder> e : builders.entrySet()) {
			ws.add(worldTick(e.getKey(), new long[DryRunPoint.WORLD_COUNT], e.getValue()));
		}
		for (WorldTick w : ws) size += w.blob().length + 8L * DryRunPoint.WORLD_COUNT + 16;
		synchronized (this) {
			for (int i = 0; i < DryRunPoint.COUNT; i++) pointCalls[i] += raw.points()[i];
		}
		ticks.add(new TickRecord(raw.index(), raw.serverPhases(), List.copyOf(ws), raw.records(), raw.points()));
		bytes += size;
		encoded = ticks.size();
	}

	private static WorldTick worldTick(int world, long[] phases, ChunkCostCodec.Builder b) {
		ChunkCostCodec.Chunks c = b == null ? new ChunkCostCodec.Chunks(0, new int[0], new int[0], new long[0]) : b.build();
		return new WorldTick(world, phases, ChunkCostCodec.encode(c), c.n());
	}

	void worldNames(List<String> names) {
		worldNames = List.copyOf(names);
	}

	void done(DryRunAnalysis.Result r, List<Path> written) {
		result = r;
		files = List.copyOf(written);
		state = State.DONE;
	}

	void failed(String message) {
		error = message;
		state = State.FAILED;
	}

	/** Имя файлов итога без расширения: {@code dryrun-ГГГГ-ММ-ДД-ЧЧММСС[-метка]}. */
	public String baseName() {
		java.time.LocalDateTime t = java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(startedAtMillis),
			java.time.ZoneId.systemDefault());
		String d = String.format(Locale.ROOT, "%04d-%02d-%02d-%02d%02d%02d", t.getYear(), t.getMonthValue(),
			t.getDayOfMonth(), t.getHour(), t.getMinute(), t.getSecond());
		return "dryrun-" + d + (label.isEmpty() ? "" : "-" + label);
	}
}
