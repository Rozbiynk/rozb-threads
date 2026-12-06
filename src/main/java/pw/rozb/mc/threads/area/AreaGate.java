package pw.rozb.mc.threads.area;

/**
 * Состояние этапа 2 (фазы областей), разделяемое между загрузчиком миксинов и модом. Чистая Java.
 */
public final class AreaGate {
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

	/** Сброс накопленных строк отчёта при остановке сервера. */
	public static void resetLines() {
		entitiesLine = null;
		chunksLine = null;
		mainReasonsLine = null;
	}
}
