package pw.rozb.mc.threads.tracker;

/**
 * Проигрывание режима {@code compute} на главном потоке — порядок вызовов цикла VMP по спискам игроков из шага 1
 * ({@link PlayerActions}). Чистая Java: трекеры, игроки и их наборы — за {@link Ops}, здесь только порядок; его
 * проверяют тесты на подставных трекерах. Счётчики последнего прогона — в полях.
 *
 * <p>Порядок VMP на игрока: позиция VMP игрока; по его списку — «убрать» ({@code removePlayer} и правка набора) или
 * «обработать»: при первой встрече трекера за тик {@code tryTick} (если чанк в зоне тика сущностей или, с
 * {@code fixes.vmpFarSync}, трекер вне зоны надо дотикать — {@link Ops#tickDue}), затем
 * {@code updatePlayer} при расхождении видимости и добавление в набор нового. После всех игроков —
 * {@code updatePosition} трекеров в порядке первой встречи.
 */
final class TrackerReplay {
	/**
	 * Зона тика трекера, посчитанная шагом 1 (массив {@code tickRange} фазы): ещё не считано; чанк в зоне тика сущностей;
	 * вне зоны; вне зоны, а позиция у клиентов отстала ({@code fixes.vmpFarSync}: дотикать, если есть зрители); вне
	 * зоны и дотикан (ставит поток, тикавший трекер, — для счёта).
	 */
	static final byte RANGE_UNKNOWN = 0, RANGE_IN = 1, RANGE_OUT = 2, RANGE_FAR = 3, RANGE_FAR_TICKED = 4;

	/** Тикал ли трекер в этом тике по отметке зоны (счёт после тика в пуле). */
	static boolean ticked(byte range) {
		return range == RANGE_IN || range == RANGE_FAR_TICKED;
	}

	/** Что проигрывание делает с трекерами и игроками; {@code s} — номер трекера в фазе, {@code p} — номер игрока. */
	interface Ops {
		/** Позиция VMP игрока ({@code vmpTracking$updatePosition}). */
		void playerPosition(int p);

		/** Середина цикла по игрокам (отладка стенда: сбой на главном потоке посреди проигрывания). */
		void midway();

		/** «Убрать»: {@code removePlayer} трекера, снятого из зоны игрока, и правка его набора. */
		void remove(int p, Object tracker);

		boolean quarantined(Object tracker);

		boolean quarantined(int s);

		/**
		 * Тикать ли трекер при первой встрече: чанк в зоне тика сущностей или ({@code fixes.vmpFarSync}) вне зоны со
		 * зрителями и отставшей позицией — тогда у сущности уже стоит {@code needsSync}.
		 */
		boolean tickDue(int s);

		void tryTick(int s);

		void updatePlayer(int s, int p);

		/** Трекер вошёл в зону игрока — в набор игрока. */
		void add(int p, int s);

		void updatePosition(int s);

		/** Тик в пуле: отправить буфер пакетов трекера. */
		void flush(int s);
	}

	int pairs, flips, removes, ticked;

	private void reset() {
		pairs = flips = removes = ticked = 0;
	}

	/**
	 * Без тика в пуле: трекер тикает главный поток при первой встрече. {@code seen} — отметка первой встречи (номер тика
	 * фазы {@code epoch}), {@code order} — порядок первой встречи (на выходе).
	 */
	void plain(PlayerActions[] acts, int players, int[] seen, int epoch, int[] order, Ops o) {
		reset();
		int n = 0;
		for (int p = 0; p < players; p++) {
			PlayerActions a = acts[p];
			o.playerPosition(p);
			if (p == players / 2) o.midway();
			for (int i = 0, size = a.size(); i < size; i++) {
				int act = a.act(i);
				if (PlayerActions.isRemove(act)) {
					o.remove(p, a.removed(act));
					removes++;
					continue;
				}
				int s = PlayerActions.slot(act);
				pairs++;
				if (seen[s] != epoch) {
					seen[s] = epoch;
					order[n++] = s;
					if (o.tickDue(s)) {
						o.tryTick(s);
						ticked++;
					}
				}
				if (PlayerActions.isFlip(act)) {
					o.updatePlayer(s, p);
					flips++;
				}
				if (PlayerActions.isNew(act)) o.add(p, s);
			}
		}
		for (int k = 0; k < n; k++) o.updatePosition(order[k]);
	}

	/**
	 * После тика в пуле: при первой встрече главный поток не тикает трекер, а отправляет его буфер; {@code pooled} —
	 * итог тика в пуле (0 — не тикал, тикает главный; 1 — сделан целиком вместе с {@code updatePosition}; 2 — упал
	 * посреди: часть пакетов в буфере, {@code updatePosition} — главный); {@code tickRange} — зона тика из шага 1
	 * и тика в пуле ({@link #RANGE_IN}, {@link #RANGE_FAR_TICKED} — тикал). Трекеры в карантине ({@code anyQuarantined})
	 * не трогаются вовсе: ни пары, ни буфер.
	 */
	void pooled(PlayerActions[] acts, int players, int[] met, int epoch, int[] order, byte[] pooled, byte[] tickRange,
			boolean anyQuarantined, Ops o) {
		reset();
		int n = 0;
		for (int p = 0; p < players; p++) {
			PlayerActions a = acts[p];
			o.playerPosition(p);
			if (p == players / 2) o.midway();
			for (int i = 0, size = a.size(); i < size; i++) {
				int act = a.act(i);
				if (PlayerActions.isRemove(act)) {
					Object t = a.removed(act);
					if (anyQuarantined && o.quarantined(t)) continue;
					o.remove(p, t);
					removes++;
					continue;
				}
				int s = PlayerActions.slot(act);
				if (anyQuarantined && o.quarantined(s)) continue;
				pairs++;
				if (met[s] != epoch) {
					met[s] = epoch;
					byte done = pooled[s];
					if (done != 0) {
						o.flush(s);
						if (done == 2) order[n++] = s;
						if (ticked(tickRange[s])) ticked++;
					} else {
						order[n++] = s;
						if (o.tickDue(s)) {
							o.tryTick(s);
							ticked++;
						}
					}
				}
				if (PlayerActions.isFlip(act)) {
					o.updatePlayer(s, p);
					flips++;
				}
				if (PlayerActions.isNew(act)) o.add(p, s);
			}
		}
		for (int k = 0; k < n; k++) o.updatePosition(order[k]);
	}
}
