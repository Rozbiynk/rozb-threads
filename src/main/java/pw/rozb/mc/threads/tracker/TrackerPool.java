package pw.rozb.mc.threads.tracker;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.IntPredicate;

/**
 * Свой пул фазы трекера (этап 1): фиксированное число потоков-демонов {@code rozb-threads-tracker-N}, шаги с барьером.
 * Чистая Java, без классов Minecraft — проверяется юнит-тестами.
 *
 * <p>Шаг — {@code items} задач, нарезанных на куски по {@code chunk}. Один кусок без отладочного перехвата выполняет главный. Иначе он публикует шаг, будит рабочих и сам
 * берёт куски; кусок забирает тот, кто первым увеличил общий счётчик, поэтому каждая задача выполняется не больше чем
 * одним потоком. Барьер — «все взятые куски закончены»: главный ждёт его с таймаутом. Поздно проснувшийся рабочий видит
 * исчерпанный счётчик и ничего не трогает.
 *
 * <p>Ошибка в задаче (любой {@link Throwable}, в рабочем потоке или в главном) поток не роняет: первая записывается в
 * итог шага, флаг отмены останавливает раздачу кусков и выполнение следующих задач, всё невыполненное возвращается
 * главному ({@link StepResult#leftover()}, начиная с упавшей задачи) — что с этим делать, решает вызывающий. Таймаут:
 * задачи кусков, которые рабочие взяли и не закончили, возвращаются как «в работе» ({@link StepResult#inFlight()}):
 * их данные трогать нельзя, пока {@link StepResult#settled()} не скажет, что поток их отпустил (рабочий может
 * проснуться и доделать текущую задачу; следующие задачи куска он уже не начнёт — отмена). После ошибки или таймаута
 * пул больше не используется ({@link #dead()}).
 *
 * <p>Ожидание рабочих ({@code spinNanos}): закончив шаг, рабочий не засыпает сразу, а до {@code spinNanos} ждёт
 * следующий шаг активно ({@link Thread#onSpinWait}). Шаги фазы идут подряд с короткими промежутками, а пробуждение
 * спящего потока (особенно на виртуальной машине, где простаивающее ядро отдаётся хозяину) бывает дольше самого шага —
 * тогда главный успевает сделать почти всю работу сам. {@link #prewake()} будит рабочих заранее, до публикации шага.
 * 0 — без ожидания, как раньше. Что и в каком порядке выполняют задачи, это не меняет: куски по-прежнему берёт тот,
 * кто первым увеличил счётчик.
 */
public final class TrackerPool implements AutoCloseable {
	/** Задача шага: номер в {@code [0, items)}. */
	@FunctionalInterface
	public interface Task {
		void run(int index) throws Exception;
	}

	/** Отладка стенда: вызывается в рабочем потоке (не в главном) перед каждой задачей. */
	@FunctionalInterface
	public interface Hook {
		void beforeTask(String step, int index) throws Exception;
	}

	public enum Outcome {
		DONE, FAILED, TIMEOUT
	}

	/**
	 * Итог шага. {@code leftover} — задачи, которые не выполнены и уже не выполняются (главный может сделать их сам);
	 * {@code inFlight} — задачи кусков, взятых рабочими и не законченных к таймауту; {@code settled} — отпущена ли
	 * задача (для {@code inFlight}: рабочий вышел из её куска); {@code failedIndex} — задача, бросившая исключение
	 * ({@code -1} — не было); {@code busyThreads} — сколько потоков (с главным) выполнили хотя бы один кусок;
	 * {@code waitNanos} — сколько главный простоял на барьере после своей доли. Раздача: {@code chunks} кусков по
	 * {@code chunk} задач, из них {@code mainChunks} взял главный, его время в своей доле — {@code mainNanos};
	 * {@code wakeNanos} — от публикации шага до первого куска, взятого рабочим ({@code -1} — рабочие не взяли ни одного).
	 */
	public record StepResult(Outcome outcome, Throwable error, String errorThread, int failedIndex, int[] leftover,
			int[] inFlight, IntPredicate settled, int busyThreads, long waitNanos, int chunks, int chunk, int mainChunks,
			long mainNanos, long wakeNanos) {
	}

