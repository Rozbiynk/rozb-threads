package pw.rozb.mc.threads.area;

import org.spongepowered.asm.mixin.transformer.meta.MixinMerged;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Проверка при старте : отменённые миксины C2ME действительно не вошли в свои классы, а
 * свои обязательные — вошли (команды табло, {@link #TEAMS}; соседские обновления, {@link #NEIGHBORS}). Mixin помечает
 * каждый внесённый метод аннотацией {@link MixinMerged} с именем миксина — её и ищем. Не применилась отмена — этап 2.2
 * не включается: первый же спавн из потока области дал бы исключение; нет обработчиков команд — тоже: запись в команды
 * из потоков областей шла бы без защиты.
 *
 * <p>Миксины этапа необязательны ({@code "required": false}), и {@code require = 1} у инжектора ловит только инжектор,
 * который не нашёл точку врезки. Аксессор, у которого не нашлось поле, и миксин, у которого не нашлось поле
 * {@code @Shadow}, отваливаются целиком и молча (ошибка только в логе). Поэтому проверяются и аксессоры
 * ({@link Accessor}: интерфейс навешен на класс) — иначе приведение к нему в потоке области бросило бы
 * {@code ClassCastException} посреди фазы.
 */
public final class AreaStartupCheck {
	public static final String C2ME_CATCHER =
		"com.ishland.c2me.fixes.general.threading_issues.mixin.asynccatchers.MixinThreadedAnvilChunkStorage";
	public static final String C2ME_RANDOM =
		"com.ishland.c2me.fixes.worldgen.threading_issues.mixin.threading_detections.random_instances.MixinWorld";

	private AreaStartupCheck() {
	}

	/** Имена миксинов из списка, методы которых есть в классе. */
	static List<String> merged(Class<?> target, String... mixins) {
		List<String> found = new ArrayList<>();
		for (Method m : target.getDeclaredMethods()) {
			MixinMerged a = m.getAnnotation(MixinMerged.class);
			if (a == null) continue;
			for (String mixin : mixins) if (mixin.equals(a.mixin()) && !found.contains(mixin)) found.add(mixin);
		}
		return found;
	}

	/**
	 * Обработчики, вшитые в класс миксином {@code mixin}: исходные имена из {@code handlers}, которые нашлись в именах
	 * его методов (Mixin переименовывает обработчик в цели, но исходное имя оставляет в конце).
	 */
	static List<String> handlers(Class<?> target, String mixin, String... handlers) {
		List<String> found = new ArrayList<>();
		for (Method m : target.getDeclaredMethods()) {
			MixinMerged a = m.getAnnotation(MixinMerged.class);
			if (a == null || !mixin.equals(a.mixin())) continue;
			for (String h : handlers) if (m.getName().contains(h) && !found.contains(h)) found.add(h);
		}
		return found;
	}

	/**
	 * Команды табло из потока области — на барьер ({@code AreaTeamsMixin}). Без его обработчиков превращение моба в фазе
	 * писало бы в обычные карту и множество команд из нескольких потоков сразу.
	 */
	public static final String TEAMS = "pw.rozb.mc.threads.mixin.area.AreaTeamsMixin";
	static final String[] TEAMS_HANDLERS = {"rozbThreads$addLater", "rozbThreads$removeLater"};

	/**
	 * Соседские обновления на поток ({@code AreaNeighborUpdaterMixin}, с полями {@code @Shadow}). Без него цепочки двух
	 * областей шли бы через один стек мира, а проверка края замка не стояла бы вовсе.
	 */
	public static final String NEIGHBORS = "pw.rozb.mc.threads.mixin.area.AreaNeighborUpdaterMixin";
	static final String[] NEIGHBORS_HANDLERS = {"rozbThreads$perThread"};

	/**
	 * Ускорения попытки спавна ({@code AreaSpawnMixin}, {@code require = 0}). Точки вызова сверяет
	 * {@code ThreadsMixinPlugin}; здесь — что миксин вообще вшит: отвалиться целиком он может и молча (ошибка применения
	 * при необязательном конфиге миксинов только в логе). Этап это не останавливает — без вставок спавн идёт ванильным
	 * путём, — только отметка ({@link #speedups}).
	 */
	public static final String SPAWN = "pw.rozb.mc.threads.mixin.area.AreaSpawnMixin";
	static final String[] SPAWN_HANDLERS = {"rozbThreads$nearestByGrid", "rozbThreads$rememberMobs", "rozbThreads$recallMobs"};

	/** Обработчики ускорений спавна, которых нет в {@code NaturalSpawner}; пусто — миксин вшит. */
	public static List<String> speedups(Class<?> naturalSpawner) {
		List<String> missing = new ArrayList<>(List.of(SPAWN_HANDLERS));
		missing.removeAll(handlers(naturalSpawner, SPAWN, SPAWN_HANDLERS));
		return missing;
	}

	/**
	 * Интерфейс, который миксин навешивает на класс {@code target} (полное имя, {@code $} у вложенных): аксессор или
	 * интерфейс состояния. Аксессоры только со статическими методами ({@code @Invoker} конструктора или статического
	 * метода) не проверяются: код не приводит к ним объекты, а неприменённый бросит {@code AssertionError} при первом
	 * вызове.
	 */
	public record Accessor(String target, Class<?> iface) {
	}

	/** Аксессоры, не навешенные на свои классы (или класса нет). */
	static List<String> missing(List<Accessor> accessors) {
		List<String> out = new ArrayList<>();
		for (Accessor a : accessors) {
			Class<?> target;
			try {
				target = Class.forName(a.target(), false, a.iface().getClassLoader());
			} catch (ClassNotFoundException | LinkageError e) {
				out.add(a.iface().getSimpleName() + " (нет класса " + a.target() + ")");
				continue;
			}
			if (!a.iface().isAssignableFrom(target)) out.add(a.iface().getSimpleName() + " → " + target.getSimpleName());
		}
		return out;
	}

	/** Что мешает этапу; пусто — можно включать. */
	public static List<String> problems(Class<?> chunkMap, Class<?> level, Class<?> scoreboard) {
		return problems(chunkMap, level, scoreboard, null, List.of());
	}

	/**
	 * То же с соседскими обновлениями ({@code neighborUpdater} — {@code CollectingNeighborUpdater}; {@code null} — не
	 * проверять) и аксессорами.
	 */
	public static List<String> problems(Class<?> chunkMap, Class<?> level, Class<?> scoreboard, Class<?> neighborUpdater,
		List<Accessor> accessors) {
		List<String> out = new ArrayList<>();
		try {
			if (!merged(chunkMap, C2ME_CATCHER).isEmpty()) out.add("миксин C2ME asynccatchers.MixinThreadedAnvilChunkStorage не отменён");
			if (!merged(level, C2ME_RANDOM).isEmpty()) out.add("миксин C2ME random_instances.MixinWorld не отменён");
		} catch (Throwable t) {
			out.add("не удалось проверить отмену миксинов C2ME: " + t);
		}
		try {
			List<String> teams = handlers(scoreboard, TEAMS, TEAMS_HANDLERS);
			if (teams.size() != TEAMS_HANDLERS.length) {
				List<String> missing = new ArrayList<>(List.of(TEAMS_HANDLERS));
				missing.removeAll(teams);
				out.add("в ServerScoreboard не вшиты обработчики AreaTeamsMixin " + String.join(", ", missing));
			}
		} catch (Throwable t) {
			out.add("не удалось проверить миксин команд табло: " + t);
		}
		if (neighborUpdater != null) {
			try {
				if (handlers(neighborUpdater, NEIGHBORS, NEIGHBORS_HANDLERS).size() != NEIGHBORS_HANDLERS.length) {
					out.add("в CollectingNeighborUpdater не вшит AreaNeighborUpdaterMixin (соседские обновления на поток)");
				}
			} catch (Throwable t) {
				out.add("не удалось проверить миксин соседских обновлений: " + t);
			}
		}
		try {
			List<String> lost = missing(accessors);
			if (!lost.isEmpty()) out.add("не применены аксессоры этапа: " + String.join(", ", lost));
		} catch (Throwable t) {
			out.add("не удалось проверить аксессоры этапа: " + t);
		}
		return out;
	}
}
