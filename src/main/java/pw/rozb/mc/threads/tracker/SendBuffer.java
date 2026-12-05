package pw.rozb.mc.threads.tracker;

import java.util.Arrays;

/**
 * Буфер пакетов трекеров для тика в пуле : рабочий поток выполняет
 * {@code tryTick} трекера, а то, что {@code sendChanges} хотел разослать зрителям, складывается сюда по номеру трекера
 * в фазе. Главный поток после барьера отправляет записи штатными методами трекера в том же порядке — получатели
 * ({@code seenBy} на момент отправки) и порядок пакетов по соединению те же, что у VMP. Чистая Java.
 *
 * <p>Запись — пара «вид, пакет»: {@link #TRACKING} — зрителям, {@link #SELF} — зрителям и самому игроку, любой другой
 * объект — фильтр получателей ({@code Predicate} из {@code sendToTrackingPlayersFiltered}). Если рассылку посреди
 * тика трекера запросил другой трекер, вид оборачивается в {@link Foreign}.
 *
 * <p>Потоки: записи номера {@code s} пишет только поток, который выполняет задачу этого номера; главный читает после
 * барьера шага. Размер массивов меняет только главный поток вне шага.
 */
final class SendBuffer {
	static final Object TRACKING = new Object(), SELF = new Object();

	/** Рассылку запросил не тот трекер, чей тик идёт. */
	record Foreign(Object tracker, Object kind) {
	}

	interface Sink {
		void send(Object tracker, Object kind, Object packet);
	}

	/**
	 * Тик фазы, у которой сейчас идёт шаг «тик трекеров» с этим буфером; 0 — шаг не идёт. Пишет главный поток до и после
	 * шага, читают рабочие ({@link SendRoute}): тик, начатый в другом тике фазы, в буфер уже не пишет.
	 */
	volatile int stepEpoch;
	private Object[][] buf = new Object[256][];
	private int[] len = new int[256];

	void ensure(int slots) {
		if (buf.length >= slots) return;
		int c = Math.max(slots, buf.length * 2);
		buf = Arrays.copyOf(buf, c);
		len = Arrays.copyOf(len, c);
	}

	/** Поток задачи номера {@code s}: трекер {@code tracker} просит разослать {@code packet}; {@code owner} — трекер задачи. */
	void add(int s, Object owner, Object tracker, Object kind, Object packet) {
		Object[] b = buf[s];
		int n = len[s];
		if (b == null) {
			b = new Object[4];
			buf[s] = b;
		} else if (n == b.length) {
			b = Arrays.copyOf(b, n * 2);
			buf[s] = b;
		}
		b[n] = tracker == owner ? kind : new Foreign(tracker, kind);
		b[n + 1] = packet;
		len[s] = n + 2;
	}

	boolean empty(int s) {
		return len[s] == 0;
	}

	/** Главный поток: отправить записи номера {@code s} по порядку и забыть их. Возвращает число пакетов. */
	int flush(int s, Object owner, Sink sink) {
		int n = len[s];
		if (n == 0) return 0;
		Object[] b = buf[s];
		// сначала забыть: отправка может бросить исключение, второй раз те же пакеты уйти не должны
		len[s] = 0;
		if (b.length > 16) buf[s] = null;
		try {
			for (int i = 0; i < n; i += 2) {
				Object kind = b[i];
				if (kind instanceof Foreign f) sink.send(f.tracker(), f.kind(), b[i + 1]);
				else sink.send(owner, kind, b[i + 1]);
			}
		} finally {
			if (b.length <= 16) Arrays.fill(b, 0, n, null);
		}
		return n / 2;
	}

	/** Главный поток: забыть записи номера {@code s} без отправки (трекер в карантине или фаза брошена). */
	void drop(int s) {
		int n = len[s];
		if (n == 0) return;
		len[s] = 0;
		Object[] b = buf[s];
		if (b != null) {
			if (b.length > 16) buf[s] = null;
			else Arrays.fill(b, 0, n, null);
		}
	}
}
