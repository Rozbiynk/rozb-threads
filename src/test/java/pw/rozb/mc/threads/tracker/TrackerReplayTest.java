package pw.rozb.mc.threads.tracker;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Порядок проигрывания режима {@code compute} на подставных трекерах: журнал наблюдаемого (пакеты по порядку, снятия,
 * смены видимости, правки наборов, позиции VMP игроков) у {@link TrackerReplay#plain} и у {@link TrackerReplay#pooled}
 * после «тика в пуле» должен совпасть с журналом цикла VMP, написанного здесь буквально. {@code updatePosition} трекера
 * проверяется отдельно: ровно один раз, у всех встреченных, после его тика.
 */
class TrackerReplayTest {
	/** Сценарий одного тика фазы. */
	private static final class World {
		final int trackers, players;
		final PlayerActions[] acts;
		/** Пакеты тика трекера; у некоторых — пакет «чужого» трекера (рассылка другого трекера посреди тика). */
		final List<List<String[]>> packets = new ArrayList<>();
		final boolean[] inRange;
		/** Итог тика в пуле: 0 — не тикал (главный поток), 1 — целиком, 2 — упал посреди. */
		final byte[] pooled;
		/** Сколько пакетов успел упавший тик. */
		final int[] failAfter;
		final Set<Object> quarantined = new HashSet<>();
		final List<Object> removedTrackers = new ArrayList<>();

		World(long seed, boolean withPool, boolean withQuarantine) {
			Random r = new Random(seed);
			trackers = 1 + r.nextInt(40);
			players = 1 + r.nextInt(8);
			inRange = new boolean[trackers];
			pooled = new byte[trackers];
			failAfter = new int[trackers];
			for (int s = 0; s < trackers; s++) {
				inRange[s] = r.nextInt(4) != 0;
				List<String[]> l = new ArrayList<>();
				int n = inRange[s] ? r.nextInt(4) : 0;
				for (int k = 0; k < n; k++) {
					String owner = r.nextInt(8) == 0 ? "t" + r.nextInt(trackers) : "t" + s;
					l.add(new String[] {owner, "p" + s + "." + k});
				}
				packets.add(l);
				if (withPool) {
					int x = r.nextInt(10);
					pooled[s] = (byte) (x < 2 ? 0 : x < 9 ? 1 : 2);
					failAfter[s] = n == 0 ? 0 : r.nextInt(n + 1);
				}
				if (withQuarantine && r.nextInt(6) == 0) quarantined.add(slot(s));
			}
			for (int i = 0; i < 5; i++) removedTrackers.add("r" + i);
			if (withQuarantine) quarantined.add("r0");
			acts = new PlayerActions[players];
			for (int p = 0; p < players; p++) {
				PlayerActions a = new PlayerActions();
				List<Integer> visit = new ArrayList<>();
				for (int s = 0; s < trackers; s++) if (r.nextInt(3) != 0) visit.add(s);
				Collections.shuffle(visit, r);
				for (int s : visit) {
					if (r.nextInt(7) == 0) a.remove(removedTrackers.get(r.nextInt(removedTrackers.size())));
					a.handle(s, r.nextInt(4) == 0, r.nextInt(3) == 0);
				}
				acts[p] = a;
			}
		}

		static Object slot(int s) {
			return "t" + s;
		}

		/** Пакеты, которые тик трекера успел разослать (упавший — только начало). */
		List<String[]> sent(int s) {
			List<String[]> l = packets.get(s);
			return pooled[s] == 2 ? l.subList(0, failAfter[s]) : l;
		}

		boolean q(Object t) {
			return quarantined.contains(t);
		}
	}

	/** Журнал и позиции трекеров. */
	private static final class Log {
		final List<String> journal = new ArrayList<>();
		final List<Integer> positions = new ArrayList<>();
		int ticked, pairs, flips, removes;
	}

	/**
	 * Цикл VMP по игрокам, буквально: позиция игрока; «убрать» — снять; «обработать» — при первой встрече тик (его
	 * пакеты уходят сразу), затем {@code updatePlayer} и набор; после всех — позиции трекеров в порядке встречи.
	 * Трекеры в карантине не трогаются вовсе.
	 */
	private static Log vmp(World w) {
		Log log = new Log();
		boolean[] met = new boolean[w.trackers];
		List<Integer> order = new ArrayList<>();
		for (int p = 0; p < w.players; p++) {
			log.journal.add("pos " + p);
			PlayerActions a = w.acts[p];
			for (int i = 0; i < a.size(); i++) {
				int act = a.act(i);
				if (PlayerActions.isRemove(act)) {
					Object t = a.removed(act);
					if (w.q(t)) continue;
					log.journal.add("remove " + t + " " + p);
					log.removes++;
					continue;
				}
				int s = PlayerActions.slot(act);
				if (w.q(World.slot(s))) continue;
				log.pairs++;
				if (!met[s]) {
					met[s] = true;
					order.add(s);
					if (w.inRange[s]) {
						for (String[] pk : w.sent(s)) log.journal.add("send " + pk[0] + " " + pk[1]);
						log.ticked++;
					}
				}
				if (PlayerActions.isFlip(act)) {
					log.journal.add("update " + s + " " + p);
					log.flips++;
				}
				if (PlayerActions.isNew(act)) log.journal.add("add " + p + " " + s);
			}
		}
		log.positions.addAll(order);
		return log;
	}

	/** Подставные операции: всё наблюдаемое — в журнал; тик главным потоком рассылает сразу. */
	private static TrackerReplay.Ops ops(World w, Log log, SendBuffer buf, int[] midway) {
		return new TrackerReplay.Ops() {
			@Override
			public void playerPosition(int p) {
				log.journal.add("pos " + p);
			}

			@Override
			public void midway() {
				midway[0]++;
			}

			@Override
			public void remove(int p, Object tracker) {
				log.journal.add("remove " + tracker + " " + p);
			}

			@Override
			public boolean quarantined(Object tracker) {
				return w.q(tracker);
			}

			@Override
			public boolean quarantined(int s) {
				return w.q(World.slot(s));
			}

			@Override
			public boolean tickDue(int s) {
				return w.inRange[s];
			}

			@Override
			public void tryTick(int s) {
				assertEquals(0, w.pooled[s], "главный тикает только то, что пул не тикал");
				for (String[] pk : w.sent(s)) log.journal.add("send " + pk[0] + " " + pk[1]);
			}

			@Override
			public void updatePlayer(int s, int p) {
				log.journal.add("update " + s + " " + p);
			}

			@Override
			public void add(int p, int s) {
				log.journal.add("add " + p + " " + s);
			}

			@Override
			public void updatePosition(int s) {
				log.positions.add(s);
			}

			@Override
			public void flush(int s) {
				buf.flush(s, World.slot(s), (t, k, pk) -> log.journal.add("send " + t + " " + pk));
			}
		};
	}

	@Test
	void plainReplayIsVmpOrder() {
		for (long seed = 0; seed < 300; seed++) {
			World w = new World(seed, false, false);
			Log want = vmp(w);
			Log got = new Log();
			int[] midway = new int[1];
			TrackerReplay r = new TrackerReplay();
			int epoch = 3;
			r.plain(w.acts, w.players, new int[w.trackers], epoch, new int[w.trackers], ops(w, got, new SendBuffer(), midway));
			assertEquals(want.journal, got.journal, "сценарий " + seed);
			assertEquals(want.positions, got.positions, "сценарий " + seed);
			assertEquals(1, midway[0]);
			assertEquals(want.ticked, r.ticked);
			assertEquals(want.pairs, r.pairs);
			assertEquals(want.flips, r.flips);
			assertEquals(want.removes, r.removes);
		}
	}

	@Test
	void pooledReplayIsVmpOrder() {
		for (long seed = 0; seed < 300; seed++) check(seed, false);
	}

	@Test
	void pooledReplaySkipsQuarantine() {
		for (long seed = 0; seed < 300; seed++) check(seed, true);
	}

	private static void check(long seed, boolean quarantine) {
		World w = new World(seed, true, quarantine);
		Log want = vmp(w);
		// «пул»: тикнул трекеры с pooled != 0 и сложил их рассылки в буфер; updatePosition у целиком сделанных — там же
		SendBuffer buf = new SendBuffer();
		buf.ensure(w.trackers);
		List<Integer> poolPositions = new ArrayList<>();
		byte[] tickRange = new byte[w.trackers];
		for (int s = 0; s < w.trackers; s++) {
			// «тикал» — в зоне или дотикан вне зоны (vmpFarSync); «не тикал» — вне зоны или вне зоны без зрителей
			boolean far = (s & 1) == 1;
			tickRange[s] = w.inRange[s] ? (far ? TrackerReplay.RANGE_FAR_TICKED : TrackerReplay.RANGE_IN)
				: (far ? TrackerReplay.RANGE_FAR : TrackerReplay.RANGE_OUT);
			if (w.pooled[s] == 0) continue;
			if (w.inRange[s]) for (String[] pk : w.sent(s)) buf.add(s, World.slot(s), pk[0], SendBuffer.TRACKING, pk[1]);
			if (w.pooled[s] == 1) poolPositions.add(s);
		}
		Log got = new Log();
		int epoch = 9;
		int[] met = new int[w.trackers];
		met[0] = epoch - 1; // отметки прошлого тика не мешают
		TrackerReplay r = new TrackerReplay();
		r.pooled(w.acts, w.players, met, epoch, new int[w.trackers], w.pooled, tickRange, !w.quarantined.isEmpty(),
			ops(w, got, buf, new int[1]));
		String at = "сценарий " + seed + (quarantine ? " с карантином" : "");
		assertEquals(want.journal, got.journal, at);
		assertEquals(want.ticked, r.ticked, at);
		assertEquals(want.pairs, r.pairs, at);
		assertEquals(want.flips, r.flips, at);
		assertEquals(want.removes, r.removes, at);
		// updatePosition: главный — встреченным, кого пул не доделал, в порядке встречи; вместе с пулом — каждому
		// встреченному ровно раз (в настоящей фазе пул тикает только встреченных шагом 1)
		List<Integer> mainWant = new ArrayList<>();
		for (int s : want.positions) if (w.pooled[s] != 1) mainWant.add(s);
		assertEquals(mainWant, got.positions, at);
		Set<Integer> all = new HashSet<>(got.positions);
		for (int s : want.positions) if (w.pooled[s] == 1) assertTrue(poolPositions.contains(s) && all.add(s), at);
		assertEquals(new HashSet<>(want.positions), all, at);
		// неотправленное осталось только у трекеров в карантине или невстреченных — фаза их потом выбрасывает
		Set<Integer> metSet = new HashSet<>(want.positions);
		for (int s = 0; s < w.trackers; s++) {
			if (!buf.empty(s)) assertTrue(w.q(World.slot(s)) || !metSet.contains(s), at + ", трекер " + s);
		}
	}
}
