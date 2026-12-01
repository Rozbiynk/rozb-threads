package pw.rozb.mc.threads.tracker;

import it.unimi.dsi.fastutil.objects.Reference2LongOpenHashMap;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;

/**
 * Прямое чтение таблицы {@link Reference2LongOpenHashMap} fastutil — карты VMP {@code tracker2ChunkPos}: массивы
 * ключей и значений (закрытые поля {@code key}, {@code value}; длина обоих — {@code n + 1}, ячейка {@code n} — ключ
 * {@code null}). Итератор fastutil обходит карту так: ключ {@code null}, если он есть, затем ячейки от {@code n - 1}
 * вниз до 0, пустые ({@code key[i] == null}) пропускаются (обход с удалением здесь не нужен). Значит, обход ячеек
 * таблицы по убыванию номера даёт те же записи в том же порядке, а номер ячейки записи не меняется, пока в карту не
 * добавляют и из неё не удаляют (замена значения у имеющегося ключа пишет {@code value[i]} — это и делает
 * {@code setValue} записи итератора у VMP). Поэтому работу «по записям карты» можно раздать пулу кусками ячеек, без
 * сбора записей на главном потоке, а порядок VMP восстановить по номерам ячеек (тест сверяет с итератором fastutil).
 *
 * <p>Поля читаются через отражение один раз; не вышло — {@link #problem()} не пустая, и фаза собирает записи
 * итератором, как раньше.
 */
final class RawTable {
	private static final MethodHandle KEY, VALUE;
	private static final String PROBLEM;

	static {
		MethodHandle k = null, v = null;
		String problem = "";
		try {
			Field fk = Reference2LongOpenHashMap.class.getDeclaredField("key");
			Field fv = Reference2LongOpenHashMap.class.getDeclaredField("value");
			fk.setAccessible(true);
			fv.setAccessible(true);
			MethodHandles.Lookup l = MethodHandles.lookup();
			k = l.unreflectGetter(fk).asType(MethodType.methodType(Object[].class, Reference2LongOpenHashMap.class));
			v = l.unreflectGetter(fv).asType(MethodType.methodType(long[].class, Reference2LongOpenHashMap.class));
		} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
			problem = e.toString();
			k = v = null;
		}
		KEY = k;
		VALUE = v;
		PROBLEM = problem;
	}

	private RawTable() {
	}

	/** Почему прямое чтение недоступно (пусто — доступно). */
	static String problem() {
		return PROBLEM;
	}

	/**
	 * Годится ли карта для прямого чтения: отражение удалось, класс — ровно fastutil (подкласс мог бы хранить записи
	 * иначе), ключа {@code null} нет (его ячейка — последняя, а итератор отдаёт её первой).
	 */
	static boolean usable(Reference2LongOpenHashMap<?> m) {
		return PROBLEM.isEmpty() && m.getClass() == Reference2LongOpenHashMap.class && !m.containsKey(null);
	}

	/** Массив ключей таблицы (длина {@code n + 1}). Действителен, пока в карту не добавляют и из неё не удаляют. */
	static Object[] keys(Reference2LongOpenHashMap<?> m) {
		try {
			return (Object[]) KEY.invokeExact(m);
		} catch (Throwable e) {
			throw new IllegalStateException("не прочитать таблицу fastutil", e);
		}
	}

	/** Массив значений таблицы, парный {@link #keys}. */
	static long[] values(Reference2LongOpenHashMap<?> m) {
		try {
			return (long[]) VALUE.invokeExact(m);
		} catch (Throwable e) {
			throw new IllegalStateException("не прочитать таблицу fastutil", e);
		}
	}
}
