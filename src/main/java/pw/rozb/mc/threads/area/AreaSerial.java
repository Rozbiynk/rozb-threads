package pw.rozb.mc.threads.area;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pw.rozb.mc.threads.ThreadsProps;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Режим фазы областей. Счётчики Carpet пишут в общие структуры без защиты прямо из тика. Пока они активны,
 * чанки идут по одной области, а сущности — в ванильном порядке на главном потоке. Отладочное свойство JVM
 * {@code -Drozb.threads.area.serial=true} оставляет обе фазы в пуле. Признаки опрашивает главный поток перед каждой фазой; причина
 * попадает в сводку {@code /threads}. Чистая Java: чужие классы читаются рефлексией по именам ({@link #member}).
 */
public final class AreaSerial {
	public enum Mode { PARALLEL, SERIAL_WORKER, MAIN_FIFO }

	public static final String PROPERTY = ThreadsProps.AREA_SERIAL;
	private static final Logger LOG = LoggerFactory.getLogger("rozb-threads");

	/** Признак активного счётчика: {@code name} — как назвать его в сводке. Зовётся главным потоком. */
	public interface Check {
		String name();

		boolean active();
	}

	/** Оповещение о смене режима «в один поток»: {@code (previousReason, newReason)} — любое может быть {@code null}. */
	@FunctionalInterface
	public interface Listener {
		void onChange(String previous, String current);
	}

	private static volatile List<Check> checks = List.of();
	private static volatile List<String> unread = List.of();
	private static volatile String reason;
	private static volatile Listener listener;

	private AreaSerial() {
	}

	/** Задать признаки (при запуске сервера); {@code missing} — что найти не удалось, для сводки. */
	public static void checks(List<Check> list, List<String> missing) {
		checks = List.copyOf(list);
		unread = List.copyOf(missing);
		reason = null;
	}

	/** Задать слушатель смены режима «в один поток» (или {@code null} для сброса). */
	public static void listener(Listener l) {
		listener = l;
	}

	/** Чанки и уже начатая фаза в точке безопасности в обоих последовательных режимах идут по одной области. */
	public static boolean now() {
		return poll() != Mode.PARALLEL;
	}

	/** Один опрос перед фазой. Счётчик требует исходного порядка сущностей и при включённой отладке. */
	public static Mode poll() {
		boolean debug = Boolean.getBoolean(PROPERTY);
		Mode mode = debug ? Mode.SERIAL_WORKER : Mode.PARALLEL;
		String why = debug ? "свойство JVM " + PROPERTY : null;
		List<Check> list = checks;
		for (int i = 0; i < list.size(); i++) {
			Check c = list.get(i);
			if (!c.active()) continue;
			mode = Mode.MAIN_FIFO;
			why = why == null ? c.name() : why + ", " + c.name();
		}
		if (!Objects.equals(why, reason)) {
			String prev = reason;
			if (mode == Mode.MAIN_FIFO) LOG.warn("Фаза областей идёт в один поток: {}. Сущности — на главном в порядке списка (MAIN_FIFO)", why);
			else if (why != null) LOG.warn("Фаза областей идёт в один поток: {}", why);
			else LOG.info("Фаза областей снова идёт пулом потоков (было в один поток: {})", reason);
			reason = why;
			Listener l = listener;
			if (l != null) {
				try {
					l.onChange(prev, why);
				} catch (RuntimeException e) {
					LOG.warn("Не удалось отправить оповещение о смене режима фазы областей: {}", e.toString());
				}
			}
		}
		return mode;
	}

	/** Причина режима «в один поток» по последнему опросу или {@code null}. */
	public static String reason() {
		return reason;
	}

	/** Признаки, которые не удалось найти в чужом моде (другая версия): фаза по ним в один поток не переходит. */
	public static List<String> unread() {
		return unread;
	}

	/**
	 * Признак по статическому члену чужого класса: поле {@code member} или, если поля нет, метод без параметров.
	 * Активен, если значение — {@code true}, ненулевое число, непустая карта или коллекция. Класс при поиске не
	 * инициализируется. Нет класса или члена — {@code null} (и запись в {@code missing}).
	 */
	public static Check member(ClassLoader loader, String className, String member, String name, List<String> missing) {
		try {
			Class<?> cls = Class.forName(className, false, loader);
			Field field = null;
			Method method = null;
			try {
				field = cls.getDeclaredField(member);
			} catch (NoSuchFieldException e) {
				method = cls.getDeclaredMethod(member);
			}
			int mod = field != null ? field.getModifiers() : method.getModifiers();
			if (!Modifier.isStatic(mod)) throw new NoSuchFieldException(member + " не статический");
			if (field != null) field.setAccessible(true);
			else method.setAccessible(true);
			Field f = field;
			Method m = method;
			return new Check() {
				private boolean failed;

				@Override
				public String name() {
					return name;
				}

				@Override
				public boolean active() {
					if (failed) return false;
					try {
						return truthy(f != null ? f.get(null) : m.invoke(null));
					} catch (Throwable e) {
						failed = true;
						LOG.warn("Признак «{}» ({}.{}) не читается, фаза областей по нему в один поток не перейдёт: {}", name,
							className, member, e.toString());
						return false;
					}
				}
			};
		} catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
			missing.add(name);
			LOG.warn("Признак «{}» не найден ({}.{}: {}) — другая версия мода? Фаза областей по нему в один поток не перейдёт",
				name, className, member, e.toString());
			return null;
		}
	}

	static boolean truthy(Object v) {
		if (v instanceof Boolean b) return b;
		if (v instanceof Number n) return n.longValue() != 0;
		if (v instanceof Map<?, ?> map) return !map.isEmpty();
		if (v instanceof Collection<?> c) return !c.isEmpty();
		return false;
	}

	/**
	 * Признаки по таблице строк {@code {класс, член, название}}; названия ненайденных — в {@code missing}.
	 */
	public static List<Check> members(ClassLoader loader, String[][] table, List<String> missing) {
		List<Check> out = new ArrayList<>();
		for (String[] row : table) {
			Check c = member(loader, row[0], row[1], row[2], missing);
			if (c != null) out.add(c);
		}
		return out;
	}
}
