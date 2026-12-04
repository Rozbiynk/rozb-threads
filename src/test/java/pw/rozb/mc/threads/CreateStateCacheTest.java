package pw.rozb.mc.threads;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import pw.rozb.mc.threads.CreateStateCache.Decision;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CreateStateCacheTest {
	/** Прогнать тики подряд (сервер и игровое время идут вместе), вернуть решения; пересчёт кладёт номер тика. */
	private static List<Decision> run(CreateStateCache<Long> c, long fromTick, int ticks) {
		List<Decision> out = new ArrayList<>();
		for (long t = fromTick; t < fromTick + ticks; t++) out.add(step(c, t, 1000 + t));
		return out;
	}

	private static Decision step(CreateStateCache<Long> c, long serverTick, long gameTime) {
		Decision d = c.decide(serverTick, gameTime);
		if (d.recompute()) c.put(serverTick);
		return d;
	}

	@Test
	void periodOneRecomputesEveryTickLikeVanilla() {
		CreateStateCache<Long> c = new CreateStateCache<>(1);
		List<Decision> d = run(c, 10, 6);
		assertEquals(Decision.FIRST, d.get(0));
		for (int i = 1; i < d.size(); i++) assertEquals(Decision.PERIOD, d.get(i), "тик " + i);
		assertEquals(15L, c.state());
	}

	@Test
	void periodTwoAlternates() {
		CreateStateCache<Long> c = new CreateStateCache<>(2);
		assertEquals(List.of(Decision.FIRST, Decision.REUSE, Decision.PERIOD, Decision.REUSE, Decision.PERIOD,
			Decision.REUSE), run(c, 0, 6));
	}

	@Test
	void periodFourReusesThreeTimes() {
		CreateStateCache<Long> c = new CreateStateCache<>(4);
		List<Decision> d = run(c, 100, 9);
		assertEquals(List.of(Decision.FIRST, Decision.REUSE, Decision.REUSE, Decision.REUSE, Decision.PERIOD,
			Decision.REUSE, Decision.REUSE, Decision.REUSE, Decision.PERIOD), d);
	}

	@Test
	void reuseReturnsStateOfLastRecompute() {
		CreateStateCache<Long> c = new CreateStateCache<>(3);
		step(c, 5, 50);
		assertEquals(Decision.REUSE, c.decide(6, 51));
		assertSame(5L, c.state());
		assertEquals(Decision.REUSE, c.decide(7, 52));
		assertEquals(5L, c.state());
		assertEquals(Decision.PERIOD, step(c, 8, 53));
		assertEquals(8L, c.state());
	}

	@Test
	void firstTickAlwaysRecomputes() {
		CreateStateCache<Long> c = new CreateStateCache<>(200);
		assertEquals(Decision.FIRST, c.decide(0, 0));
		assertNull(c.state());
	}

	@Test
	void failedRecomputeIsRetriedNextTick() {
		CreateStateCache<Long> c = new CreateStateCache<>(4);
		step(c, 1, 1);
		assertEquals(Decision.REUSE, c.decide(2, 2));
		assertEquals(Decision.GAP, c.decide(5, 5)); // пересчёт «упал»: put не вызван
		assertEquals(Decision.FIRST, c.decide(6, 6));
	}

	@Test
	void serverTickGapRecomputes() {
		// /tick freeze: tickChunks не зовётся, тики сервера идут — после разморозки пересчёт
		CreateStateCache<Long> c = new CreateStateCache<>(4);
		step(c, 10, 500);
		assertEquals(Decision.GAP, step(c, 40, 501));
		assertEquals(Decision.REUSE, step(c, 41, 502));
	}

	@Test
	void stepWhileFrozenRecomputesEachStep() {
		// /tick step: по одному тику мира между тиками заморозки — каждый шаг как в ваниле
		CreateStateCache<Long> c = new CreateStateCache<>(2);
		long game = 700;
		for (long server = 0; server < 100; server += 7) {
			Decision d = step(c, server, game++);
			assertTrue(d.recompute(), "шаг на тике " + server);
		}
	}

	@Test
	void gameTimeJumpRecomputes() {
		CreateStateCache<Long> c = new CreateStateCache<>(4);
		step(c, 1, 100);
		assertEquals(Decision.GAP, step(c, 2, 105));
		assertEquals(Decision.GAP, step(c, 3, 105)); // время стоит
		assertEquals(Decision.REUSE, step(c, 4, 106));
	}

	@Test
	void sprintKeepsPeriod() {
		// /tick sprint: тики сервера подряд, игровое время тоже — обычный период
		CreateStateCache<Long> c = new CreateStateCache<>(2);
		List<Decision> d = run(c, 0, 1000);
		assertEquals(500, d.stream().filter(Decision::recompute).count());
	}

	@Test
	void separateWorldsDoNotShareState() {
		CreateStateCache<Long> overworld = new CreateStateCache<>(2);
		CreateStateCache<Long> nether = new CreateStateCache<>(2);
		step(overworld, 1, 1);
		assertEquals(Decision.FIRST, nether.decide(1, 1));
		nether.put(-1L);
		assertEquals(Decision.REUSE, overworld.decide(2, 2));
		assertEquals(1L, overworld.state());
		assertEquals(Decision.REUSE, nether.decide(2, 2));
		assertEquals(-1L, nether.state());
	}

	@Test
	void badPeriodRejected() {
		assertThrows(IllegalArgumentException.class, () -> new CreateStateCache<>(0));
	}

	@Test
	void statsCountDecisions() {
		CreateStateStats s = new CreateStateStats();
		s.configure(true, 2);
		assertTrue(s.enabled());
		s.count(Decision.FIRST);
		s.count(Decision.REUSE);
		s.count(Decision.PERIOD);
		s.count(Decision.GAP);
		CreateStateStats.Snapshot snap = s.snapshot();
		assertEquals(3, snap.recomputes());
		assertEquals(1, snap.reuses());
		assertEquals(2, snap.unscheduled());
		s.mark(CreateStateStats.Mark.NOT_APPLIED);
		assertFalse(s.enabled());
		assertTrue(s.configuredOn());
	}

	@Test
	void pluginFindsCreateStateCall() {
		ClassNode cls = new ClassNode();
		MethodNode tick = new MethodNode(Opcodes.ACC_PRIVATE, ThreadsMixinPlugin.TICK_CHUNKS,
			ThreadsMixinPlugin.TICK_CHUNKS_DESC, null, null);
		tick.instructions.add(new InsnNode(Opcodes.RETURN));
		cls.methods.add(tick);
		assertFalse(callsCreateState(cls, ThreadsMixinPlugin.TICK_CHUNKS_DESC));
		// createState с другой сигнатурой (другая версия игры) — обёртка на него не встанет
		MethodInsnNode wrong = new MethodInsnNode(Opcodes.INVOKESTATIC, ThreadsMixinPlugin.NATURAL_SPAWNER,
			ThreadsMixinPlugin.CREATE_STATE, "()V", false);
		tick.instructions.insert(wrong);
		assertFalse(callsCreateState(cls, ThreadsMixinPlugin.TICK_CHUNKS_DESC));
		String call = ThreadsMixinPlugin.CREATE_STATE_CALL;
		tick.instructions.insert(new MethodInsnNode(Opcodes.INVOKESTATIC, ThreadsMixinPlugin.NATURAL_SPAWNER,
			ThreadsMixinPlugin.CREATE_STATE, call.substring(call.indexOf('(')), false));
		assertTrue(callsCreateState(cls, ThreadsMixinPlugin.TICK_CHUNKS_DESC));
		// вызов в другом методе с тем же именем не считается
		assertFalse(callsCreateState(cls, "()V"));
	}

	private static boolean callsCreateState(ClassNode cls, String desc) {
		return ThreadsMixinPlugin.calls(cls, ThreadsMixinPlugin.TICK_CHUNKS, desc, ThreadsMixinPlugin.CREATE_STATE_CALL);
	}

	@Test
	void seenMarksAppliedOnce() {
		CreateStateStats s = new CreateStateStats();
		assertEquals(CreateStateStats.Mark.PENDING, s.mark());
		assertTrue(s.seen());
		assertFalse(s.seen());
		assertEquals(CreateStateStats.Mark.APPLIED, s.mark());
		s.mark(CreateStateStats.Mark.NOT_APPLIED);
		assertTrue(s.seen());
	}
}
