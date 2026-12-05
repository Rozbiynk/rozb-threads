package pw.rozb.mc.threads.area;

import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Очереди барьера (п. 2–3): то, что поток области не делает сам, а откладывает главному потоку.
 * Применяются после фазы областей в постоянном порядке: сначала состав списков тика, потом появление и исчезновение
 * сущностей (отслеживание, табло, слушатели), потом последствия записи блоков, задачи на весь мир и в конце данные
 * игроков (статистика, очки табло, достижения). Внутри очереди порядок — порядок записи: события одной сущности пишет
 * только владелец её замка 3×3, поэтому «создана» всегда раньше «удалена».
 *
 * <p>После таймаута фазы зависший поток области ещё может писать мир, а задачи соседних областей — как раз те, что
 * достают за их замок, возможно в его. Тогда применяются только очереди, которые мир не пишут
 * ({@link #applyAfterTimeout}), остальные отбрасываются: сервер всё равно уходит в отказ этапа. Чистая Java.
 */
public final class AreaBarrier {
	private static final ConcurrentLinkedQueue<Runnable> TICK_LISTS = new ConcurrentLinkedQueue<>();
	private static final ConcurrentLinkedQueue<Runnable> TRACKING = new ConcurrentLinkedQueue<>();
	private static final ConcurrentLinkedQueue<Runnable> BLOCKS = new ConcurrentLinkedQueue<>();
	private static final ConcurrentLinkedQueue<Runnable> WORLD = new ConcurrentLinkedQueue<>();
	private static final ConcurrentLinkedQueue<Runnable> DATA = new ConcurrentLinkedQueue<>();

	private AreaBarrier() {
	}

	/** Вызов идёт из потока области: менять общие структуры мира нельзя, только отложить. */
	public static boolean worker() {
		return Thread.currentThread() instanceof AreaPhase.Worker;
	}

	public static void tickList(Runnable r) {
		TICK_LISTS.add(r);
	}

	public static void tracking(Runnable r) {
		TRACKING.add(r);
	}

	/** Последствия записи блоков для структур мира: block events, тикеры блок-сущностей (п. 4 барьера). */
	public static void blocks(Runnable r) {
		BLOCKS.add(r);
	}

	/** Задача, которой нужен весь мир: телепорт питомца к далёкому владельцу и подобное (п. 5 барьера). */
	public static void world(Runnable r) {
		WORLD.add(r);
	}

	/**
	 * Данные игрока, которые мир не пишут: статистика, очки табло, срабатывание критериев достижений (п. 6 барьера).
	 * Применяются и после таймаута фазы ({@link #applyAfterTimeout}). Награда достижения с функцией-командой — забота
	 * пакета данных, как и в ваниле.
	 */
	public static void data(Runnable r) {
		DATA.add(r);
	}

	/** Главный поток, все области закончили. Возвращает число применённых записей. */
	public static int apply() {
		int n = 0;
		for (Runnable r; (r = TICK_LISTS.poll()) != null; n++) r.run();
		// запись из очереди может породить новую (обработчик события спавнит сущность) — она исполняется сразу: поток главный
		for (Runnable r; (r = TRACKING.poll()) != null; n++) r.run();
		for (Runnable r; (r = BLOCKS.poll()) != null; n++) r.run();
		for (Runnable r; (r = WORLD.poll()) != null; n++) r.run();
		for (Runnable r; (r = DATA.poll()) != null; n++) r.run();
		return n;
	}

	/** Итог барьера после таймаута: применено и отброшено записей. */
	public record Partial(int applied, int dropped) {
	}

	/**
	 * Барьер после таймаута фазы: зависший поток области ещё может писать мир. Применяются состав списков тика,
	 * появление и исчезновение сущностей и данные игроков; последствия записи блоков (block events, тикеры,
	 * цепочки соседских обновлений, провода) и задачи на весь мир (взрывы, телепорт питомца, далёкие POI) отбрасываются.
	 * Потеря — redstone и взрывы этого тика у края замков (в сохранение попадёт провод со старой силой) и далёкие отказы
	 * от POI (место останется занятым); запись главным потоком рядом с зависшим может испортить сам чанк.
	 */
	public static Partial applyAfterTimeout() {
		int n = 0, dropped = 0;
		for (Runnable r; (r = TICK_LISTS.poll()) != null; n++) r.run();
		for (Runnable r; (r = TRACKING.poll()) != null; n++) r.run();
		while (BLOCKS.poll() != null) dropped++;
		while (WORLD.poll() != null) dropped++;
		for (Runnable r; (r = DATA.poll()) != null; n++) r.run();
		return new Partial(n, dropped);
	}
}
