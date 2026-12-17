package pw.rozb.mc.threads.area;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/**
 * Потокоизолированный перехват дропа смерти для совместимости с Collective (чистая Java).
 *
 * <p>В Collective ({@code CollectiveFabricEvents}) используется общая пара статических коллекций
 * {@code livingEntitiesDroppingLoot} и {@code capturedDeathDrops} с обычным {@code ArrayList}: при параллельной работе
 * нескольких потоков областей лут с умирающего моба в одной области и спавн {@code ItemEntity} в другой области
 * попадают в один и тот же {@code ArrayList} и бьют {@code WeakHashMap} / {@code ArrayDeque}. Поскольку
 * {@code dropAllDeathLoot} и его дочерние {@code spawnAtLocation}/{@code addEntity} всегда идут в одном потоке,
 * перевод захвата на {@link ThreadLocal} полностью изолирует потоки областей и заодно не смешивает дроп разных областей.
 */
public final class CollectiveDropCapture {
	/** Порог вложенности на одном потоке на случай, если чужой мод бросит исключение между HEAD и RETURN. */
	static final int MAX_NESTING = 64;

	private static final class Scope {
		final ArrayDeque<Object> stack = new ArrayDeque<>(4);
		final IdentityHashMap<Object, List<Object>> drops = new IdentityHashMap<>(4);
	}

	private static final ThreadLocal<Scope> SCOPE = ThreadLocal.withInitial(Scope::new);

	private CollectiveDropCapture() {
	}

	/** Начало {@code dropAllDeathLoot} в текущем потоке для {@code living}. */
	public static void start(Object living) {
		if (living == null) return;
		Scope s = SCOPE.get();
		if (s.stack.size() >= MAX_NESTING) {
			s.stack.clear();
			s.drops.clear();
		}
		s.stack.push(living);
		s.drops.put(living, new ArrayList<>());
	}

	/** Завершение {@code dropAllDeathLoot} в текущем потоке: возвращает перехваченные предметы или пустой список. */
	@SuppressWarnings("unchecked")
	public static <T> List<T> stop(Object living) {
		Scope s = SCOPE.get();
		List<Object> list = null;
		if (living != null) {
			s.stack.remove(living);
			list = s.drops.remove(living);
		}
		if (s.stack.isEmpty()) s.drops.clear();
		return list != null ? (List<T>) list : new ArrayList<>();
	}

	/** Регистрация {@code ItemEntity}, добавленного в мир во время активного захвата на этом потоке. */
	public static void recordItem(Object item) {
		if (item == null) return;
		Scope s = SCOPE.get();
		Object dropping = s.stack.peek();
		if (dropping == null) return;
		s.drops.computeIfAbsent(dropping, ignored -> new ArrayList<>()).add(item);
	}

	/** Сброс локального состояния потока (для тестов). */
	static void resetCurrentThreadForTest() {
		SCOPE.remove();
	}
}