	private static final int[] EMPTY = new int[0];
	private static final int TODO = 0, RUNNING = 1, DONE = 2, FAILED = 3, STOPPED = 4;

	/** Поток пула: по классу потока миксины узнают, что код идёт в рабочем потоке фазы. */
	public static final class Worker extends Thread {
		/**
		 * Тик трекеров в пуле ({@code TrackerPhase}, {@link SendRoute}): номер трекера, чей тик идёт в этом потоке (-1 —
		 * никакой), тик фазы, в котором он начат, буфер фазы и сам трекер. Пишет и читает только этот поток.
		 */
		int sendSlot = -1;
		int sendEpoch;
		SendBuffer sendBuf;
		Object sendOwner;

		Worker(Runnable r, String name) {
			super(r, name);
		}
	}

	private static final class Step {
		final String name;
		final Task task;
		final int items;
		final int chunk;
		final int chunks;
		final AtomicInteger next = new AtomicInteger();
		final AtomicInteger finished = new AtomicInteger();
		final AtomicIntegerArray state;
		/** Сколько задач куска выполнено подряд с начала (у недоделанного куска — где он остановился). */
		final AtomicIntegerArray progress;
		final AtomicReference<Throwable> error = new AtomicReference<>();
		volatile String errorThread;
		volatile int failedIndex = -1;
		volatile boolean cancel;
		final AtomicInteger busy = new AtomicInteger();
		final Thread main;
		/** Когда шаг опубликован и когда рабочий взял первый кусок ({@code -1} — ещё не брал). */
		final long published = System.nanoTime();
		final AtomicLong firstWorker = new AtomicLong(-1);
		/** Сколько кусков взял главный поток (пишет только он). */
		int mainChunks;

		Step(String name, Task task, int items, int chunk, Thread main) {
			this.name = name;
			this.task = task;
			this.items = items;
			this.chunk = chunk;
			this.chunks = (items + chunk - 1) / chunk;
			this.state = new AtomicIntegerArray(chunks);
			this.progress = new AtomicIntegerArray(chunks);
			this.main = main;
		}

		boolean settled(int index) {
			if (index < 0 || index >= items) return true;
			int st = state.get(index / chunk);
			return st != TODO && st != RUNNING;
		}
	}

	private final Worker[] threads;
	private final Hook hook;
	private final long spinNanos;
	private volatile Step current;
	private volatile boolean closed;
	private volatile boolean dead;

	public TrackerPool(int size, String prefix, Hook hook) {
		this(size, prefix, hook, 0);
	}

	/** {@code spinNanos} — сколько рабочий ждёт следующий шаг активно, прежде чем заснуть (0 — сразу засыпает). */
	public TrackerPool(int size, String prefix, Hook hook, long spinNanos) {
		if (size < 1) throw new IllegalArgumentException("пул меньше 1: " + size);
		this.hook = hook;
		this.spinNanos = Math.max(0, spinNanos);
		threads = new Worker[size];
		for (int i = 0; i < size; i++) {
			Worker t = new Worker(this::loop, prefix + (i + 1));
			t.setDaemon(true);
			threads[i] = t;
		}
		for (Worker t : threads) t.start();
	}

	public int size() {
		return threads.length;
	}

	/** Сколько рабочий ждёт следующий шаг активно, нс. */
	public long spinNanos() {
		return spinNanos;
	}

	/**
	 * Разбудить рабочих заранее: шаг вот-вот будет, пусть ждут его активно ({@code spinNanos}). Без ожидания ничего не
	 * делает — проснувшийся рабочий сразу заснул бы снова.
	 */
	public void prewake() {
		if (spinNanos == 0 || closed) return;
		for (Worker t : threads) LockSupport.unpark(t);
	}

