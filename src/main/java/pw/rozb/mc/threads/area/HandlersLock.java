package pw.rozb.mc.threads.area;

/**
 * Общий замок обработчиков — один на весь мод («Порядок замков»): под ним зовутся обработчики
 * событий непомеченных модов из рабочих потоков фазы трекера (этап 1) и фазы областей (этап 2). Реентерабельный.
 *
 * <p>Замок живёт на мониторе, который фаза областей использует как свой: поток области, ждущий замок, для неё
 * остановлен, а пока идёт точка безопасности (монитор у главного потока), новый владелец появиться не может. Главному
 * потоку внутри точки безопасности замок выдаётся сразу — его может держать остановленный поток области, а все потоки
 * областей стоят. Чистая Java.
 */
public final class HandlersLock {
	/** Замок мода. Фаза областей создаётся на нём; отдельные экземпляры — только в тестах. */
	public static final HandlersLock GLOBAL = new HandlersLock();

	/** Учёт остановленных потоков области: зовётся под монитором замка. */
	interface Waiters {
		/** Поток области встал ждать замок (больше не исполняет работу). */
		void parked();

		/** Поток области получил замок и продолжает. */
		void resumed();
	}

	final Object mon = new Object();
	// под mon
	private Thread owner;
	private int depth;
	Thread pumpThread;
	int pumpBypass;
	Waiters waiters;
	/** Встряска фазы областей на этом замке ({@link AreaShake}); ставит фаза при создании. */
	volatile AreaShake shake;

	public void lock() {
		Thread me = Thread.currentThread();
		AreaShake sh = shake;
		// встряска только у потоков области: до замка и сразу после него (держа)
		if (sh != null && AreaPhase.currentWorker() == null) sh = null;
		if (sh != null) sh.pause();
		lock0(me);
		if (sh != null) sh.pause();
	}

	private void lock0(Thread me) {
		synchronized (mon) {
			if (pumpThread == me) {
				pumpBypass++;
				return;
			}
			if (owner == me) {
				depth++;
				return;
			}
			if (owner != null) {
				Waiters w = AreaPhase.currentWorker() != null ? waiters : null;
				if (w != null) {
					w.parked();
					mon.notifyAll();
				}
				boolean interrupted = false;
				while (owner != null) {
					try {
						mon.wait();
					} catch (InterruptedException e) {
						interrupted = true;
					}
				}
				if (w != null) w.resumed();
				if (interrupted) me.interrupt();
			}
			owner = me;
			depth = 1;
		}
	}

	public void unlock() {
		Thread me = Thread.currentThread();
		synchronized (mon) {
			if (pumpThread == me && pumpBypass > 0) {
				pumpBypass--;
				return;
			}
			if (owner != me) throw new IllegalMonitorStateException("общий замок держит другой поток");
			if (--depth == 0) {
				owner = null;
				mon.notifyAll();
			}
		}
		AreaShake sh = shake;
		if (sh != null && AreaPhase.currentWorker() != null) sh.pause();
	}

	/** Держит ли замок вызывающий поток. */
	public boolean heldByCurrentThread() {
		synchronized (mon) {
			return owner == Thread.currentThread();
		}
	}

	/** Работа области вышла, не отпустив замок (исключение): отнять, иначе остальные встанут навсегда. Под монитором. */
	boolean forceRelease(Thread t) {
		if (owner == t) {
			owner = null;
			depth = 0;
			return true;
		}
		return false;
	}

	/** Имя владельца для отчёта сторожа. Под монитором. */
	String ownerName() {
		return owner == null ? "свободен" : owner.getName();
	}
}
