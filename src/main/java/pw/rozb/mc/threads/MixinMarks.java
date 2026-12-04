package pw.rozb.mc.threads;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Вставки-ускорения, которые не встали (у ускорений {@code require = 0}: без вставки работа идёт прежним путём, сервер
 * не падает). Отметки ставят {@code ThreadsMixinPlugin} (точки вызова нет — сверка с полным дескриптором) и проверка
 * при старте ({@code AreaStartupCheck.speedups}: обработчики миксина не вшиты в класс); {@code /threads} показывает их
 * одной строкой. У вставок со своей отметкой (кэш createState, кэш прав Axiom, исправления VMP, фаза трекера) — своя
 * строка, сюда они не пишутся. Чистая Java.
 */
public final class MixinMarks {
	private static final Map<String, String> NOT_APPLIED = new LinkedHashMap<>();

	private MixinMarks() {
	}

	/** Вставка {@code what} не встала по причине {@code why}; {@code true} — отметка новая (писать в лог). */
	public static synchronized boolean notApplied(String what, String why) {
		return NOT_APPLIED.putIfAbsent(what, why) == null;
	}

	/** Не вставшие вставки: «что — почему», в порядке отметок. */
	public static synchronized List<String> notApplied() {
		List<String> out = new ArrayList<>();
		NOT_APPLIED.forEach((what, why) -> out.add(what + " — " + why));
		return out;
	}

	/** Для тестов. */
	static synchronized void clear() {
		NOT_APPLIED.clear();
	}
}
