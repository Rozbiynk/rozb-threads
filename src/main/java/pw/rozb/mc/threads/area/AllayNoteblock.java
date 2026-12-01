package pw.rozb.mc.threads.area;

import net.minecraft.core.GlobalPos;

/**
 * Этап 2.2: последний известный ответ «на месте ли нотный блок тихони» (вставка {@code AreaAllayNoteblockState}).
 * Пишет главный поток на барьере, читает поток области, в которой тикает тихоня.
 */
public interface AllayNoteblock {
	GlobalPos rozbThreads$noteblockPos();

	boolean rozbThreads$noteblockThere();

	/** Время мира ({@code getGameTime}), когда барьер дал ответ. */
	long rozbThreads$noteblockAt();

	void rozbThreads$noteblock(GlobalPos pos, boolean there, long at);

	boolean rozbThreads$noteblockPending();

	void rozbThreads$noteblockPending(boolean pending);

	/**
	 * Отдать потоку области «блока нет». Только ответ по той же позиции и только с прошлого барьера: ваниль на «нет»
	 * стирает память о блоке, а блок за это время могли сломать и поставить снова. Старый ответ считается неизвестным —
	 * поток области говорит «на месте» и просит новую проверку. Чистая Java.
	 */
	static boolean gone(boolean samePos, boolean there, long answeredAt, long now) {
		return samePos && !there && now >= answeredAt && now - answeredAt <= 1;
	}
}
