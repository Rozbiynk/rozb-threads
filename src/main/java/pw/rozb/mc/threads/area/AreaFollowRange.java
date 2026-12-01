package pw.rozb.mc.threads.area;

/**
 * Атрибут сущности с пределом {@code follow_range} ({@link AreaRanges}): значение, которое вышло бы без предела. Ставит
 * миксин в {@code AttributeInstance}; пишет и читает поток, который тикает сущность.
 */
public interface AreaFollowRange {
	/** Значение без предела при последнем пересчёте; не-число — пересчёта ещё не было или атрибут другой. */
	double rozbThreads$unclamped();
}