	/** После ошибки или таймаута шага пул больше не используется (рабочий мог зависнуть с данными шага). */
	public boolean dead() {
		return dead;
	}

	/** Идёт ли код в рабочем потоке пула (не в главном). */
	public static boolean inWorker() {
		return Thread.currentThread() instanceof Worker;
	}

	/** Идёт шаг пула: главный поток тоже берёт его куски, параллельно рабочим. */
	private static volatile boolean stepActive;
	/** Был таймаут: рабочий мог зависнуть посреди задачи и проснуться когда угодно. */
	private static volatile boolean hungWorker;

	/**
	 * Нужен ли общий замок обработчикам, которые зовёт код шага: в рабочем потоке, в любом потоке, пока идёт шаг (главный
	 * берёт куски наравне с рабочими), и навсегда после таймаута (зависший рабочий может доделывать задачу, пока главный
	 * работает один).
	 */
	public static boolean handlersNeedLock() {
		return stepActive || hungWorker || inWorker();
	}

	/**
	 * Только для тестов: забыть отметку о зависшем рабочем (её ставит тест с таймаутом и сам же отпускает рабочего).
	 * Отметка общая на процесс, без сброса тесты замка зависели бы от порядка запуска.
	 */
	static void forgetHungWorkerForTests() {
		hungWorker = false;
	}

	private void loop() {
		// Помним только уникальный массив шага. Сама задача может удерживать мир после таймаута.
		AtomicIntegerArray seen = null;
		while (!closed) {
			Step s = current;
			if (s == null || s.state == seen) {
				if (spinNanos > 0 && spin(seen)) continue;
				LockSupport.park(this);
				continue;
			}
			seen = s.state;
			work(s, false);
		}
	}

	/** Ждать новый шаг активно, не дольше {@link #spinNanos}: true — шаг пришёл или пул закрыт. */
	private boolean spin(AtomicIntegerArray seen) {
		long end = System.nanoTime() + spinNanos;
		do {
			Thread.onSpinWait();
			Step s = current;
			if (closed || s != null && s.state != seen) return true;
		} while (System.nanoTime() - end < 0);
		return false;
	}

	/** Брать и выполнять куски шага, пока они есть и нет отмены. Возвращает, выполнил ли поток хоть один кусок. */
	private boolean work(Step s, boolean isMain) {
		boolean any = false;
		while (!s.cancel) {
			int c = s.next.getAndIncrement();
			if (c >= s.chunks) break;
			if (!any) {
				any = true;
				s.busy.incrementAndGet();
				if (!isMain && s.firstWorker.get() < 0) s.firstWorker.compareAndSet(-1, System.nanoTime());
			}
			if (isMain) s.mainChunks++;
			s.state.set(c, RUNNING);
			int from = c * s.chunk, to = Math.min(s.items, from + s.chunk);
			int i = from;
			try {
				for (; i < to && !s.cancel; i++) {
					if (!isMain && hook != null) hook.beforeTask(s.name, i);
					if (s.cancel) break;
					s.task.run(i);
					s.progress.lazySet(c, i + 1 - from);
				}
				s.state.set(c, i < to ? STOPPED : DONE);
			} catch (Throwable e) {
				if (s.error.compareAndSet(null, e)) {
					s.failedIndex = i;
					s.errorThread = Thread.currentThread().getName();
				}
				s.cancel = true;
				s.state.set(c, FAILED);
			} finally {
				s.finished.incrementAndGet();
				if (!isMain) LockSupport.unpark(s.main);
			}
		}
		return any;
	}

