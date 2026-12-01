package pw.rozb.mc.threads.area;

/**
 * Этап 2.2: что {@link AreaMovedEntities} хранит в сущности (вставка {@code AreaEntityMovedState}). Место конца
 * прошлого тика пишет тот, кто её тикал (поток области или главный), читает главный поток при раскладке — фазы
 * разделены барьером. Место до телепорта пишет тот, кто телепортирует (поток области — свою сущность посреди её тика,
 * главный — команда, барьер, точка безопасности). Состояние переноса пишет и читает только главный поток.
 */
public interface AreaMovedEntity {
	/**
	 * X конца прошлого тика; не-число — тика ещё не было. Если посреди тика сущность телепортировалась, здесь место до
	 * телепорта: раскладка сравнит его с новым.
	 */
	double rozbThreads$tickedX();

	double rozbThreads$tickedZ();

	void rozbThreads$ticked(double x, double z);

	/** Раскладка увидела прыжок: место до телепорта забыть. */
	void rozbThreads$jumpSeen();

	/** Состояние переноса или {@code null} — сущность ничего со старого места не несёт. */
	Object rozbThreads$moved();

	void rozbThreads$moved(Object state);

	/** Все перемещения прошлого тика ({@code finalMovementsThisTick}) лежат в замке области с полосой {@code margin}. */
	boolean rozbThreads$movementsInLock(long area, int areaSizeChunks, int margin);
}
