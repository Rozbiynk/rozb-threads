package pw.rozb.mc.threads.vmpfix;

import pw.rozb.mc.threads.ThreadsConfig;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * Исправления VMP (выключатели {@code fixes.*}, разбор — документацию проекта): решение, ставить ли миксины
 * пакета {@code mixin.vmpfix}, отметка применения и счётчики для сводки. Конфиг читается один раз при загрузке миксинов
 * тем же разбором, что у мода; нет файла или он кривой — умолчания мода. Без VMP миксины не ставятся. Чистая
 * Java, без классов Minecraft (действие — {@link GhostViewers} и {@link FarSyncCheck}).
 */
public final class VmpFixes {
	public static final String VMP_MOD_ID = "vmp";
	/** Миксины пакета {@code mixin.vmpfix}: у каждого исправления свой; аксессор трекера нужен обоим. */
	public static final String GHOST_MIXIN = "VmpGhostViewersMixin", FAR_SYNC_MIXIN = "VmpFarSyncMixin",
		TICKET_LEVELS_MIXIN = "VmpTicketLevelsMixin";
	/**
	 * Порог «позиция сдвинулась» из {@code ServerEntity.sendChanges} ({@code TOLERANCE_LEVEL_POSITION}, 26.3): квадрат
	 * расстояния до последней отправленной клиентам позиции, с которого ваниль шлёт позицию.
	 */
	public static final double POSITION_TOLERANCE_SQR = 7.6293945E-6F;

	/** Состояние исправления для сводки. */
	public enum Mark {
		/** Выключено в конфиге — миксина нет. */
		OFF,
		/** VMP на сервере нет — исправлять нечего, миксина нет. */
		ABSENT,
		/** Включено, загрузчик миксинов ещё не дошёл до цели (до загрузки {@code ChunkMap}). */
		PENDING,
		APPLIED,
		NOT_APPLIED;

		public String id() {
			return name().toLowerCase(Locale.ROOT);
		}

		public String ru() {
			return switch (this) {
				case OFF -> "выключено";
				case ABSENT -> "VMP не найден, не нужно";
				case PENDING -> "миксин ещё не проверен";
				case APPLIED -> "миксин применился";
				case NOT_APPLIED -> "миксин не применился";
			};
		}
	}

	/**
	 * Снимок для сводки: отметка {@code vmpGhostViewers}, сколько раз игрок уходил из мира и сколько пар «трекер —
	 * ушедший игрок» снято; отметка {@code vmpFarSync} и сколько раз трекер вне зоны симуляции дотикан; отметка
	 * {@code vmpTicketLevels}, сколько переходов тикетов проверено и сколько неизменённых пропущено.
	 */
	public record Snapshot(Mark ghostViewers, long departures, long ghostPairs, long maxPerDeparture, Mark farSync,
			long farTicks, Mark ticketLevels, long ticketChecks, long ticketSkips) {
		public static final Snapshot NONE = new Snapshot(Mark.OFF, 0, 0, 0);

		public Snapshot(Mark ghostViewers, long departures, long ghostPairs, long maxPerDeparture) {
			this(ghostViewers, departures, ghostPairs, maxPerDeparture, Mark.OFF, 0, Mark.OFF, 0, 0);
		}

		public Snapshot(Mark ghostViewers, long departures, long ghostPairs, long maxPerDeparture, Mark farSync,
				long farTicks) {
			this(ghostViewers, departures, ghostPairs, maxPerDeparture, farSync, farTicks, Mark.OFF, 0, 0);
		}
	}

	private static volatile ThreadsConfig.Fixes config;
	private static volatile Mark ghostMark = Mark.OFF;
	private static volatile Mark farMark = Mark.OFF;
	private static volatile Mark ticketLevelsMark = Mark.OFF;
	private static volatile String ticketLevelsDetail = "";
	/** {@code vmpFarSync} включён и VMP есть: фаза трекера проверяет далёкие трекеры (миксины пакета поставлены). */
	private static volatile boolean farOn;
	private static volatile boolean ticketLevelsOn;
	private static final LongAdder FAR_TICKS = new LongAdder();
	private static final LongAdder TICKET_CHECKS = new LongAdder();
	private static final LongAdder TICKET_SKIPS = new LongAdder();
	private static final AtomicLong DEPARTURES = new AtomicLong();
	private static final AtomicLong GHOST_PAIRS = new AtomicLong();
	private static final AtomicLong MAX_PER_DEPARTURE = new AtomicLong();

	private VmpFixes() {
	}

	/** Конфиг на момент загрузки миксинов (один раз; повторные вызовы возвращают первое значение). */
	public static ThreadsConfig.Fixes load(Path configFile) {
		ThreadsConfig.Fixes c = config;
		if (c == null) {
			c = read(configFile);
			config = c;
		}
		return c;
	}

	static ThreadsConfig.Fixes read(Path configFile) {
		try {
			if (!Files.isRegularFile(configFile)) return ThreadsConfig.defaults().fixes();
			return ThreadsConfig.parse(Files.readString(configFile)).config().fixes();
		} catch (Exception e) {
			return ThreadsConfig.defaults().fixes();
		}
	}

	/**
	 * Ставить ли миксин исправления (имя класса миксина) при таком конфиге и наличии VMP. Заодно ставит начальную
	 * отметку для сводки: выключено, VMP нет или «ждём цель».
	 */
	public static boolean apply(ThreadsConfig.Fixes c, String mixinClassName, boolean vmpLoaded) {
		return apply(c, mixinClassName, vmpLoaded, false);
	}

