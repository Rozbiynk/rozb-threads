package pw.rozb.mc.threads.tracker;

/**
 * Куда идёт рассылка трекера ({@code sendToTrackingPlayers*}), которую запросил рабочий поток пула во время тика
 * трекеров в пуле (режим {@code compute}, ключ {@code trackerPool}). Решение — по самому потоку: какой трекер он тикает
 * ({@link TrackerPool.Worker#sendSlot}), в каком тике фазы начат этот тик ({@link TrackerPool.Worker#sendEpoch}) и идёт ли
 * ещё у фазы этот шаг ({@link SendBuffer#stepEpoch}). Глобальное поле «у какой фазы шаг» для рабочих не годится: после
 * таймаута оно уже пустое (или чужое), а зависший рабочий, проснувшись посреди {@code sendChanges}, пошёл бы ванильным
 * путём — перебирать {@code seenBy} и звать {@code connection.send} из потока пула, пока главный вне фазы меняет тот же
 * {@code seenBy} (выход игрока, смерть сущности). Чистая Java.
 *
 * <ul>
 *   <li>{@link #DIRECT} — поток не тикает трекер в пуле (режим {@code full}, шаги 0–1, счёт мобов, опыт
 *       {@code poolSendDirect}): обычная рассылка;</li>
 *   <li>{@link #BUFFER} — шаг, в котором начат тик, ещё идёт: пакет в буфер фазы, отправит главный в порядке VMP;</li>
 *   <li>{@link #DROP} — шаг уже кончился (таймаут барьера: главный ушёл дальше, трекер в карантине): пакет выбрасывается,
 *       напрямую рабочий пула не шлёт никогда.</li>
 * </ul>
 *
 * <p>Что дальше с трекером в карантине. Проснувшийся рабочий доделывает только текущую задачу (следующие задачи куска
 * отменены): поля трекера и его {@code ServerEntity} меняет он один — главный поток трекер не трогает
 * ({@code replayPooled} и порт цикла VMP его пропускают, буфер его номера выбрасывается). Рассылки этого
 * {@code sendChanges} теряются: база позиции и флаги «изменено» у {@code ServerEntity} уже сдвинуты, поэтому клиенты
 * зрителей до следующей полной синхронизации позиции видят сущность со сдвигом, а выброшенные изменения данных
 * сущности — до следующего изменения того же значения. Когда рабочий выйдет из куска ({@link TrackerPool.StepResult#settled}),
 * в начале следующего тика фазы трекер выходит из карантина ({@code TrackerRuntime.releaseQuarantine}) и дальше тикает
 * исходным путём VMP на главном потоке: этап после таймаута выключен до перезапуска, пул мёртв, буфер фазы больше не
 * отправляется. Не проснётся рабочий никогда — трекер так и стоит в карантине: фаза идёт портом цикла VMP в обход
 * него, сущность для зрителей замирает.
 */
final class SendRoute {
	static final int DIRECT = 0, BUFFER = 1, DROP = 2;

	private SendRoute() {
	}

	/**
	 * {@code slot} — номер трекера, чей тик идёт в потоке (-1 — тика в пуле нет); {@code taskEpoch} — тик фазы, в котором
	 * этот тик начат; {@code stepEpoch} — тик фазы, у которой сейчас идёт шаг «тик трекеров» (0 — шаг не идёт; номера
	 * тиков фазы начинаются с 1, {@code TrackerRuntime.nextEpoch}).
	 */
	static int decide(int slot, int taskEpoch, int stepEpoch) {
		if (slot < 0) return DIRECT;
		return taskEpoch != 0 && taskEpoch == stepEpoch ? BUFFER : DROP;
	}

	/** Рабочий пула начинает тик трекера {@code owner} с номером {@code slot} в тике фазы {@code epoch}. */
	static void enter(TrackerPool.Worker w, SendBuffer buf, int epoch, int slot, Object owner) {
		w.sendBuf = buf;
		w.sendOwner = owner;
		w.sendEpoch = epoch;
		w.sendSlot = slot;
	}

	/** Рабочий закончил тик трекера (в том числе с исключением). */
	static void leave(TrackerPool.Worker w) {
		w.sendSlot = -1;
		w.sendOwner = null;
	}

	/**
	 * Рассылка из рабочего пула: решение и, для {@link #BUFFER}, запись в буфер. {@code tracker} — трекер, чей метод
	 * рассылки вызван (может быть не тот, что тикает), {@code kind} — вид рассылки ({@link SendBuffer}).
	 */
	static int fromWorker(TrackerPool.Worker w, Object tracker, Object kind, Object packet) {
		int s = w.sendSlot;
		if (s < 0) return DIRECT;
		SendBuffer b = w.sendBuf;
		int r = decide(s, w.sendEpoch, b == null ? 0 : b.stepEpoch);
		// гонка с концом шага безвредна: запоздалая запись ложится в номер трекера в карантине, его буфер не отправляется
		if (r == BUFFER) b.add(s, w.sendOwner, tracker, kind, packet);
		return r;
	}
}