	/**
	 * Выполнить шаг из главного потока: рабочие и сам главный берут куски, главный ждёт барьер не дольше
	 * {@code timeoutNanos} после того, как кончилась его доля. При {@code items <= 0} ничего не делает.
	 */
	public StepResult run(String name, int items, int chunk, Task task, long timeoutNanos) {
		if (dead) throw new IllegalStateException("пул фазы трекера после ошибки не используется");
		if (items <= 0) {
			return new StepResult(Outcome.DONE, null, null, -1, EMPTY, EMPTY, i -> true, 0, 0, 0, Math.max(1, chunk),
				0, 0, -1);
		}
		Step s = new Step(name, task, items, Math.max(1, chunk), Thread.currentThread());
		stepActive = true;
		if (s.chunks > 1 || hook != null) {
			current = s;
			for (Worker t : threads) LockSupport.unpark(t);
		}
		long m0 = System.nanoTime();
		work(s, true);
		long mainNanos = System.nanoTime() - m0;
		// после отмены (ошибка) невзятые куски забирает главный: дальше их уже никто не возьмёт
		int expected = Math.min(s.next.getAndSet(s.chunks), s.chunks);
		long t0 = System.nanoTime(), deadline = t0 + timeoutNanos;
		boolean timeout = false;
		while (s.finished.get() < expected) {
			long left = deadline - System.nanoTime();
			if (left <= 0) {
				timeout = true;
				break;
			}
			LockSupport.parkNanos(this, Math.min(left, 1_000_000L));
		}
		long wait = System.nanoTime() - t0;
		if (timeout) {
			s.cancel = true; // рабочий, если проснётся, не начнёт следующих задач своего куска
			hungWorker = true;
		}
		current = null;
		stepActive = false;

		long first = s.firstWorker.get();
		if (!timeout && !s.cancel && expected == s.chunks && s.error.get() == null) {
			// finished публикует результаты всех кусков. Разбор хвостов нужен только при сбое.
			return new StepResult(Outcome.DONE, null, null, -1, EMPTY, EMPTY, i -> true, s.busy.get(),
				wait, s.chunks, s.chunk, s.mainChunks, mainNanos, first < 0 ? -1 : first - s.published);
		}
		List<Integer> leftover = new ArrayList<>();
		List<Integer> inFlight = new ArrayList<>();
		for (int c = expected; c < s.chunks; c++) addRange(leftover, s, c, 0);
		for (int c = 0; c < expected; c++) {
			int st = s.state.get(c);
			if (st == FAILED || st == STOPPED) addRange(leftover, s, c, s.progress.get(c));
			else if (st == RUNNING || st == TODO) addRange(inFlight, s, c, s.progress.get(c));
		}
		Outcome out = timeout ? Outcome.TIMEOUT : s.error.get() != null ? Outcome.FAILED : Outcome.DONE;
		if (out != Outcome.DONE) dead = true;
		return new StepResult(out, s.error.get(), s.errorThread, s.failedIndex, toArray(leftover), toArray(inFlight),
			s::settled, s.busy.get(), wait, s.chunks, s.chunk, s.mainChunks, mainNanos, first < 0 ? -1 : first - s.published);
	}

	private static void addRange(List<Integer> out, Step s, int c, int done) {
		int from = c * s.chunk + done, to = Math.min(s.items, c * s.chunk + s.chunk);
		for (int i = from; i < to; i++) out.add(i);
	}

	private static int[] toArray(List<Integer> l) {
		int[] a = new int[l.size()];
		for (int i = 0; i < a.length; i++) a[i] = l.get(i);
		return a;
	}

	/** Стеки потоков пула — для лога при таймауте. */
	public String stacks() {
		StringBuilder b = new StringBuilder();
		for (Worker t : threads) {
			b.append('"').append(t.getName()).append("\" ").append(t.getState()).append('\n');
			for (StackTraceElement e : t.getStackTrace()) b.append("\tat ").append(e).append('\n');
		}
		return b.toString();
	}

	@Override
	public void close() {
		closed = true;
		dead = true;
		for (Worker t : threads) LockSupport.unpark(t);
	}
}
