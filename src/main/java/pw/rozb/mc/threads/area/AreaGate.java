package pw.rozb.mc.threads.area;

/**
 * Включение пробы фазы областей (этап 2.1) — только свойствами JVM, в конфиге мода её нет: это проверка каркаса на
 * стенде, на живом сервере она не нужна. Чистая Java (читается загрузчиком миксинов).
 *
 * <ul>
 * <li>{@code -Drozb.threads.area.probe=true} — в конце тика каждого мира области тикающих чанков раздаются пулу; работа
 * области только читает свои чанки;</li>
 * <li>{@code -Drozb.threads.area.probe.safepointEvery=N} — каждая N-я работа области просит незагруженный чанк внутри
 * своего замка 3×3 ({@code load=true}) — точка безопасности; 0 — не просит;</li>
 * <li>{@code -Drozb.threads.area.probe.holdLock=true} — просит его, держа общий замок обработчиков;</li>
 * <li>{@code -Drozb.threads.area.probe.timeoutMs=N} — срок сторожа фазы (по умолчанию 20000);</li>
 * <li>{@code -Drozb.threads.area.probe.onTimeout=crash} — при таймауте остановить сервер штатно, с сохранением мира
 * (так будет работать сторож этапа 2.2); без свойства проба просто выключается;</li>
 * <li>{@code -Drozb.threads.area.probe.hangAfter=N} — тест сторожа: N-я работа области зависает навсегда.</li>
 * </ul>
 */
public final class AreaGate {
	public static final String PROBE = "rozb.threads.area.probe";

	private AreaGate() {
	}

	private static volatile boolean entities;

	/** Включён ли тик сущностей по областям ({@code stages.entities}); ставит загрузчик миксинов по конфигу. */
	public static boolean entities() {
		return entities;
	}

	public static void entities(boolean on) {
		entities = on;
	}

	private static volatile String blocked;

	/** Проверка при старте не прошла: этап выключается до перезапуска, причина — в сводку. */
	public static void block(String why) {
		blocked = why;
		entities = false;
	}

	public static String blocked() {
		return blocked;
	}

	private static volatile String entitiesLine, chunksLine, mainReasonsLine;

	/** Последние итоговые строки фаз областей (раз в 1200 тиков миров) — для сводки {@code /threads}. */
	public static void entitiesLine(String line) {
		entitiesLine = line;
	}

	public static void chunksLine(String line) {
		chunksLine = line;
	}

	/** Разбивка сущностей главного потока по причинам за тот же период; {@code null} — замер выключен или пусто. */
	public static void mainReasonsLine(String line) {
		mainReasonsLine = line;
	}

	public static String mainReasonsLine() {
		return mainReasonsLine;
	}

	public static String entitiesLine() {
		return entitiesLine;
	}

	public static String chunksLine() {
		return chunksLine;
	}

	public static boolean probe() {
		return Boolean.getBoolean(PROBE);
	}

	public static int safepointEvery() {
		return Math.max(0, Integer.getInteger(PROBE + ".safepointEvery", 0));
	}

	public static boolean holdLock() {
		return Boolean.getBoolean(PROBE + ".holdLock");
	}

	public static boolean crashOnTimeout() {
		return "crash".equals(System.getProperty(PROBE + ".onTimeout"));
	}

	public static long hangAfter() {
		return Math.max(0, Long.getLong(PROBE + ".hangAfter", 0L));
	}

	public static long timeoutNanos() {
		return Math.max(100, Integer.getInteger(PROBE + ".timeoutMs", 20000)) * 1_000_000L;
	}
}
