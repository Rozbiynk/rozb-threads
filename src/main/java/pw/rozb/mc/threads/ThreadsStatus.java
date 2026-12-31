package pw.rozb.mc.threads;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import pw.rozb.mc.threads.tracker.TrackerStats;
import pw.rozb.mc.threads.vmpfix.VmpFixes;

import java.util.List;
import java.util.Map;

/**
 * Неизменяемый снимок состояния мода. Мод публикует его атомарно ({@link ThreadsState}), читать можно из любого
 * потока, главный поток сервера не нужен. Чистая Java, без классов Minecraft.
 */
public record ThreadsStatus(
	String version,
	ThreadsConfig.Stages stages,
	int areaSizeChunks,
	int poolThreads,
	ThreadsConfig.ViolationMode violationMode,
	int createStateCachePeriodTicks,
	int configWarnings,
	Map<String, PhaseTimer.Stats> phases,
	long violations,
	List<String> recentViolations,
	CreateStateStats.Snapshot createState,
	AxiomPermStats.Snapshot axiomPerm,
	ThreadsConfig.TrackerMode trackerMode,
	TrackerStats.Snapshot tracker,
	long updatedAtMillis,
	ThreadsConfig.Fixes fixes,
	VmpFixes.Snapshot fixStats
) {
	private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

	public ThreadsStatus {
		phases = Map.copyOf(phases);
		recentViolations = List.copyOf(recentViolations);
		if (createState == null) createState = CreateStateStats.Snapshot.NONE;
		if (axiomPerm == null) axiomPerm = AxiomPermStats.Snapshot.NONE;
		if (trackerMode == null) trackerMode = ThreadsConfig.TrackerMode.COMPUTE;
		if (tracker == null) tracker = TrackerStats.Snapshot.NONE;
		if (fixes == null) fixes = ThreadsConfig.Fixes.NONE;
		if (fixStats == null) fixStats = VmpFixes.Snapshot.NONE;
	}

	/** Первый снимок после чтения конфига: фаз и нарушений ещё нет. */
	public static ThreadsStatus initial(String version, ThreadsConfig c, int configWarnings, long nowMillis) {
		return new ThreadsStatus(version, c.stages(), c.areaSizeChunks(), c.effectivePoolThreads(), c.violationMode(),
			c.createStateCachePeriodTicks(), configWarnings, Map.of(), 0, List.of(), CreateStateStats.Snapshot.NONE,
			AxiomPermStats.Snapshot.NONE, c.trackerMode(), TrackerStats.Snapshot.NONE, nowMillis, c.fixes(), VmpFixes.Snapshot.NONE);
	}

	/** Тот же снимок с обновлёнными живыми данными; учёт кэшей createState и прав Axiom — прежний. */
	public ThreadsStatus withLive(Map<String, PhaseTimer.Stats> phases, long violations, List<String> recent, long nowMillis) {
		return withLive(phases, violations, recent, createState, axiomPerm, nowMillis);
	}

	/** Тот же снимок с обновлёнными живыми данными, включая учёт кэшей createState и прав Axiom; учёт трекера — прежний. */
	public ThreadsStatus withLive(Map<String, PhaseTimer.Stats> phases, long violations, List<String> recent,
			CreateStateStats.Snapshot cache, AxiomPermStats.Snapshot axiom, long nowMillis) {
		return withLive(phases, violations, recent, cache, axiom, tracker, nowMillis);
	}

	/** Тот же снимок с обновлёнными живыми данными, включая учёт кэшей и фазы трекера; учёт исправлений VMP — прежний. */
	public ThreadsStatus withLive(Map<String, PhaseTimer.Stats> phases, long violations, List<String> recent,
			CreateStateStats.Snapshot cache, AxiomPermStats.Snapshot axiom, TrackerStats.Snapshot trackerNow, long nowMillis) {
		return withLive(phases, violations, recent, cache, axiom, trackerNow, fixStats, nowMillis);
	}

	/** Тот же снимок с обновлёнными живыми данными, включая учёт кэшей, фазы трекера и исправлений VMP. */
	public ThreadsStatus withLive(Map<String, PhaseTimer.Stats> phases, long violations, List<String> recent,
			CreateStateStats.Snapshot cache, AxiomPermStats.Snapshot axiom, TrackerStats.Snapshot trackerNow,
			VmpFixes.Snapshot fixesNow, long nowMillis) {
		return new ThreadsStatus(version, stages, areaSizeChunks, poolThreads, violationMode,
			createStateCachePeriodTicks, configWarnings, phases, violations, recent, cache, axiom, trackerMode, trackerNow,
			nowMillis, fixes, fixesNow);
	}

	public JsonObject toJson() {
		JsonObject cheap = new JsonObject();
		cheap.addProperty("createStateCache", stages.cheap().createStateCache());
		cheap.addProperty("axiomPermCache", stages.cheap().axiomPermCache());
		cheap.addProperty("invRestoreCache", stages.cheap().invRestoreCache());
		cheap.addProperty("ledgerFastLog", stages.cheap().ledgerFastLog());
		JsonObject st = new JsonObject();
		st.add("cheap", cheap);
		st.addProperty("tracker", stages.tracker());
		st.addProperty("entities", stages.entities());
		st.addProperty("blocks", stages.blocks());

		JsonObject params = new JsonObject();
		params.addProperty("areaSizeChunks", areaSizeChunks);
		params.addProperty("poolThreads", poolThreads);
		params.addProperty("violationMode", violationMode.id());
		params.addProperty("createStateCachePeriodTicks", createStateCachePeriodTicks);
		params.addProperty("trackerMode", trackerMode.id());

		JsonObject ph = new JsonObject();
		// порядок по имени — как в TreeMap у PhaseTimer, но снимок мог прийти и из обычной Map: сортируем сами
		phases.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(e -> {
			JsonObject p = new JsonObject();
			p.addProperty("count", e.getValue().count());
			p.addProperty("avgMs", round3(e.getValue().avgMs()));
			p.addProperty("maxMs", round3(e.getValue().maxMs()));
			ph.add(e.getKey(), p);
		});

		JsonArray recent = new JsonArray();
		for (String s : recentViolations) recent.add(s);
		JsonObject v = new JsonObject();
		v.addProperty("count", violations);
		v.add("recent", recent);

		JsonObject cs = new JsonObject();
		cs.addProperty("mixin", createState.mark().id());
		cs.addProperty("recomputes", createState.recomputes());
		cs.addProperty("reuses", createState.reuses());
		cs.addProperty("unscheduled", createState.unscheduled());

		JsonObject ax = new JsonObject();
		ax.addProperty("mixin", axiomPerm.mark().id());
		ax.addProperty("ttlMs", AxiomPermStats.TTL_MILLIS);
		ax.addProperty("luckPerms", axiomPerm.luckPerms());
		ax.addProperty("checks", axiomPerm.checks());
		ax.addProperty("hits", axiomPerm.hits());
		ax.addProperty("playerResets", axiomPerm.playerResets());
		ax.addProperty("allResets", axiomPerm.allResets());
		ax.addProperty("discarded", axiomPerm.discarded());
		ax.addProperty("verified", axiomPerm.verified());
		ax.addProperty("mismatches", axiomPerm.mismatches());
		ax.addProperty("mismatchMaxAgeMs", axiomPerm.mismatchMaxAgeMs());

		JsonObject tr = new JsonObject();
		tr.addProperty("state", tracker.state().id());
		tr.addProperty("stateRu", tracker.state().ru());
		tr.addProperty("reason", tracker.reason());
		tr.addProperty("mode", tracker.mode().id());
		tr.addProperty("pool", tracker.pool());
		tr.addProperty("trackerPool", tracker.trackerPool());
		tr.addProperty("poolTick", tracker.poolTick());
		tr.addProperty("poolStep0", tracker.poolStep0());
		tr.addProperty("entityMapType", tracker.entityMapType());
		tr.addProperty("seenByType", tracker.seenByType());
		tr.addProperty("ticks", tracker.ticks());
		tr.addProperty("parallelTicks", tracker.parallelTicks());
		tr.addProperty("smallTicks", tracker.smallTicks());
		JsonObject per = new JsonObject();
		per.addProperty("players", round3(tracker.perTick(tracker.players())));
		per.addProperty("pairs", round3(tracker.perTick(tracker.pairs())));
		per.addProperty("ticked", round3(tracker.perTick(tracker.ticked())));
		per.addProperty("flips", round3(tracker.perTick(tracker.flips())));
		per.addProperty("removes", round3(tracker.perTick(tracker.removes())));
		per.addProperty("staged", round3(tracker.perTick(tracker.staged())));
		per.addProperty("busyThreads", round3(tracker.avgBusy()));
		tr.add("perTick", per);
		JsonObject last = new JsonObject();
		last.addProperty("players", tracker.lastPlayers());
		last.addProperty("pairs", tracker.lastPairs());
		last.addProperty("ticked", tracker.lastTicked());
		last.addProperty("flips", tracker.lastFlips());
		last.addProperty("removes", tracker.lastRemoves());
		last.addProperty("staged", tracker.lastStaged());
		last.addProperty("busyThreads", tracker.lastBusy());
		tr.add("last", last);
		JsonObject chk = new JsonObject();
		chk.addProperty("checks", tracker.checks());
		chk.addProperty("pairs", tracker.checkedPairs());
		chk.addProperty("violations", tracker.violations());
		chk.addProperty("vmpLag", tracker.lag());
		chk.addProperty("vmpGhosts", tracker.vmpGhosts());
		tr.add("invariants", chk);
		tr.addProperty("quarantine", tracker.quarantine());

		JsonObject gv = new JsonObject();
		gv.addProperty("enabled", fixes.vmpGhostViewers());
		gv.addProperty("mixin", fixStats.ghostViewers().id());
		gv.addProperty("departures", fixStats.departures());
		gv.addProperty("pairsDropped", fixStats.ghostPairs());
		gv.addProperty("maxPerDeparture", fixStats.maxPerDeparture());
		JsonObject fx = new JsonObject();
		fx.add("vmpGhostViewers", gv);
		JsonObject fs = new JsonObject();
		fs.addProperty("enabled", fixes.vmpFarSync());
		fs.addProperty("mixin", fixStats.farSync().id());
		fs.addProperty("farTicks", fixStats.farTicks());
		fx.add("vmpFarSync", fs);
		JsonObject tl = new JsonObject();
		tl.addProperty("enabled", fixes.vmpTicketLevels());
		tl.addProperty("mixin", fixStats.ticketLevels().id());
		tl.addProperty("checked", fixStats.ticketChecks());
		tl.addProperty("skipped", fixStats.ticketSkips());
		fx.add("vmpTicketLevels", tl);

		JsonObject o = new JsonObject();
		o.addProperty("ready", true);
		o.addProperty("version", version);
		// режим «только статистика»: этапы и кэши ниже выключены не настройкой, а режимом
		o.addProperty("statsOnly", ThreadsState.statsOnly());
		o.add("stages", st);
		o.add("params", params);
		o.addProperty("configWarnings", configWarnings);
		o.addProperty("windowSeconds", PhaseTimer.WINDOW_SECONDS);
		o.add("phases", ph);
		o.add("violations", v);
		o.add("createStateCache", cs);
		o.add("axiomPermCache", ax);
		o.add("tracker", tr);
		o.add("fixes", fx);
		List<String> foreign = ForeignMixinGuards.diagnosticTouches();
		if (!foreign.isEmpty()) {
			JsonArray fa = new JsonArray();
			for (String item : foreign) fa.add(item);
			o.add("foreignMixins", fa);
		}
		// инварианты фазы областей на барьере (только strict) — общий счёт с запуска
		JsonObject ai = new JsonObject();
		ai.addProperty("checks", pw.rozb.mc.threads.area.AreaCheck.checks());
		ai.addProperty("objects", pw.rozb.mc.threads.area.AreaCheck.checkedObjects());
		ai.addProperty("violations", pw.rozb.mc.threads.area.AreaCheck.totalViolations());
		o.add("areaInvariants", ai);
		o.addProperty("updatedAt", updatedAtMillis);
		return o;
	}

	public String toJsonString() {
		return GSON.toJson(toJson());
	}

	private static double round3(double v) {
		return Math.round(v * 1000.0) / 1000.0;
	}
}
