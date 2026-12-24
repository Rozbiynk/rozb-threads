package pw.rozb.mc.threads.area;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pw.rozb.mc.threads.tracker.TrackerGate;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * Чужой код в потоках областей : слушатель события Fabric API, который
 * зарегистрировал непомеченный мод, из потока области вызывается под общим замком обработчиков — по одному потоку за
 * раз. Слушатели помеченных модов ({@code markedMods} в конфиге), самого Fabric API (модули, вложенные в jar
 * {@code fabric-api}) и rozb-threads вызываются напрямую. Мод-владелец определяется по файлу класса слушателя: в чьём
 * jar он лежит; не нашёлся — под замком. С остальных потоков обёртка только передаёт вызов.
 *
 * <p>Вызовы под замком из потоков областей считаются по модам: число, время под замком и ожидание замка — строка
 * {@link #line} в {@code /threads} .
 */
public final class AreaHandlers {
	private static final Logger LOG = LoggerFactory.getLogger("rozb-threads");
	private static final Map<String, String> OWNER = new ConcurrentHashMap<>();
	private static final AtomicLong WRAPPED = new AtomicLong(), DIRECT = new AtomicLong();
	private static final LongAdder LOCKED_CALLS = new LongAdder();
	private static volatile List<String> marked;
	private static volatile java.util.Set<String> fabricApi;
	/** Счётчики вызовов под замком по модам: число, время под замком и ожидание, нс. */
	private static final Map<String, LongAdder[]> LOCKED = new ConcurrentHashMap<>();
	/** Сколько модов показывать в строке {@code /threads}. */
	static final int LINE_MODS = 5;

	private AreaHandlers() {
	}

	public static long wrapped() {
		return WRAPPED.get();
	}

	public static long direct() {
		return DIRECT.get();
	}

	public static long lockedCalls() {
		return LOCKED_CALLS.sum();
	}

	private static List<String> marked() {
		List<String> m = marked;
		if (m == null) {
			m = List.copyOf(pw.rozb.mc.threads.EarlyConfig.load(FabricLoader.getInstance().getConfigDir().resolve("rozb_threads").resolve("config.json"))
				.markedMods());
			marked = m;
		}
		return m;
	}

	/** Имя файла класса: у лямбды и скрытого класса — класс, в котором она написана. */
	static String classFile(String className) {
		int hidden = className.indexOf('/');
		if (hidden >= 0) className = className.substring(0, hidden);
		int lambda = className.indexOf("$$Lambda");
		if (lambda >= 0) className = className.substring(0, lambda);
		return className.replace('.', '/') + ".class";
	}

	/** Мод, в jar которого лежит класс; пустая строка — не нашли. */
	static String owner(Class<?> cls) {
		String file = classFile(cls.getName());
		return OWNER.computeIfAbsent(file, f -> {
			for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
				String id = mod.getMetadata().getId();
				if (id.equals("minecraft") || id.equals("java")) continue;
				for (Path root : mod.getRootPaths()) {
					if (Files.exists(root.resolve(f))) return id;
				}
			}
			return "";
		});
	}

	/**
	 * Модули Fabric API: моды, вложенные в jar {@code fabric-api}, и он сам. Раньше брались все id с {@code fabric-} в
	 * начале — под это попадали и чужие моды с таким именем.
	 */
	private static java.util.Set<String> fabricApi() {
		java.util.Set<String> f = fabricApi;
		if (f == null) {
			java.util.Set<String> s = new java.util.HashSet<>();
			s.add("fabric-api");
			for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
				if (mod.getContainingMod().map(c -> c.getMetadata().getId().equals("fabric-api")).orElse(false)) {
					s.add(mod.getMetadata().getId());
				}
			}
			fabricApi = f = java.util.Set.copyOf(s);
		}
		return f;
	}

	static boolean direct(String modId) {
		return direct(modId, fabricApi(), marked());
	}

	/** Звать слушателя мода напрямую: сам мод, загрузчик, Fabric API и помеченные. Пустой id (не нашли) — под замком. */
	static boolean direct(String modId, java.util.Set<String> fabricApi, List<String> marked) {
		return modId.equals("rozb_threads") || modId.equals("fabricloader") || modId.equals("fabric") || fabricApi.contains(modId)
			|| marked.contains(modId);
	}

	/**
	 * Проверка {@code markedMods} при старте: id, которых нет среди загруженных модов, — одна строка WARN (опечатка в
	 * id ничего не помечает молча).
	 */
	public static void checkMarked(List<String> markedMods) {
		List<String> unknown = unknownMarked(markedMods, FabricLoader.getInstance()::isModLoaded);
		if (!unknown.isEmpty()) {
			LOG.warn("Конфиг: в markedMods моды, которых нет на сервере: {} — для них отметка ничего не делает (id мода — "
				+ "поле id в его fabric.mod.json)", String.join(", ", unknown));
		}
	}

	static List<String> unknownMarked(List<String> markedMods, java.util.function.Predicate<String> loaded) {
		return markedMods.stream().filter(id -> !loaded.test(id)).toList();
	}

	/** Вызов под замком из потока области: {@code waitNanos} — ожидание замка, {@code heldNanos} — сам вызов. */
	static void count(String mod, long waitNanos, long heldNanos) {
		count(counters(mod), waitNanos, heldNanos);
	}

	private static LongAdder[] counters(String mod) {
		return LOCKED.computeIfAbsent(mod, m -> new LongAdder[] {
			new LongAdder(), new LongAdder(),
			new LongAdder()});
	}

	private static void count(LongAdder[] a, long waitNanos, long heldNanos) {
		a[0].increment();
		a[1].add(heldNanos);
		a[2].add(waitNanos);
	}

	/** Строка {@code /threads}: сколько слушателей обёрнуто и кто сколько держал общий замок с запуска. */
	public static String line() {
		Map<String, long[]> snap = new java.util.HashMap<>();
		LOCKED.forEach((m, a) -> {
			long calls = a[0].sum();
			if (calls > 0) snap.put(m, new long[] {calls, a[1].sum(), a[2].sum()});
		});
		return line(WRAPPED.get(), DIRECT.get(), snap);
	}

	/** {@code locked}: мод → {вызовов, нс под замком, нс ожидания}. Моды — по времени под замком, первые {@link #LINE_MODS}. */
	static String line(long wrapped, long direct, Map<String, long[]> locked) {
		StringBuilder b = new StringBuilder("Слушатели событий Fabric API: под общим замком ").append(wrapped)
			.append(", напрямую ").append(direct).append("; вызовы под замком из потоков областей с запуска: ");
		if (locked.isEmpty()) return b.append("не было").toString();
		List<Map.Entry<String, long[]>> l = new java.util.ArrayList<>(locked.entrySet());
		l.sort((x, y) -> {
			int c = Long.compare(y.getValue()[1], x.getValue()[1]);
			return c != 0 ? c : x.getKey().compareTo(y.getKey());
		});
		for (int i = 0; i < Math.min(LINE_MODS, l.size()); i++) {
			long[] v = l.get(i).getValue();
			if (i > 0) b.append(", ");
			b.append(l.get(i).getKey().isEmpty() ? "(мод не найден)" : l.get(i).getKey()).append(' ').append(v[0]).append(" / ")
				.append(ms(v[1])).append(" мс (ожидание ").append(ms(v[2])).append(" мс)");
		}
		if (l.size() > LINE_MODS) b.append(" и ещё ").append(l.size() - LINE_MODS);
		return b.toString();
	}

	private static String ms(long nanos) {
		return String.format(java.util.Locale.ROOT, "%.1f", nanos / 1e6);
	}

	/** Слушатель для регистрации в событии: сам слушатель или обёртка с общим замком. */
	public static Object wrap(Class<?> type, Object listener) {
		try {
			if (listener == null || !type.isInterface() || Proxy.isProxyClass(listener.getClass())) return listener;
			String mod = owner(listener.getClass());
			if (direct(mod)) {
				DIRECT.incrementAndGet();
				return listener;
			}
			Object proxy = Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, new Locked(listener, counters(mod)));
			WRAPPED.incrementAndGet();
			return proxy;
		} catch (Throwable t) {
			LOG.warn("Обёртка слушателя события {} не создана ({}): он будет вызываться из потоков областей без общего замка",
				type.getName(), t.toString());
			return listener;
		}
	}

	private record Locked(Object listener, LongAdder[] stats) implements InvocationHandler {
		@Override
		public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
			if (method.getDeclaringClass() == Object.class) {
				return switch (method.getName()) {
					case "equals" -> proxy == args[0];
					case "hashCode" -> System.identityHashCode(proxy);
					default -> "rozb-threads[" + listener + "]";
				};
			}
			if (!(Thread.currentThread() instanceof AreaPhase.Worker)) return call(method, args);
			LOCKED_CALLS.increment();
			long t0 = System.nanoTime();
			HandlersLock.GLOBAL.lock();
			long t1 = System.nanoTime();
			try {
				return call(method, args);
			} finally {
				HandlersLock.GLOBAL.unlock();
				count(stats, t1 - t0, System.nanoTime() - t1);
			}
		}

		private Object call(Method method, Object[] args) throws Throwable {
			try {
				if (!method.canAccess(listener)) method.setAccessible(true);
				return method.invoke(listener, args);
			} catch (InvocationTargetException e) {
				throw e.getCause();
			}
		}
	}
}