	/**
	 * Ставить ли миксин исправления с учётом наличия C2ME (нужен для {@code vmpTicketLevels}).
	 */
	public static boolean apply(ThreadsConfig.Fixes c, String mixinClassName, boolean vmpLoaded, boolean c2meLoaded) {
		boolean ghost = mark(c.vmpGhostViewers(), vmpLoaded, true);
		boolean far = mark(c.vmpFarSync(), vmpLoaded, false);
		boolean tickets = markTickets(c.vmpTicketLevels(), vmpLoaded && c2meLoaded);
		farOn = far;
		ticketLevelsOn = tickets;
		if (mixinClassName.endsWith("." + GHOST_MIXIN)) return ghost;
		if (mixinClassName.endsWith("." + FAR_SYNC_MIXIN)) return far;
		if (mixinClassName.endsWith("." + TICKET_LEVELS_MIXIN)) return tickets;
		// аксессор трекера ({@code VmpFixTrackedAccess}) — общий для ghostViewers и farSync
		return ghost || far;
	}

	private static boolean markTickets(boolean on, boolean modsPresent) {
		Mark m = !on ? Mark.OFF : !modsPresent ? Mark.ABSENT : null;
		Mark was = ticketLevelsMark;
		if (m == null) m = was == Mark.OFF || was == Mark.ABSENT ? Mark.PENDING : was;
		ticketLevelsMark = m;
		return on && modsPresent;
	}

	/** Начальная отметка одного исправления; true — его миксины ставить. Поставленную «применился» не сбрасывает. */
	private static boolean mark(boolean on, boolean vmpLoaded, boolean ghost) {
		Mark m = !on ? Mark.OFF : !vmpLoaded ? Mark.ABSENT : null;
		Mark was = ghost ? ghostMark : farMark;
		if (m == null) m = was == Mark.OFF || was == Mark.ABSENT ? Mark.PENDING : was;
		if (ghost) ghostMark = m;
		else farMark = m;
		return on && vmpLoaded;
	}

	/** Отметка загрузчика миксинов: обработчик встал в {@code ChunkMap.removeEntity} или нет. */
	public static void ghostViewersApplied(boolean ok) {
		ghostMark = ok ? Mark.APPLIED : Mark.NOT_APPLIED;
	}

	public static Mark ghostViewersMark() {
		return ghostMark;
	}

	/** Отметка загрузчика миксинов: вызовы, которые оборачивает {@code VmpFarSyncMixin}, в коде VMP на месте или нет. */
	public static void farSyncApplied(boolean ok) {
		farMark = ok ? Mark.APPLIED : Mark.NOT_APPLIED;
	}

	public static Mark farSyncMark() {
		return farMark;
	}

	/** Отметка загрузчика миксинов / наблюдателя для {@code vmpTicketLevels}. */
	public static void ticketLevelsApplied(Mark mark, String detail) {
		ticketLevelsMark = mark;
		ticketLevelsDetail = detail == null ? "" : detail;
	}

	public static Mark ticketLevelsMark() {
		return ticketLevelsMark;
	}

	public static String ticketLevelsDetail() {
		return ticketLevelsDetail;
	}

	public static boolean ticketLevelsOn() {
		return ticketLevelsOn;
	}

	/** Учёт проверки уровня тикета VMP против C2ME ({@code skipped == true} — запись пропущена как неизменённая). */
	public static void ticketChecked(boolean skipped) {
		TICKET_CHECKS.increment();
		if (skipped) TICKET_SKIPS.increment();
	}

	/**
	 * Фазе трекера: проверять ли трекеры вне зоны симуляции. Только при включённом ключе и VMP — тогда стоит и аксессор
	 * трекера, через который их читает {@link FarSyncCheck}.
	 */
	public static boolean farSyncOn() {
		return farOn;
	}

	/**
	 * Позиция у клиентов отстала: квадрат сдвига от последней отправленной ({@code ServerEntity.getPositionBase}) не
	 * меньше ванильного порога — {@code sendChanges} с {@code needsSync} её отправит.
	 */
	public static boolean positionStale(double dx, double dy, double dz) {
		return dx * dx + dy * dy + dz * dz >= POSITION_TOLERANCE_SQR;
	}

	/** Учёт одного тика трекера вне зоны симуляции (из любого потока). */
	static void farTicked() {
		FAR_TICKS.increment();
	}

	/** Учёт одного ухода игрока из мира: сколько пар снято. */
	static void departed(int pairs) {
		DEPARTURES.incrementAndGet();
		if (pairs <= 0) return;
		GHOST_PAIRS.addAndGet(pairs);
		MAX_PER_DEPARTURE.accumulateAndGet(pairs, Math::max);
	}

	public static Snapshot snapshot() {
		return new Snapshot(ghostMark, DEPARTURES.get(), GHOST_PAIRS.get(), MAX_PER_DEPARTURE.get(), farMark,
			FAR_TICKS.sum(), ticketLevelsMark, TICKET_CHECKS.sum(), TICKET_SKIPS.sum());
	}

	/** Для тестов: сброс счётчиков и отметки. */
	static void resetForTest() {
		config = null;
		ghostMark = Mark.OFF;
		farMark = Mark.OFF;
		ticketLevelsMark = Mark.OFF;
		ticketLevelsDetail = "";
		farOn = false;
		ticketLevelsOn = false;
		FAR_TICKS.reset();
		TICKET_CHECKS.reset();
		TICKET_SKIPS.reset();
		DEPARTURES.set(0);
		GHOST_PAIRS.set(0);
		MAX_PER_DEPARTURE.set(0);
	}
}
