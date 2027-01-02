package pw.rozb.mc.threads.area;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.IntFunction;

/**
 * Профиль времени тика по типам сущностей в параллельных областях (чистая Java, без классов Minecraft).
 * Рабочие потоки пишут в свой {@link WorkerAcc} по числовому id типа из реестра без замков и аллокаций;
 * главный поток вне фазы собирает массивы через {@link AreaPhase#drainEntityProfile} и формирует строки
 * для {@code /threads} и отладочной отправки ({@code entityProfile}).
 */
public final class AreaEntityProfile {
	/** Замеряется 1 из {@value} серверных тиков (степень двойки). */
	public static final int SAMPLE_STRIDE = 16;
	/** Период сводки профиля, серверных тиков (~60 с при 20 TPS). */
	public static final int PROFILE_PERIOD_TICKS = 1200;
	/** Сколько типов показывать поимённо в {@code /threads} и логе. */
	public static final int REPORT_TOP = 12;
	/** Сколько типов/причин показывать поимённо в событии {@code entityProfile}. */
	public static final int DEBUG_TOP = 10;

	/** Поточный накопитель по id типа сущности; пишет только владелец-воркер, сливает главный поток вне фазы. */
	public static final class WorkerAcc {
		private long[] counts = new long[0];
		private long[] nanos = new long[0];
		private int maxId = -1;

		public void record(int typeId, long tookNanos) {
			if (typeId < 0) return;
			long took = Math.max(0L, tookNanos);
			if (typeId >= counts.length) grow(typeId);
			counts[typeId]++;
			nanos[typeId] += took;
			if (typeId > maxId) maxId = typeId;
		}

		private void grow(int typeId) {
			int len = Math.max(256, Integer.highestOneBit(typeId) << 1);
			counts = Arrays.copyOf(counts, len);
			nanos = Arrays.copyOf(nanos, len);
		}

		void drainInto(AreaEntityProfile target) {
			if (maxId < 0) return;
			target.ensureCapacity(maxId);
			for (int i = 0; i <= maxId; i++) {
				long c = counts[i];
				if (c == 0) continue;
				target.counts[i] += c;
				target.nanos[i] += nanos[i];
				counts[i] = 0L;
				nanos[i] = 0L;
			}
			if (maxId > target.maxId) target.maxId = maxId;
			maxId = -1;
		}

		void clear() {
			if (maxId < 0) return;
			Arrays.fill(counts, 0, maxId + 1, 0L);
			Arrays.fill(nanos, 0, maxId + 1, 0L);
			maxId = -1;
		}
	}

	private record Entry(int id, long count, long nanos) {
	}

	private long[] counts = new long[0];
	private long[] nanos = new long[0];
	private int maxId = -1;

	private void ensureCapacity(int maxNeeded) {
		if (maxNeeded < counts.length) return;
		int len = Math.max(256, Integer.highestOneBit(maxNeeded) << 1);
		counts = Arrays.copyOf(counts, len);
		nanos = Arrays.copyOf(nanos, len);
	}

	/** Слить накопленное из рабочего потока и обнулить его. Главный поток вне фазы. */
	void drain(WorkerAcc acc) {
		acc.drainInto(this);
	}

	/** Прямая запись по id типа (для тестов и последовательного сбора). */
	public void record(int typeId, long tookNanos) {
		if (typeId < 0) return;
		long took = Math.max(0L, tookNanos);
		ensureCapacity(typeId);
		counts[typeId]++;
		nanos[typeId] += took;
		if (typeId > maxId) maxId = typeId;
	}

	/** Слить другой профиль в этот без очистки источника. */
	public void mergeFrom(AreaEntityProfile other) {
		if (other == null || other.maxId < 0) return;
		ensureCapacity(other.maxId);
		for (int i = 0; i <= other.maxId; i++) {
			long c = other.counts[i];
			if (c == 0) continue;
			counts[i] += c;
			nanos[i] += other.nanos[i];
		}
		if (other.maxId > maxId) maxId = other.maxId;
	}

	public void reset() {
		if (maxId < 0) return;
		Arrays.fill(counts, 0, maxId + 1, 0L);
		Arrays.fill(nanos, 0, maxId + 1, 0L);
		maxId = -1;
	}

