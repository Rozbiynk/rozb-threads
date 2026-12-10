package pw.rozb.mc.threads;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * Несовместимые моды (раздача мода на чужие серверы): что из конфига не включается при каком моде. Сервер при этом не
 * падает — части с конфликтом остаются выключенными, причина идёт в лог одной строкой WARN и в {@code /threads}.
 * Чистая Java: загружен ли мод, говорит переданная проверка ({@code FabricLoader::isModLoaded}).
 *
 * <ul>
 * <li>Async ({@code async}) — этап 2 и фаза трекера не включаются: проверка «фаза под монитором Async»
 * убрана вместе с кодом под Async ; кэши этапа 0 с ним работали на живом до 2026-11-27.</li>
 * <li>Fabrolia ({@code fabrolia}) — мод того же рода: сам тикает сущности, спавн и трекер VMP по своим регионам.
 * Вместе не проверялись (с Async она даже не стартует, {@code } п. 9) — не включается ничего,
 * что лезет в тик: этапы 1 и 2, кэш {@code createState}, автосохранение со сроком.</li>
 * <li>Moonrise ({@code moonrise}) — переписывает чанковую систему; вставка этапа 2 в POI при нём не встаёт
 * ({@code } «Один поток, Async, Moonrise») — этап 2 не включается.</li>
 * <li>fabric-per-player-spawns ({@code perplayerspawns}) — на этапе 2 NPE в потоке области и снятый лимит на
 * область, с кэшем {@code createState} его счётчики удваиваются ({@code } §5).</li>
 * </ul>
 */
public final class ThreadsConflicts {
	public static final String ASYNC = "async", FABROLIA = "fabrolia", MOONRISE = "moonrise",
		PER_PLAYER_SPAWNS = "perplayerspawns", D2SAVE = "d2save", ROZB_PLAYERSAVE = "rozb_playersave";

	/** Конфиг, с которым мод работает, и что в нём выключено из-за модов (по строке на выключенное). */
	public record Result(ThreadsConfig config, List<String> notes) {
	}

	private static volatile List<String> notes = List.of();

	private ThreadsConflicts() {
	}

	/** Почему этап 2 (сущности и чанки по областям) не включается при таких модах; {@code null} — включается. */
	public static String entities(Predicate<String> loaded) {
		List<String> why = new ArrayList<>();
		if (loaded.test(ASYNC)) why.add("загружен мод Async ");
		if (loaded.test(FABROLIA)) why.add("загружен мод Fabrolia (он сам тикает сущности по своим регионам)");
		if (loaded.test(MOONRISE)) why.add("загружен Moonrise (переписывает чанковую систему, вставки этапа в POI не встают)");
		if (loaded.test(PER_PLAYER_SPAWNS)) why.add("загружен fabric-per-player-spawns (падение в потоке области, лимит мобов на "
			+ "область снимается)");
		return why.isEmpty() ? null : String.join("; ", why);
	}

	/**
	 * Конфиг без частей, которые конфликтуют с загруженными модами, кроме этапа 2: его решает {@link AreaAsyncGuard} при
	 * загрузке миксинов (причина — в {@code AreaGate}). Выключено только то, что включено в конфиге; на каждое — строка.
	 */
	public static Result apply(ThreadsConfig c, Predicate<String> loaded) {
		List<String> out = new ArrayList<>();
		boolean fabrolia = loaded.test(FABROLIA);
		boolean tracker = c.stages().tracker();
		if (tracker && fabrolia) {
			tracker = false;
			out.add("фаза трекера (stages.tracker) не включена: загружен Fabrolia, она ведёт трекер VMP своим проходом");
		} else if (tracker && loaded.test(ASYNC)) {
			tracker = false;
			out.add("фаза трекера (stages.tracker) не включена: загружен Async — с ним фаза больше не проверяется "
				+ "");
		}
		boolean cache = c.stages().cheap().createStateCache();
		if (cache && fabrolia) {
			cache = false;
			out.add("кэш createState (stages.cheap.createStateCache) не включён: загружен Fabrolia, спавн идёт в её потоках");
		} else if (cache && loaded.test(PER_PLAYER_SPAWNS)) {
			cache = false;
			out.add("кэш createState (stages.cheap.createStateCache) не включён: загружен fabric-per-player-spawns, его "
				+ "счётчики в состоянии спавна удвоились бы");
		}
		ThreadsConfig.Autosave autosave = c.autosave();
		if (fabrolia && (autosave.spread() || autosave.asyncFiles())) {
			boolean hadSpread = autosave.spread();
			autosave = new ThreadsConfig.Autosave(false, autosave.spreadSeconds(), autosave.spreadEntities(),
				autosave.spreadPlayers(), false);
			if (hadSpread) out.add("автосохранение со сроком (autosave.spread) не включено: загружен Fabrolia, она сама ограждает "
				+ "автосохранение от своих потоков");
			else out.add("фоновая запись файлов автосохранения (autosave.asyncFiles) не включена: загружен Fabrolia");
		} else if (autosave.asyncFiles() && loaded.test(D2SAVE)) {
			autosave = new ThreadsConfig.Autosave(autosave.spread(), autosave.spreadSeconds(), autosave.spreadEntities(),
				autosave.spreadPlayers(), false);
			out.add("фоновая запись файлов автосохранения (autosave.asyncFiles) не включена: загружен D2Save, "
				+ "записью игроков и level.dat в фоне занимается он");
		} else if (autosave.asyncFiles() && loaded.test(ROZB_PLAYERSAVE)) {
			autosave = new ThreadsConfig.Autosave(autosave.spread(), autosave.spreadSeconds(), autosave.spreadEntities(),
				autosave.spreadPlayers(), false);
			out.add("фоновая запись файлов автосохранения (autosave.asyncFiles) не включена: загружен rozb-playersave, "
				+ "фоновой записью playerdata занимается он");
		}
		if (out.isEmpty()) return new Result(c, List.of());
		ThreadsConfig.Stages st = c.stages();
		ThreadsConfig r = new ThreadsConfig(new ThreadsConfig.Stages(
			new ThreadsConfig.Cheap(cache, st.cheap().axiomPermCache(), st.cheap().invRestoreCache(),
				st.cheap().ledgerFastLog()),
			tracker, st.entities(), st.blocks()), c.areaSizeChunks(), c.poolThreads(), c.violationMode(),
			c.createStateCachePeriodTicks(), c.mainThreadEntities(), c.markedMods(), c.trackerMode(), c.trackerPool(),
			c.areaChunkCache(), c.fastLayouts(), c.spawnCapSkip(), c.globalMobCap(), c.areaOrderByTime(), c.fixes(), autosave,
			c.debugReport(), c.statsOnly());
		return new Result(r, List.copyOf(out));
	}

	/** Запомнить для {@code /threads}, что выключено при старте (этап 2 — отдельно, в {@code AreaGate}). */
	public static void remember(List<String> lines) {
		notes = List.copyOf(lines);
	}

	public static List<String> notes() {
		return notes;
	}
}
