package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AreaMovedRefsTest {
	/** Блок: ссылка. За замком — x ≥ 100. */
	record Pos(int x) {
	}

	/** Вектор скорости: не ссылка, хоть и числа. */
	record Vec(double x, double z) {
	}

	/** Запись цели с блоком внутри (как цель медного голема). */
	record Target(Pos pos, String name) {
	}

	record Deep(Target target) {
	}

	record Deeper(Deep deep) {
	}

	private static final AreaMovedRefs REFS = new AreaMovedRefs(type -> {
		if (type == Pos.class || type == Mob.class) return AreaMovedRefs.Kind.REF;
		return type == Target.class || type == Deep.class || type == Deeper.class ? AreaMovedRefs.Kind.WALK : AreaMovedRefs.Kind.SKIP;
	});

	private static final AreaMovedRefs.Refs LOCK = ref -> !(ref instanceof Pos p) || p.x() < 100;

	static class Mob {
	}

	/** Цель «сидеть»: только ссылка на своего моба и числа. */
	static class Sit {
		final Mob mob = new Mob();
		double speed = 1.0;
		int timer = 5;
	}

	static class MoveToBlock {
		Pos blockPos = new Pos(0);
		double wantedX = 500, wantedZ = 500;
		Vec velocity = new Vec(900, 900);
	}

	static class Holder {
		Optional<Pos> crop = Optional.empty();
		List<Pos> farmland = new ArrayList<>();
		Set<Object> doors = Set.of();
		Map<Long, Pos> byKey = new HashMap<>();
		Pos[] jumps = new Pos[0];
		Object any;
		Target target;
		Deep deep;
		Deeper deeper;
		static Pos shared = new Pos(1000);
	}

	@Test
	void goalWithoutReferencesIsInLock() {
		// сидящий питомец: держать нечем, сколько бы чисел ни было в полях
		assertTrue(REFS.inLock(new Sit(), LOCK));
	}

	@Test
	void plainFieldInAndOut() {
		MoveToBlock g = new MoveToBlock();
		assertTrue(REFS.inLock(g, LOCK));
		g.blockPos = new Pos(150);
		assertFalse(REFS.inLock(g, LOCK));
		g.blockPos = null;
		assertTrue(REFS.inLock(g, LOCK));
	}

	@Test
	void containersAreOpened() {
		Holder h = new Holder();
		// статическое поле за замком не считается: это не состояние цели
		assertTrue(REFS.inLock(h, LOCK));
		h.crop = Optional.of(new Pos(120));
		assertFalse(REFS.inLock(h, LOCK));
		h.crop = Optional.of(new Pos(20));
		h.farmland.add(new Pos(10));
		assertTrue(REFS.inLock(h, LOCK));
		h.farmland.add(new Pos(130));
		assertFalse(REFS.inLock(h, LOCK));
		h.farmland.clear();
		h.doors = Set.of(new Pos(5), new Pos(300));
		assertFalse(REFS.inLock(h, LOCK));
		h.doors = Set.of();
		h.byKey.put(1L, new Pos(400));
		assertFalse(REFS.inLock(h, LOCK));
		h.byKey.clear();
		h.jumps = new Pos[] {new Pos(1), new Pos(101)};
		assertFalse(REFS.inLock(h, LOCK));
		h.jumps = new Pos[0];
		h.any = new Pos(99);
		assertTrue(REFS.inLock(h, LOCK));
		h.any = new Pos(100);
		assertFalse(REFS.inLock(h, LOCK));
	}

	@Test
	void recordsAreWalkedToDepthLimit() {
		Holder h = new Holder();
		h.target = new Target(new Pos(200), "сундук");
		assertFalse(REFS.inLock(h, LOCK));
		h.target = new Target(new Pos(20), "сундук");
		assertTrue(REFS.inLock(h, LOCK));
		// цель → запись → запись → блок: ещё смотрим
		h.deep = new Deep(new Target(new Pos(200), "глубоко"));
		assertFalse(REFS.inLock(h, LOCK));
		h.deep = null;
		// цель → три записи → блок: глубже MAX_DEPTH не смотрим
		h.deeper = new Deeper(new Deep(new Target(new Pos(200), "глубже")));
		assertTrue(REFS.inLock(h, LOCK));
		assertFalse(REFS.valueInLock(new Deep(new Target(new Pos(200), "")), LOCK));
	}

	@Test
	void valueOfMemory() {
		assertTrue(REFS.valueInLock(null, LOCK));
		assertTrue(REFS.valueInLock(new Pos(5), LOCK));
		assertFalse(REFS.valueInLock(new Pos(105), LOCK));
		assertFalse(REFS.valueInLock(List.of(new Pos(5), new Pos(105)), LOCK));
		assertTrue(REFS.valueInLock(new Vec(1e6, 1e6), LOCK));
	}

	@Test
	void selfReferenceIsDecidedByRefs() {
		// ссылка на сущность решается проверкой (своего моба она пропускает); здесь моб — «за замком»
		AreaMovedRefs.Refs noMobs = ref -> !(ref instanceof Mob) && LOCK.in(ref);
		assertFalse(REFS.inLock(new Sit(), noMobs));
		assertTrue(REFS.inLock(new Sit(), LOCK));
	}

	@Test
	void longCollectionsAreCut() {
		Holder h = new Holder();
		for (int i = 0; i < AreaMovedRefs.MAX_ELEMENTS; i++) h.farmland.add(new Pos(1));
		h.farmland.add(new Pos(500));
		assertTrue(REFS.inLock(h, LOCK));
	}
}