	public long totalCount() {
		long sum = 0L;
		for (int i = 0; i <= maxId; i++) sum += counts[i];
		return sum;
	}

	public long totalNanos() {
		long sum = 0L;
		for (int i = 0; i <= maxId; i++) sum += nanos[i];
		return sum;
	}

	/** Короткое имя типа: убирает префикс {@code minecraft:}, для пустого возвращает {@code ?}. */
	public static String shortName(String id) {
		if (id == null || id.isEmpty()) return "?";
		return id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id;
	}

	private List<Entry> sortedEntries() {
		List<Entry> out = new ArrayList<>();
		for (int i = 0; i <= maxId; i++) {
			if (counts[i] > 0) out.add(new Entry(i, counts[i], nanos[i]));
		}
		out.sort(Comparator.comparingLong((Entry e) -> -e.nanos)
			.thenComparingLong(e -> -e.count)
			.thenComparingInt(e -> e.id));
		return out;
	}

	/** Подробная строка для {@code /threads} и DEBUG-лога; {@code null}, если замеров ещё нет. */
	public String reportLine(long sampledTicks, long serverTicks, IntFunction<String> nameOf, int top) {
		if (sampledTicks <= 0) return null;
		long totalCnt = totalCount();
		if (totalCnt == 0) return null;
		long totalNs = totalNanos();
		List<Entry> sorted = sortedEntries();
		StringBuilder sb = new StringBuilder("Типы сущностей в областях (1/")
			.append(SAMPLE_STRIDE).append(" тиков, ").append(serverTicks).append(" тиков сервера): всего ")
			.append(fmt1((double) totalCnt / sampledTicks)).append("/тик, ")
			.append(fmt2(totalNs / 1e6 / sampledTicks)).append(" cpu-мс/тик — ");
		long restCnt = 0L, restNs = 0L;
		int restTypes = 0;
		for (int i = 0; i < sorted.size(); i++) {
			Entry e = sorted.get(i);
			if (i < top) {
				if (i > 0) sb.append("; ");
				long pct = totalNs > 0 ? Math.round(e.nanos * 100.0 / totalNs) : 0L;
				sb.append(resolveName(nameOf, e.id)).append(' ')
					.append(fmt1((double) e.count / sampledTicks)).append(" / ")
					.append(fmt2(e.nanos / 1e6 / sampledTicks)).append(" мс (")
					.append(pct).append("%)");
			} else {
				restTypes++;
				restCnt += e.count;
				restNs += e.nanos;
			}
		}
		if (restTypes > 0) {
			long pct = totalNs > 0 ? Math.round(restNs * 100.0 / totalNs) : 0L;
			sb.append("; прочее (типов: ").append(restTypes).append(") ")
				.append(fmt1((double) restCnt / sampledTicks)).append(" / ")
				.append(fmt2(restNs / 1e6 / sampledTicks)).append(" мс (")
				.append(pct).append("%)");
		}
		return sb.toString();
	}

	/** Компактная строка по областям для события {@code entityProfile}, не длиннее {@code maxLen} (без обрыва записи). */
	public String debugAreasLine(long sampledTicks, IntFunction<String> nameOf, int maxLen) {
		if (sampledTicks <= 0 || maxLen <= 0) return null;
		long totalCnt = totalCount();
		long totalNs = totalNanos();
		if (totalCnt == 0 || totalNs <= 0) return null;
		List<Entry> sorted = sortedEntries();
		StringBuilder sb = new StringBuilder("areas (")
			.append(fmt1(totalNs / 1e6 / sampledTicks)).append(" cpu-мс/тик, ")
			.append(Math.round((double) totalCnt / sampledTicks)).append(" шт): ");
		int appended = 0;
		for (int i = 0; i < sorted.size() && i < DEBUG_TOP; i++) {
			Entry e = sorted.get(i);
			long pct = Math.round(e.nanos * 100.0 / totalNs);
			String part = (appended > 0 ? "; " : "") + resolveName(nameOf, e.id) + " "
				+ fmtCount((double) e.count / sampledTicks) + "/"
				+ fmt1(e.nanos / 1e6 / sampledTicks) + "мс (" + pct + "%)";
			if (sb.length() + part.length() > maxLen) {
				if (appended == 0) return clip(sb.toString() + part, maxLen);
				break;
			}
			sb.append(part);
			appended++;
		}
		return appended == 0 ? null : sb.toString();
	}

