package pw.rozb.mc.threads.debugreport;

import com.google.gson.JsonObject;
import org.slf4j.Logger;
import pw.rozb.mc.threads.ThreadsConfig;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Отладочный режим с отправкой на наш сервер (документацию проекта): точки сбора для кода мода и
 * отправка. Включён по умолчанию ; выключен ({@code "enabled": false}) — экземпляра нет, каждая точка сбора
 * — одно чтение поля и выход; ни потока, ни сети.
 *
 * <p>Что собирается: сводки тика (раз в {@link #SUMMARY_MILLIS}), нарушения замка, таймауты и исключения фаз, зависший
 * тик главного потока, отказы на главный поток. Чего нет: ников, UUID игроков, IP, MOTD, чата, команд, содержимого мира;
 * место — только индексом области. Профиль spark не трогается.
 *
 * <p>Потоки: тик, фазы, области, сводка — только главный поток ({@link TickStats}); события — из любого (буфер под
 * замком); отправка — свой поток {@link DebugSender}.
 */
public final class DebugReporter {
	/** Промежуток сводки тика. */
	public static final long SUMMARY_MILLIS = 30_000L;
	/** Не больше стеков рабочих потоков областей в одном событии {@code slowTick}. */
	static final int MAX_WORKER_STACKS = 2;
	/** Минимальный перерыв между снимками {@code slowTick}, чтобы не забивать буфер при серии длинных тиков. */
	public static final long SLOW_TICK_COOLDOWN_MILLIS = 60_000L;
	/** Тик главного потока идёт дольше — событие со стеком главного потока и пачка сбоя (ванильный сторож ждёт 60 с). */
	public static final long STALL_NANOS = 30_000_000_000L;
	/** Сколько ждать финальную пачку при остановке сервера. */
	static final long STOP_WAIT_MILLIS = 10_000L;

	private static volatile DebugReporter on;

	final DebugBuffer buffer;
	final TickStats ticks = new TickStats(TickStats.jvmGc());
	final DebugSender sender;
	private final LongSupplier clock;
	private final LongSupplier nanoClock;
	/** Порог медленного тика и порог внутри {@code autoSave} (из конфига, в наносекундах). */
	private final long slowTickNanos;
	private final long slowAutosaveNanos;
	private final String mode;
	private final DebugStatic.Base base;
	private volatile JsonObject statics;
	private String brand;
	private Map<String, Boolean> activeStages;
	private final String target;
	private volatile Function<Object, String> entityNames;
	private volatile Supplier<String> stallContext;
	/** Мир идущей фазы областей: его читают события потоков областей. Пишет главный поток перед фазой. */
	private volatile String phaseDim;

	// часы тика: пишет главный поток, читает поток отправки (зависший тик)
	private volatile Thread serverThread;
	private volatile long tickStart;
	private volatile boolean inTick;
	private long stallReported = Long.MIN_VALUE;
	private long slowTickReported = Long.MIN_VALUE;
	private long lastSlowTickMs = Long.MIN_VALUE / 2;
	private long intervalStart;

	DebugReporter(ThreadsConfig.DebugReport cfg, String violationMode, DebugStatic.Base base, String version,
			LongSupplier clock, Logger log) {
		this(cfg, violationMode, base, version, clock, System::nanoTime, log);
	}

	DebugReporter(ThreadsConfig.DebugReport cfg, String violationMode, DebugStatic.Base base, String version,
			LongSupplier clock, LongSupplier nanoClock, Logger log) {
		this.clock = clock;
		this.nanoClock = nanoClock;
		this.slowTickNanos = cfg.slowTickMillis() * 1_000_000L;
		this.slowAutosaveNanos = cfg.slowAutosaveMillis() * 1_000_000L;
		this.mode = violationMode;
		this.base = base;
		this.statics = base == null ? null : DebugStatic.json(base, null);
		this.target = cfg.endpoint() + " под именем «" + cfg.serverName() + "», раз в " + cfg.periodSeconds() + " с";
		long period = cfg.periodSeconds() * 1000L;
		this.buffer = new DebugBuffer(period + 2 * SUMMARY_MILLIS, SUMMARY_MILLIS);
		this.sender = new DebugSender(buffer, () -> statics, cfg.serverName(), cfg.endpoint(), version, period, clock, log,
			this::checkStall);
		this.intervalStart = clock.getAsLong();
	}

	/**
	 * Включить по конфигу: выключен — {@code null}, ничего не создаётся. Включён — экземпляр и поток отправки (первая
	 * пачка — через период).
	 */
	public static DebugReporter start(ThreadsConfig.DebugReport cfg, String violationMode, DebugStatic.Base base,
			String version, Logger log) {
		if (cfg == null || !cfg.active()) return null;
		DebugReporter r = new DebugReporter(cfg, violationMode, base, version, System::currentTimeMillis, log);
		on = r;
		r.sender.start();
		return r;
	}

	/** Для тестов: включить без потока отправки, со своими часами. */
	static DebugReporter install(DebugReporter r) {
		on = r;
		return r;
	}

	public static boolean on() {
		return on != null;
	}

	public static DebugReporter get() {
		return on;
	}

	/** Остановка сервера: финальная пачка (ждать не дольше {@link #STOP_WAIT_MILLIS}), дальше режим выключен. */
	public static void stop() {
		DebugReporter r = on;
		if (r == null) return;
		r.sender.stop(STOP_WAIT_MILLIS);
		on = null;
	}

	/** Для тестов: выключить без отправки. */
	static void reset() {
		on = null;
	}

	public DebugSender sender() {
		return sender;
	}

	// ---- главный поток ----

	/**
	 * Brand сервера (главный поток, при запуске и раз в промежуток сводки); изменился — static отправится заново. MOTD
	 * не берётся : там бывают название и адрес сервера.
	 */
	public static void serverInfo(String brand) {
		DebugReporter r = on;
		if (r == null || r.base == null) return;
		if (java.util.Objects.equals(brand, r.brand)) return;
		r.brand = brand;
		r.statics = DebugStatic.json(r.base, brand, r.activeStages);
	}

	/** Brand сервера и фактическое состояние этапов после старта; изменилось — static отправится заново. */
	public static void serverInfo(String brand, Map<String, Boolean> activeStages) {
		DebugReporter r = on;
		if (r == null || r.base == null) return;
		Map<String, Boolean> copy = activeStages == null ? null
			: java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(activeStages));
		if (java.util.Objects.equals(brand, r.brand) && java.util.Objects.equals(copy, r.activeStages)) return;
		r.brand = brand;
		r.activeStages = copy;
		r.statics = DebugStatic.json(r.base, brand, r.activeStages);
	}

	/** Куда идёт отправка для {@code /threads}: адрес и имя сервера; выключена — {@code null}. */
	public static String target() {
		DebugReporter r = on;
		return r == null ? null : r.target;
	}

	public static void tickStart() {
		DebugReporter r = on;
		if (r == null) return;
		r.serverThread = Thread.currentThread();
		r.tickStart = r.nanoClock.getAsLong();
		r.inTick = true;
	}

	/** Конец тика сервера; {@code true} — закрыт промежуток сводки (вызывающий может обновить brand). */
	public static boolean tickEnd() {
		DebugReporter r = on;
		if (r == null || !r.inTick) return false;
		r.inTick = false;
		r.ticks.tick(r.nanoClock.getAsLong() - r.tickStart);
		long now = r.clock.getAsLong();
		if (now - r.intervalStart < SUMMARY_MILLIS) return false;
		r.closeInterval(now);
		return true;
	}

	private void closeInterval(long now) {
		buffer.addSummary(ticks.close(now));
		intervalStart = now;
	}

	public static void phase(TickStats.Phase p, long nanos) {
		DebugReporter r = on;
		if (r != null) r.ticks.phase(p, nanos);
	}

	/** Фаза сущностей мира: сколько областей раздано пулу. */
	public static void areas(int areas) {
		DebugReporter r = on;
		if (r != null) r.ticks.areas(areas);
	}

	/**
	 * Конец тика сервера, до {@link #tickEnd}: сущностей в списках тика миров, где сущности тикались, и игроков онлайн.
	 * Считается одинаково и с включённым модом, и в режиме «только статистика».
	 */
	public static void counts(int entities, int players) {
		DebugReporter r = on;
		if (r != null) r.ticks.counts(entities, players);
	}

	/** Самая долгая область прохода фазы областей. */
	public static void hot(String dim, long area, long nanos) {
		DebugReporter r = on;
		if (r != null && nanos > 0) r.ticks.hot(dim, area, nanos);
	}

	/** Мир фазы областей, которая сейчас начнётся ({@code null} — после фазы). */
	public static void phaseDim(String dim) {
		DebugReporter r = on;
		if (r != null) r.phaseDim = dim;
	}

	/** Как назвать тип сущности (id из реестра игры) — задаёт мод, чистая часть игры не знает. */
	public static void entityNames(Function<Object, String> f) {
		DebugReporter r = on;
		if (r != null) r.entityNames = f;
	}

	/** Короткий контекст долгого тика для {@link #checkStall} (например, {@code "autoSave"}), или {@code null}. */
	public static void stallContext(Supplier<String> ctx) {
		DebugReporter r = on;
		if (r != null) r.stallContext = ctx;
	}

	// ---- любой поток ----

	/** Нарушение без места (трекер, проба): сообщение очищается, {@code where} — стек, если есть. */
	public static void violation(String msg, long n, Throwable where) {
		DebugReporter r = on;
		if (r == null || n <= 0) return;
		r.buffer.addEvent(r.clock.getAsLong(), "violation", n, r.mode + ": " + DebugText.scrub(msg), DebugText.stack(where),
			null, null, null, null);
	}

	/**
	 * Нарушение замка потоком области: {@code what} — что делали (без координат), {@code area} — область потока,
	 * {@code entityType} — тип сущности, которую поток тикал (или {@code null}).
	 */
	public static void areaViolation(String what, long area, Object entityType, Throwable where) {
		DebugReporter r = on;
		if (r == null) return;
		r.buffer.addEvent(r.clock.getAsLong(), "violation", 1, r.mode + ": " + DebugText.scrub(what), DebugText.stack(where),
			r.entityName(entityType), r.phaseDim, (int) (area >> 32), (int) area);
	}

	/**
	 * Сбой: таймаут фазы или сторожа ({@code "timeout"}), исключение в потоке пула ({@code "poolException"}). Событие и
	 * сразу пачка {@code crash} со всем буфером; с главного потока — сначала сводка неполного промежутка.
	 * {@code stacks} — текстовый отчёт о стеках (таймаут), если есть; {@code area} — область, если известна.
	 */
	public static void failure(String type, String msg, Throwable error, String stacks, Long area) {
		DebugReporter r = on;
		if (r == null) return;
		List<String> st = error != null ? DebugText.stack(error) : DebugText.stackFromReport(stacks);
		String text = DebugText.scrub(msg) + (error != null ? " — " + DebugText.throwable(error) : "");
		r.buffer.addEvent(r.clock.getAsLong(), type, 1, DebugText.clip(text, DebugText.MAX_MSG), st, null, r.phaseDim,
			area == null ? null : (int) (area >> 32), area == null ? null : (int) (long) area);
		if (Thread.currentThread() == r.serverThread) r.closeInterval(r.clock.getAsLong());
		r.sender.requestCrash();
	}

	/**
	 * Отказы на главный поток за отчётный период: {@code msg} — вид и классы или id типов сущностей (свой текст мода,
	 * данных игроков в нём нет), {@code count} — сущность-тиков.
	 */
	public static void mainFallback(String msg, long count) {
		DebugReporter r = on;
		if (r == null || count <= 0) return;
		r.buffer.addEvent(r.clock.getAsLong(), "mainFallback", count, DebugText.clip(msg, DebugText.MAX_MSG), List.of(), null,
			null, null, null);
	}

	/** Событие автосохранения: длительность {@code autoSave} / {@code startSpread} или опоздание прохода со сроком. */
	public static void autosave(String msg) {
		DebugReporter r = on;
		if (r == null || msg == null || msg.isEmpty()) return;
		r.buffer.addEvent(r.clock.getAsLong(), "autosave", 1, DebugText.clip(msg, DebugText.MAX_MSG), List.of(), null,
			null, null, null);
	}

	/** Прочее событие без стека. */
	public static void other(String msg, long count) {
		DebugReporter r = on;
		if (r == null || count <= 0) return;
		r.buffer.addEvent(r.clock.getAsLong(), "other", count, DebugText.scrub(msg), List.of(), null, null, null, null);
	}

	private String entityName(Object type) {
		if (type == null) return null;
		Function<Object, String> f = entityNames;
		try {
			return DebugText.clip(f != null ? f.apply(type) : String.valueOf(type), 100);
		} catch (RuntimeException | LinkageError e) {
			return null;
		}
	}

	/**
	 * Поток отправки, раз в секунду: тик главного потока идёт дольше {@link #STALL_NANOS} — стек и пачка сбоя; дольше
	 * {@link #SLOW_TICK_NANOS} (не чаще раза в {@link #SLOW_TICK_COOLDOWN_MILLIS}) — обезличенный стек в обычный буфер.
	 */
	void checkStall() {
		Thread main = serverThread;
		long start = tickStart;
		if (main == null || !inTick) return;
		long elapsed = nanoClock.getAsLong() - start;
		if (elapsed >= STALL_NANOS && start != stallReported) {
			stallReported = start;
			buffer.addEvent(clock.getAsLong(), "timeout", 1, "тик главного потока идёт дольше " + STALL_NANOS / 1_000_000_000L
				+ " с (ванильный сторож остановит сервер на своём сроке)", DebugText.stack(main.getStackTrace()), null, null, null, null);
			sender.requestCrash();
			return;
		}
		if (elapsed >= Math.min(slowAutosaveNanos, slowTickNanos) && start != slowTickReported) {
			Supplier<String> ctxFn = stallContext;
			String ctx = null;
			if (ctxFn != null) {
				try {
					ctx = ctxFn.get();
				} catch (RuntimeException | LinkageError ignored) {
				}
			}
			boolean hasCtx = ctx != null && !ctx.isEmpty();
			long threshold = hasCtx ? slowAutosaveNanos : slowTickNanos;
			if (elapsed < threshold) return;
			long nowMs = clock.getAsLong();
			if (nowMs - lastSlowTickMs < SLOW_TICK_COOLDOWN_MILLIS) return;
			slowTickReported = start;
			lastSlowTickMs = nowMs;
			String msg = "тик главного потока идёт дольше " + millisText(threshold / 1_000_000L)
				+ (hasCtx ? " (" + ctx + ")" : "");
			buffer.addEvent(nowMs, "slowTick", 1, msg, DebugText.stack(main.getStackTrace()), null, null, null, null);
			// главный поток в фазе областей только ждёт: настоящий виновник — занятый рабочий поток области
			for (Map.Entry<Thread, StackTraceElement[]> w : busyWorkers(MAX_WORKER_STACKS)) {
				buffer.addEvent(nowMs, "slowTick", 1, "рабочий поток областей занят дольше порога: "
					+ DebugText.scrub(w.getKey().getName()), DebugText.stack(w.getValue()), null, null, null, null);
			}
		}
	}

	private static String millisText(long ms) {
		return ms % 1000 == 0 ? ms / 1000 + " с" : ms + " мс";
	}

	static boolean isIdleTopFrame(StackTraceElement frame) {
		if (frame == null) return false;
		String cls = frame.getClassName();
		String m = frame.getMethodName();
		if (cls.equals("java.lang.Object")) return m.equals("wait") || m.equals("wait0");
		if (cls.equals("jdk.internal.misc.Unsafe") || cls.equals("sun.misc.Unsafe")
				|| cls.equals("java.util.concurrent.locks.LockSupport")) {
			return m.equals("park") || m.equals("parkNanos") || m.equals("parkUntil");
		}
		if (cls.equals("java.lang.Thread")) {
			return m.equals("sleep") || m.equals("sleep0") || m.equals("sleepNanos") || m.equals("sleepNanos0");
		}
		return false;
	}

	/**
	 * Рабочие потоки областей ({@code rozb-threads-*}), которые сейчас что-то считают: не спят в парковке и не ждут
	 * задач. Не больше {@code max}.
	 */
	static List<Map.Entry<Thread, StackTraceElement[]>> busyWorkers(int max) {
		List<Map.Entry<Thread, StackTraceElement[]>> out = new ArrayList<>();
		for (Map.Entry<Thread, StackTraceElement[]> e : Thread.getAllStackTraces().entrySet()) {
			Thread t = e.getKey();
			StackTraceElement[] st = e.getValue();
			if (t == Thread.currentThread() || !t.getName().startsWith("rozb-threads-") || t.getState() != Thread.State.RUNNABLE || st.length == 0) continue;
			if (isIdleTopFrame(st[0])) continue;
			out.add(e);
			if (out.size() >= max) break;
		}
		return out;
	}
}
