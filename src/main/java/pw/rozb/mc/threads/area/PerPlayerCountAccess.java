package pw.rozb.mc.threads.area;

/**
 * Доступ к таблице счётчиков «игрок × категория» для обмена между потоками.
 *
 * <p>Позволяет одному владельцу (например, потоку области) отдавать свою таблицу другому
 * и забирать из неё данные без прямой зависимости от конкретной реализации.
 */
public interface PerPlayerCountAccess {
	/** Возвращает таблицу счётчиков этого владельца. */
	PerPlayerCountTable rozbThreads$table();

	/** Подключает этот экземпляр к общей таблице счётчиков {@code source}. */
	void rozbThreads$shareFrom(PerPlayerCountAccess source);

	/** Сбрасывает накопленные счётчики. */
	void rozbThreads$clear();
}