package pw.rozb.mc.threads.area;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Map;
import java.util.Optional;

/**
 * Обход полей объекта (цели, поведения, вложенной записи) в поисках ссылок на место: блок, путь, сущность — для
 * перенесённой сущности ({@link AreaMoved}). Какие типы — ссылки, решает {@link Types} (игровые классы — в
 * {@link AreaMovedEntities}), лежит ли ссылка в замке — {@link Refs}. Поля класса отбираются один раз на класс по
 * объявленному типу: ссылка, запись для обхода или «открытый» тип ({@code Object}, {@code Optional}, коллекция,
 * словарь, массив объектов), у которого смотрится значение. Числа и векторы не ссылки: в ванили {@code Vec3} в полях
 * целей — скорость или направление, тройки {@code double} — цель для навигации, которую ваниль тратит в том же
 * {@code start} (разбор — , «Перенесённая сущность»). Статические и синтетические поля (ссылка
 * внутреннего класса на моба) пропускаются. Чистая Java; зовётся главным потоком при раскладке и только для
 * перенесённых сущностей.
 */
public final class AreaMovedRefs {
	/** Что такое тип для обхода. */
	public enum Kind {
		/** Ссылка на место: её проверяет {@link Refs}. */
		REF,
		/** Запись или класс, чьи поля обходятся (с ограничением вложенности). */
		WALK,
		/** Не ссылка и не содержит ссылок. */
		SKIP
	}

	public interface Types {
		Kind kind(Class<?> type);
	}

	public interface Refs {
		/** Ссылка {@code ref} (тип которой {@link Kind#REF}) лежит в замке или не считается. */
		boolean in(Object ref);
	}

	/** Вложенность записей: цель → запись → её поля. Глубже ванильные цели ссылок не прячут. */
	static final int MAX_DEPTH = 2;
	/** Сколько элементов коллекции смотреть: дальше — считать в замке (списки целей и поведений короче). */
	static final int MAX_ELEMENTS = 256;

	private static final Field[] NONE = new Field[0];

	private final Types types;
	private final ClassValue<Field[]> fields = new ClassValue<>() {
		@Override
		protected Field[] computeValue(Class<?> type) {
			return select(type);
		}
	};

	public AreaMovedRefs(Types types) {
		this.types = types;
	}

	/**
	 * Все ссылки в полях {@code owner} (и вложенных записей) в замке. Поле, которое не прочесть (модуль закрыт), —
	 * не в замке: такой объект держит сущность, как чужой.
	 */
	public boolean inLock(Object owner, Refs refs) {
		return walk(owner, refs, 0);
	}

	/** Значение памяти или поля само по себе: ссылка, контейнер ссылок или запись. */
	public boolean valueInLock(Object value, Refs refs) {
		return value(value, refs, 0);
	}

	private boolean walk(Object o, Refs refs, int depth) {
		Field[] fs = fields.get(o.getClass());
		if (fs == null) return false;
		for (Field f : fs) {
			Object v;
			try {
				v = f.get(o);
			} catch (IllegalAccessException ex) {
				return false;
			}
			if (!value(v, refs, depth)) return false;
		}
		return true;
	}

	private boolean value(Object v, Refs refs, int depth) {
		if (v == null) return true;
		if (v instanceof Optional<?> opt) return value(opt.orElse(null), refs, depth);
		if (v instanceof Iterable<?> it) {
			int n = 0;
			for (Object x : it) {
				if (++n > MAX_ELEMENTS) break;
				if (!value(x, refs, depth)) return false;
			}
			return true;
		}
		if (v instanceof Map<?, ?> m) {
			int n = 0;
			for (Object x : m.values()) {
				if (++n > MAX_ELEMENTS) break;
				if (!value(x, refs, depth)) return false;
			}
			return true;
		}
		if (v instanceof Object[] a) {
			for (int i = 0, n = Math.min(a.length, MAX_ELEMENTS); i < n; i++) if (!value(a[i], refs, depth)) return false;
			return true;
		}
		return switch (types.kind(v.getClass())) {
			case REF -> refs.in(v);
			case WALK -> depth >= MAX_DEPTH || walk(v, refs, depth + 1);
			case SKIP -> true;
		};
	}

	/** Поля класса и его предков, которые могут держать ссылку; {@code null} — поля не прочесть. */
	private Field[] select(Class<?> type) {
		ArrayList<Field> out = new ArrayList<>();
		for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
			for (Field f : c.getDeclaredFields()) {
				int mod = f.getModifiers();
				if (Modifier.isStatic(mod) || f.isSynthetic()) continue;
				Class<?> t = f.getType();
				if (t.isPrimitive() || !(open(t) || types.kind(t) != Kind.SKIP)) continue;
				try {
					f.setAccessible(true);
				} catch (RuntimeException ex) {
					return null;
				}
				out.add(f);
			}
		}
		return out.isEmpty() ? NONE : out.toArray(NONE);
	}

	/** Объявленный тип, у которого надо смотреть значение: что в нём лежит, видно только по нему. */
	private static boolean open(Class<?> t) {
		return t == Object.class || t == Optional.class || Iterable.class.isAssignableFrom(t) || Map.class.isAssignableFrom(t)
			|| (t.isArray() && !t.getComponentType().isPrimitive());
	}
}
