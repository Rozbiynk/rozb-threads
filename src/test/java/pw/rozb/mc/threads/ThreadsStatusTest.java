package pw.rozb.mc.threads;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ThreadsStatusTest {
	private static ThreadsStatus sample() {
		ThreadsConfig c = ThreadsConfig.parse("{\"stages\":{\"cheap\":{\"createStateCache\":true,\"axiomPermCache\":false},"
			+ "\"tracker\":false,\"entities\":false,\"blocks\":false},\"poolThreads\":3}").config();
		return ThreadsStatus.initial("0.1.0+abc", c, 5, 1000L).withLive(
			Map.of("areas", new PhaseTimer.Stats(4, 8_000_000L, 5_000_000L)), 2, List.of("getChunk 1,2", "setBlock 3,4"), 2000L);
	}

	@Test
	void jsonHasAllParts() {
		JsonObject o = JsonParser.parseString(sample().toJsonString()).getAsJsonObject();
		assertTrue(o.get("ready").getAsBoolean());
		assertEquals("0.1.0+abc", o.get("version").getAsString());
		JsonObject st = o.getAsJsonObject("stages");
		assertTrue(st.getAsJsonObject("cheap").get("createStateCache").getAsBoolean());
		assertFalse(st.getAsJsonObject("cheap").get("axiomPermCache").getAsBoolean());
		assertTrue(st.getAsJsonObject("cheap").get("invRestoreCache").getAsBoolean());
		assertTrue(st.getAsJsonObject("cheap").get("ledgerFastLog").getAsBoolean());
		assertFalse(st.get("tracker").getAsBoolean());
		JsonObject p = o.getAsJsonObject("params");
		assertEquals(8, p.get("areaSizeChunks").getAsInt());
		assertEquals(3, p.get("poolThreads").getAsInt());
		assertEquals("soft", p.get("violationMode").getAsString());
		assertEquals(2, p.get("createStateCachePeriodTicks").getAsInt());
		assertEquals(60, o.get("windowSeconds").getAsInt());
		JsonObject a = o.getAsJsonObject("phases").getAsJsonObject("areas");
		assertEquals(4, a.get("count").getAsLong());
		assertEquals(2.0, a.get("avgMs").getAsDouble(), 1e-9);
		assertEquals(5.0, a.get("maxMs").getAsDouble(), 1e-9);
		JsonObject v = o.getAsJsonObject("violations");
		assertEquals(2, v.get("count").getAsLong());
		assertEquals(2, v.getAsJsonArray("recent").size());
		assertEquals(2000L, o.get("updatedAt").getAsLong());
	}

	@Test
	void notAppliedSpeedupsInReport() {
		MixinMarks.clear();
		try {
			assertFalse(ThreadsReport.text(sample()).contains("Не встали вставки"));
			assertTrue(MixinMarks.notApplied("спавн: список мобов", "нет вызова mobsAt"));
			// повторная отметка той же вставки — не новая (строка в лог одна)
			assertFalse(MixinMarks.notApplied("спавн: список мобов", "другая причина"));
			String t = ThreadsReport.text(sample());
			assertTrue(t.contains("Не встали вставки (1; ускорения — без них работа идёт прежним путём): спавн: список мобов — "
				+ "нет вызова mobsAt"), t);
			assertEquals(null, ThreadsReport.notAppliedLine(List.of()));
		} finally {
			MixinMarks.clear();
		}
	}

	@Test
	void initialHasNoPhasesOrViolations() {
		JsonObject o = JsonParser.parseString(
			ThreadsStatus.initial("v", ThreadsConfig.defaults(), 0, 1L).toJsonString()).getAsJsonObject();
		assertEquals(0, o.getAsJsonObject("phases").size());
		assertEquals(0, o.getAsJsonObject("violations").get("count").getAsLong());
	}

	@Test
	void reportIsRussianAndComplete() {
		String t = ThreadsReport.text(sample());
		assertTrue(t.contains("rozb-threads 0.1.0+abc"), t);
		assertTrue(t.contains("кэш createState вкл"), t);
		assertTrue(t.contains("кэш прав Axiom выкл"), t);
		assertTrue(t.contains("кэш InvRestore вкл"), t);
		assertTrue(t.contains("кэш Ledger вкл"), t);
		assertTrue(t.contains("область 8 чанков, пул 3 потоков, нарушения — soft"), t);
		assertTrue(t.contains("areas: вызовов 4, среднее 2,00 мс, максимум 5,00 мс"), t);
		assertTrue(t.contains("Нарушения: 2"), t);
		// Сторожа стендов читают счётчик по RCON, ответ обрезается на 4096 символов: строка должна идти раньше таймеров.
		assertTrue(t.indexOf("Нарушения: 2") < t.indexOf("Время фаз"), t);
		assertTrue(t.contains("setBlock 3,4"), t);
		assertTrue(t.contains("заменено умолчаниями значений — 5"), t);
		String empty = ThreadsReport.text(ThreadsStatus.initial("v", ThreadsConfig.defaults(), 0, 1L));
		assertTrue(empty.contains("пока пусто"), empty);
		assertFalse(empty.contains("Конфиг:"), empty);
	}

	@Test
	void stateRefreshPublishesLiveData() {
		ThreadsState.publish(ThreadsStatus.initial("v", ThreadsConfig.defaults(), 0, 1L));
		ThreadsState.timer().record("test-phase", 3_000_000L);
		ThreadsState.violations().record("test-place");
		ThreadsState.refresh();
		ThreadsStatus s = ThreadsState.status();
		assertEquals(3_000_000L, s.phases().get("test-phase").maxNanos());
		assertEquals(1, s.violations());
		assertEquals(List.of("test-place"), s.recentViolations());
		assertTrue(new ThreadsStatusSupplier().get().contains("\"test-phase\""));
	}

	@Test
	void createStateCacheInJsonAndReport() {
		ThreadsStatus s = sample().withLive(Map.of(), 0, List.of(),
			new CreateStateStats.Snapshot(CreateStateStats.Mark.APPLIED, 600, 590, 3), AxiomPermStats.Snapshot.NONE, 3000L);
		JsonObject cs = JsonParser.parseString(s.toJsonString()).getAsJsonObject().getAsJsonObject("createStateCache");
		assertEquals("applied", cs.get("mixin").getAsString());
		assertEquals(600, cs.get("recomputes").getAsLong());
		assertEquals(590, cs.get("reuses").getAsLong());
		assertEquals(3, cs.get("unscheduled").getAsLong());
		String t = ThreadsReport.text(s);
		assertTrue(t.contains("Кэш createState: миксин применился; с запуска пересчётов 600 (вне очереди 3), из кэша 590"), t);
		// четырёхаргументный withLive учёт кэша не теряет
		assertEquals(590, s.withLive(Map.of(), 0, List.of(), 4000L).createState().reuses());

		var applied = new CreateStateStats.Snapshot(CreateStateStats.Mark.APPLIED, 0, 0, 0);
		assertTrue(ThreadsReport.cacheLine(false, applied).contains("кэш выключен — createState на каждом тике"));
		var failed = new CreateStateStats.Snapshot(CreateStateStats.Mark.NOT_APPLIED, 0, 0, 0);
		assertTrue(ThreadsReport.cacheLine(true, failed).contains("не применился — кэш не работает, спавн ванильный"));
		assertTrue(ThreadsReport.cacheLine(true, CreateStateStats.Snapshot.NONE).contains("ещё не проверен"));
		JsonObject init = JsonParser.parseString(ThreadsStatus.initial("v", ThreadsConfig.defaults(), 0, 1L).toJsonString())
			.getAsJsonObject().getAsJsonObject("createStateCache");
		assertEquals("pending", init.get("mixin").getAsString());
	}

	@Test
	void axiomPermCacheInJsonAndReport() {
		var live = new AxiomPermStats.Snapshot(AxiomPermStats.Mark.APPLIED, true, 120, 2280, 7, 2, 1, 0, 0, 0);
		ThreadsStatus s = sample().withLive(Map.of(), 0, List.of(), CreateStateStats.Snapshot.NONE, live, 3000L);
		JsonObject ax = JsonParser.parseString(s.toJsonString()).getAsJsonObject().getAsJsonObject("axiomPermCache");
		assertEquals("applied", ax.get("mixin").getAsString());
		assertEquals(1000, ax.get("ttlMs").getAsLong());
		assertTrue(ax.get("luckPerms").getAsBoolean());
		assertEquals(120, ax.get("checks").getAsLong());
		assertEquals(2280, ax.get("hits").getAsLong());
		assertEquals(7, ax.get("playerResets").getAsLong());
		assertEquals(2, ax.get("allResets").getAsLong());
		assertEquals(1, ax.get("discarded").getAsLong());
		// четырёхаргументный withLive учёт не теряет
		assertEquals(2280, s.withLive(Map.of(), 0, List.of(), 4000L).axiomPerm().hits());

		String on = ThreadsReport.axiomLine(true, live);
		assertTrue(on.contains("Кэш прав Axiom: миксин применился, срок 1000 мс, сброс по LuckPerms есть; с запуска "
			+ "настоящих проверок 120, из кэша 2280, сбросов игрока 7, всех 2, не положено после сброса 1"), on);
		assertFalse(on.contains("сверка"), on);
		var noLp = new AxiomPermStats.Snapshot(AxiomPermStats.Mark.APPLIED, false, 1, 0, 0, 0, 0, 50, 3, 900);
		String v = ThreadsReport.axiomLine(true, noLp);
		assertTrue(v.contains("сброс по LuckPerms нет (LuckPerms не найден)"), v);
		assertTrue(v.contains("сверка: 50, расхождений 3 (возраст записи до 900 мс)"), v);
		assertTrue(ThreadsReport.axiomLine(false, live).contains("кэш выключен — права на каждом тике, как без мода; "
			+ "с запуска проверок 120"));
		var absent = new AxiomPermStats.Snapshot(AxiomPermStats.Mark.ABSENT, false, 0, 0, 0, 0, 0, 0, 0, 0);
		assertEquals("Кэш прав Axiom: Axiom не найден — правки нет", ThreadsReport.axiomLine(true, absent));
		var failed = new AxiomPermStats.Snapshot(AxiomPermStats.Mark.NOT_APPLIED, false, 0, 0, 0, 0, 0, 0, 0, 0);
		assertTrue(ThreadsReport.axiomLine(true, failed).endsWith("не применился — кэш не работает, права проверяются как без мода"));
		assertTrue(ThreadsReport.text(s).contains("Кэш прав Axiom: миксин применился"));
		JsonObject init = JsonParser.parseString(ThreadsStatus.initial("v", ThreadsConfig.defaults(), 0, 1L).toJsonString())
			.getAsJsonObject().getAsJsonObject("axiomPermCache");
		assertEquals("pending", init.get("mixin").getAsString());
	}

	@Test
	void axiomPermStatsEnabledOnlyWhenApplied() {
		AxiomPermStats a = new AxiomPermStats();
		a.configure(true);
		assertFalse(a.enabled());
		a.markIfPending(AxiomPermStats.Mark.APPLIED);
		assertTrue(a.enabled());
		a.markIfPending(AxiomPermStats.Mark.NOT_APPLIED); // уже решено — не трогает
		assertTrue(a.enabled());
		a.configure(false);
		assertFalse(a.enabled());
		a.verified(true, 10);
		a.verified(false, 300);
		a.verified(false, 120);
		AxiomPermStats.Snapshot s = a.snapshot();
		assertEquals(3, s.verified());
		assertEquals(2, s.mismatches());
		assertEquals(300, s.mismatchMaxAgeMs());
	}

	@Test
	void vmpGhostViewersLineAndJson() {
		var off = ThreadsReport.ghostLine(false, pw.rozb.mc.threads.vmpfix.VmpFixes.Snapshot.NONE);
		assertTrue(off.contains("выключено"), off);
		var applied = new pw.rozb.mc.threads.vmpfix.VmpFixes.Snapshot(pw.rozb.mc.threads.vmpfix.VmpFixes.Mark.APPLIED, 31, 47, 9);
		String on = ThreadsReport.ghostLine(true, applied);
		assertTrue(on.contains("уходов из мира 31, снято пар 47 (за один уход до 9)"), on);
		assertTrue(ThreadsReport.ghostLine(true, new pw.rozb.mc.threads.vmpfix.VmpFixes.Snapshot(
			pw.rozb.mc.threads.vmpfix.VmpFixes.Mark.ABSENT, 0, 0, 0)).contains("VMP не найден"));
		assertTrue(ThreadsReport.ghostLine(true, new pw.rozb.mc.threads.vmpfix.VmpFixes.Snapshot(
			pw.rozb.mc.threads.vmpfix.VmpFixes.Mark.NOT_APPLIED, 0, 0, 0)).contains("не применился"));
		ThreadsConfig c = ThreadsConfig.parse("{\"fixes\":{\"vmpGhostViewers\":true}}").config();
		ThreadsStatus s = ThreadsStatus.initial("v", c, 0, 1L).withLive(Map.of(), 0, List.of(), CreateStateStats.Snapshot.NONE,
			AxiomPermStats.Snapshot.NONE, pw.rozb.mc.threads.tracker.TrackerStats.Snapshot.NONE, applied, 2L);
		assertTrue(ThreadsReport.text(s).contains("Исправление vmpGhostViewers"), ThreadsReport.text(s));
		// семиаргументный withLive учёт исправлений не теряет
		assertEquals(47, s.withLive(Map.of(), 0, List.of(), CreateStateStats.Snapshot.NONE, AxiomPermStats.Snapshot.NONE,
			pw.rozb.mc.threads.tracker.TrackerStats.Snapshot.NONE, 3L).fixStats().ghostPairs());
		JsonObject g = JsonParser.parseString(s.toJsonString()).getAsJsonObject().getAsJsonObject("fixes")
			.getAsJsonObject("vmpGhostViewers");
		assertTrue(g.get("enabled").getAsBoolean());
		assertEquals("applied", g.get("mixin").getAsString());
		assertEquals(31, g.get("departures").getAsLong());
		assertEquals(47, g.get("pairsDropped").getAsLong());
		assertEquals(9, g.get("maxPerDeparture").getAsLong());
	}

	@Test
	void vmpFarSyncLineAndJson() {
		var off = ThreadsReport.farSyncLine(false, pw.rozb.mc.threads.vmpfix.VmpFixes.Snapshot.NONE);
		assertTrue(off.contains("выключено"), off);
		var applied = new pw.rozb.mc.threads.vmpfix.VmpFixes.Snapshot(pw.rozb.mc.threads.vmpfix.VmpFixes.Mark.OFF, 0, 0, 0,
			pw.rozb.mc.threads.vmpfix.VmpFixes.Mark.APPLIED, 123);
		String on = ThreadsReport.farSyncLine(true, applied);
		assertTrue(on.contains("дотикано трекеров вне зоны 123"), on);
		assertTrue(ThreadsReport.farSyncLine(true, new pw.rozb.mc.threads.vmpfix.VmpFixes.Snapshot(
			pw.rozb.mc.threads.vmpfix.VmpFixes.Mark.OFF, 0, 0, 0, pw.rozb.mc.threads.vmpfix.VmpFixes.Mark.ABSENT, 0))
			.contains("VMP не найден"));
		assertTrue(ThreadsReport.farSyncLine(true, new pw.rozb.mc.threads.vmpfix.VmpFixes.Snapshot(
			pw.rozb.mc.threads.vmpfix.VmpFixes.Mark.OFF, 0, 0, 0, pw.rozb.mc.threads.vmpfix.VmpFixes.Mark.NOT_APPLIED, 5))
			.contains("не применился"));
		ThreadsConfig c = ThreadsConfig.parse("{\"fixes\":{\"vmpGhostViewers\":false,\"vmpFarSync\":true}}").config();
		ThreadsStatus s = ThreadsStatus.initial("v", c, 0, 1L).withLive(Map.of(), 0, List.of(), CreateStateStats.Snapshot.NONE,
			AxiomPermStats.Snapshot.NONE, pw.rozb.mc.threads.tracker.TrackerStats.Snapshot.NONE, applied, 2L);
		assertTrue(ThreadsReport.text(s).contains("Исправление vmpFarSync"), ThreadsReport.text(s));
		JsonObject f = JsonParser.parseString(s.toJsonString()).getAsJsonObject().getAsJsonObject("fixes")
			.getAsJsonObject("vmpFarSync");
		assertTrue(f.get("enabled").getAsBoolean());
		assertEquals("applied", f.get("mixin").getAsString());
		assertEquals(123, f.get("farTicks").getAsLong());
	}

	@Test
	void invRestoreCacheInReport() {
		assertEquals("Кэш InvRestore: миксин применился; загрузок 3, пропущено без изменений 40, "
			+ "фоновых записей 2 (тегов новых 2, из кэша 100), в кэше 1,5 МиБ, сбросов по лимиту 4, ошибок записи 1",
			ThreadsReport.invRestoreLine(true, new pw.rozb.mc.threads.save.InvRestoreCache.Snapshot(
				pw.rozb.mc.threads.save.InvRestoreCache.Mark.APPLIED, 3, 40, 2, 2, 100, 1, 1572864L, 4L)));
		assertEquals(null, ThreadsReport.invRestoreLine(true, new pw.rozb.mc.threads.save.InvRestoreCache.Snapshot(
			pw.rozb.mc.threads.save.InvRestoreCache.Mark.ABSENT, 0, 0, 0, 0, 0, 0, 0L, 0L)));
	}

	@Test
	void asyncSaveInReport() {
		assertEquals(null, ThreadsReport.asyncSaveLine(pw.rozb.mc.threads.save.AsyncSave.Snapshot.NONE));
		assertEquals("Фоновая запись автосохранения: активна; игроков 14, level.dat 3, барьеров 2",
			ThreadsReport.asyncSaveLine(new pw.rozb.mc.threads.save.AsyncSave.Snapshot(
				true, true, false, 14, 3, 2, 0)));
		assertEquals("Фоновая запись автосохранения: отключена после ошибки записи (синхронный режим); "
				+ "игроков 5, level.dat 1, барьеров 4, ошибок записи 1",
			ThreadsReport.asyncSaveLine(new pw.rozb.mc.threads.save.AsyncSave.Snapshot(
				true, false, true, 5, 1, 4, 1)));
	}

	@Test
	void ledgerFastLogInReport() {
		assertEquals("Кэш Ledger: миксины применились; BlockState: дефолт 10, кэш 50, промах 2; ранних пропусков 7, проверок очереди 99, SQLite PRAGMA применены",
			ThreadsReport.ledgerLine(true, new pw.rozb.mc.threads.ledger.LedgerOptim.Snapshot(
				pw.rozb.mc.threads.ledger.LedgerOptim.Mark.APPLIED, 10, 50, 2, 7, 99, true)));
		assertEquals(null, ThreadsReport.ledgerLine(true, new pw.rozb.mc.threads.ledger.LedgerOptim.Snapshot(
			pw.rozb.mc.threads.ledger.LedgerOptim.Mark.ABSENT, 0, 0, 0, 0, 0, false)));
	}

	@Test
	void violationLogKeepsLastTen() {
		ViolationLog l = new ViolationLog();
		for (int i = 0; i < 25; i++) l.record("p" + i);
		assertEquals(25, l.count());
		assertEquals(ViolationLog.KEEP, l.recent().size());
		assertEquals("p15", l.recent().get(0));
		assertEquals("p24", l.recent().get(9));
	}
}
