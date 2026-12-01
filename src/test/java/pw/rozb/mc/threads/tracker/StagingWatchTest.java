package pw.rozb.mc.threads.tracker;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StagingWatchTest {
	private final LinkedHashSet<String> staging = new LinkedHashSet<>();
	private final Set<String> area = new HashSet<>();
	private final StagingWatch<String> watch = new StagingWatch<>();
	private int scans;

	/** Staging, который считает обходы: учёт не должен обходить его, когда выпускает наш порт. */
	private Iterable<String> counted() {
		return () -> {
			scans++;
			return staging.iterator();
		};
	}

	private List<String> after() {
		List<String> out = new ArrayList<>();
		watch.afterPhase(counted(), Function.identity(), area::contains, out::add);
		return out;
	}

	/** Выпуск нашим портом: трекер уходит из staging в зону, порт называет его сам. */
	private void portRelease(String t) {
		staging.remove(t);
		area.add(t);
		watch.released(t);
	}

	/** Исходный путь VMP: снимок перед ним, выпуск без подсказки. */
	private void vmpRelease(String... ts) {
		watch.beforeOriginal(counted(), Function.identity());
		for (String t : ts) {
			staging.remove(t);
			area.add(t);
		}
	}

	@Test
	void portReleaseIsReportedWithoutScanningStaging() {
		staging.addAll(List.of("a", "b", "c"));
		assertEquals(List.of(), after());
		portRelease("a");
		assertEquals(List.of("a"), after());
		assertEquals(List.of(), after()); // выпущенный отдаётся один раз
		portRelease("b");
		portRelease("c");
		assertEquals(List.of("b", "c"), after());
		assertEquals(0, scans);
	}

	@Test
	void releasedButAlreadyGoneFromAreaIsSkipped() {
		staging.add("a");
		portRelease("a");
		area.remove("a"); // снят из мира в этой же фазе
		assertEquals(List.of(), after());
	}

	@Test
	void vmpReleaseIsFoundBySnapshots() {
		staging.addAll(List.of("a", "b", "c"));
		vmpRelease("a");
		assertEquals(List.of("a"), after());
		// следующий исходный путь берёт снимок после прошлой фазы: новый трекер между фазами и снятый из мира не мешают
		staging.add("d");
		staging.remove("b"); // снят из мира: в зоне его нет
		int before = scans;
		vmpRelease("c");
		assertEquals(List.of("c"), after());
		assertEquals(before + 1, scans); // один обход на тик, как раньше
		vmpRelease();
		assertEquals(List.of(), after());
	}

	@Test
	void switchingBetweenPortAndVmpLosesNothing() {
		staging.addAll(List.of("a", "b", "c", "d"));
		vmpRelease("a");
		assertEquals(List.of("a"), after());
		portRelease("b"); // параллельная фаза: снимок прошлого тика больше не годится
		assertEquals(List.of("b"), after());
		staging.add("e");
		vmpRelease("c"); // свежий снимок перед исходным путём
		assertEquals(List.of("c"), after());
		// ошибка посреди нашего выпуска: часть выпустил порт, остальное — VMP
		portRelease("d");
		vmpRelease("e");
		List<String> out = after();
		assertEquals(Set.of("d", "e"), new HashSet<>(out));
	}

	/** Сверка с прежним учётом (снимок staging после каждой фазы) на случайной истории. */
	@Test
	void sameAsSnapshotEveryTick() {
		Random rnd = new Random(7);
		Set<String> prev = new HashSet<>();
		int next = 0;
		for (int tick = 0; tick < 2000; tick++) {
			// между фазами: новые трекеры, изредка снятие из мира
			for (int i = rnd.nextInt(3); i > 0; i--) staging.add("t" + next++);
			if (rnd.nextInt(5) == 0 && !staging.isEmpty()) staging.remove(staging.getFirst());
			if (rnd.nextInt(7) == 0 && !area.isEmpty()) area.remove(area.iterator().next());
			// фаза: выпуск с головы staging нашим портом, VMP или обоими; выпускается только то, что пережило прошлую
			// фазу (у VMP трекер живёт в staging 200 тиков)
			final Set<String> old = prev;
			String[] ripe = staging.stream().filter(old::contains).limit(rnd.nextInt(3)).toArray(String[]::new);
			int mode = rnd.nextInt(3);
			if (mode == 0) {
				for (String t : ripe) portRelease(t);
			} else if (mode == 1) {
				vmpRelease(ripe);
			} else {
				if (ripe.length > 0) portRelease(ripe[0]);
				vmpRelease(ripe.length > 1 ? new String[] {ripe[1]} : new String[0]);
			}
			Set<String> want = new HashSet<>();
			for (String t : prev) if (!staging.contains(t) && area.contains(t)) want.add(t);
			Set<String> got = new HashSet<>(after());
			assertEquals(want, got, "тик " + tick);
			prev = new HashSet<>(staging);
		}
		assertTrue(next > 1000);
	}
}