	/** Компактная строка по всем причинам главного потока для события {@code entityProfile}. */
	public static String debugMainLine(MainReasons reasons, long serverTicks, int maxLen) {
		if (reasons == null || serverTicks <= 0 || maxLen <= 0) return null;
		List<MainReasons.Slot> all = reasons.sorted();
		if (all.isEmpty()) return null;
		long totalCnt = 0L, totalNs = 0L;
		for (MainReasons.Slot s : all) {
			totalCnt += s.count;
			totalNs += s.nanos;
		}
		if (totalCnt == 0 || totalNs <= 0) return null;
		StringBuilder sb = new StringBuilder("main (")
			.append(fmt1(totalNs / 1e6 / serverTicks)).append(" мс/тик, ")
			.append(Math.round((double) totalCnt / serverTicks)).append(" шт): ");
		int appended = 0;
		for (int i = 0; i < all.size() && i < DEBUG_TOP; i++) {
			MainReasons.Slot s = all.get(i);
			long pct = Math.round(s.nanos * 100.0 / totalNs);
			String part = (appended > 0 ? "; " : "") + s.label + " "
				+ fmtCount((double) s.count / serverTicks) + "/"
				+ fmt1(s.nanos / 1e6 / serverTicks) + "мс (" + pct + "%)";
			if (sb.length() + part.length() > maxLen) {
				if (appended == 0) return clip(sb.toString() + part, maxLen);
				break;
			}
			sb.append(part);
			appended++;
		}
		return appended == 0 ? null : sb.toString();
	}

	private static String resolveName(IntFunction<String> nameOf, int id) {
		String name = nameOf == null ? null : nameOf.apply(id);
		return name == null || name.isEmpty() ? "#" + id : name;
	}

	private static String fmtCount(double v) {
		return v >= 10.0 ? Long.toString(Math.round(v)) : fmt1(v);
	}

	private static String fmt1(double v) {
		return String.format(Locale.ROOT, "%.1f", v);
	}

	private static String fmt2(double v) {
		return String.format(Locale.ROOT, "%.2f", v);
	}

	private static String clip(String s, int max) {
		return s.length() <= max ? s : s.substring(0, Math.max(0, max - 1)) + "…";
	}

	/**
	 * Накопитель срезов профиля сущностей для отладочной отправки: объединяет окна по 1200 тиков
	 * (в том числе при ускоренном тике) и отправляет сводку не чаще {@code max(60_000, periodMillis)} мс.
	 */
	public static final class DebugAccumulator {
		private final AreaEntityProfile areas = new AreaEntityProfile();
		private final MainReasons main = new MainReasons();
		private long sampledTicks;
		private long serverTicks;
		private long windowStartMs;

		public boolean hasStart() {
			return windowStartMs != 0L;
		}

		public void markStartIfUnset(long nowMs) {
			if (windowStartMs == 0L) windowStartMs = nowMs;
		}

		public void reset() {
			areas.reset();
			main.reset();
			sampledTicks = 0L;
			serverTicks = 0L;
			windowStartMs = 0L;
		}

		public void accumulateAndMaybeEmit(AreaEntityProfile periodAreas, MainReasons periodMain,
				long periodSampledTicks, long periodServerTicks, long nowMs, long periodMillis,
				IntFunction<String> nameOf, int maxLen, Consumer<String> sink) {
			areas.mergeFrom(periodAreas);
			main.mergeFrom(periodMain);
			sampledTicks += periodSampledTicks;
			serverTicks += periodServerTicks;
			if (windowStartMs == 0L || nowMs < windowStartMs) {
				windowStartMs = nowMs;
			}
			long minPeriod = Math.max(60_000L, periodMillis);
			if (nowMs - windowStartMs < minPeriod) return;
			String dAreas = areas.debugAreasLine(sampledTicks, nameOf, maxLen);
			if (dAreas != null && !dAreas.isEmpty()) sink.accept(dAreas);
			String dMain = debugMainLine(main, serverTicks, maxLen);
			if (dMain != null && !dMain.isEmpty()) sink.accept(dMain);
			areas.reset();
			main.reset();
			sampledTicks = 0L;
			serverTicks = 0L;
			windowStartMs = nowMs;
		}
	}
}
