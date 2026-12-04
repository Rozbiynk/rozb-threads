package pw.rozb.mc.threads.tracker;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import pw.rozb.mc.threads.CreateStateStats;
import pw.rozb.mc.threads.AxiomPermStats;
import pw.rozb.mc.threads.ThreadsConfig;
import pw.rozb.mc.threads.ThreadsReport;
import pw.rozb.mc.threads.ThreadsStatus;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrackerStatusTest {
	private static ThreadsConfig on(String mode) {
		return ThreadsConfig.parse("{\"stages\":{\"tracker\":true},\"trackerMode\":\"" + mode + "\",\"poolThreads\":4}").config();
	}

	@Test
	void initialJsonHasTrackerBlockAndKeepsOldFields() {
		JsonObject o = JsonParser.parseString(ThreadsStatus.initial("v", pw.rozb.mc.threads.TestConfigs.allOff(), 0, 1L).toJsonString())
			.getAsJsonObject();
		// прежние поля на месте
		for (String k : new String[] {"ready", "version", "stages", "params", "configWarnings", "windowSeconds", "phases",
				"violations", "createStateCache", "axiomPermCache", "updatedAt"}) {
			assertTrue(o.has(k), k);
		}
		assertEquals("compute", o.getAsJsonObject("params").get("trackerMode").getAsString());
		JsonObject t = o.getAsJsonObject("tracker");
		assertEquals("off", t.get("state").getAsString());
		assertEquals(0, t.get("parallelTicks").getAsLong());
		assertEquals(0, t.getAsJsonObject("invariants").get("violations").getAsLong());
	}

	@Test
	void liveTrackerNumbersGoToJsonAndReport() {
		TrackerStats st = new TrackerStats();
		st.configure(true, ThreadsConfig.TrackerMode.FULL, 4);
		st.state(TrackerStats.State.ACTIVE, "");
		st.types("it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap", "java.util.concurrent.ConcurrentHashMap$KeySetView");
		for (int i = 0; i < 10; i++) {
			st.tick();
			st.parallel(30, 9900, 330, 4, 2, 50);
			st.step(5);
		}
		st.tick();
		st.small();
		st.checked(9900, 0, 7, 3);
		ThreadsStatus s = ThreadsStatus.initial("v", on("full"), 0, 1L).withLive(Map.of(), 0, List.of(),
			CreateStateStats.Snapshot.NONE, AxiomPermStats.Snapshot.NONE, st.snapshot(), 5L);
		JsonObject t = JsonParser.parseString(s.toJsonString()).getAsJsonObject().getAsJsonObject("tracker");
		assertEquals("active", t.get("state").getAsString());
		assertEquals("full", t.get("mode").getAsString());
		assertEquals(11, t.get("ticks").getAsLong());
		assertEquals(10, t.get("parallelTicks").getAsLong());
		assertEquals(1, t.get("smallTicks").getAsLong());
		assertEquals(9900.0, t.getAsJsonObject("perTick").get("pairs").getAsDouble(), 1e-9);
		assertEquals(5.0, t.getAsJsonObject("perTick").get("busyThreads").getAsDouble(), 1e-9);
		assertEquals(330, t.getAsJsonObject("last").get("ticked").getAsInt());
		assertEquals(50, t.getAsJsonObject("last").get("staged").getAsInt());
		assertEquals(7, t.getAsJsonObject("invariants").get("vmpLag").getAsLong());
		assertEquals(3, t.getAsJsonObject("invariants").get("vmpGhosts").getAsLong());
		String text = ThreadsReport.text(s);
		assertTrue(text.contains("Фаза трекера (этап 1): работает, режим full, пул 4"), text);
		assertTrue(text.contains("пар 9900,0"), text);
		assertTrue(text.contains("seenBy — ConcurrentHashMap$KeySetView"), text);
		assertTrue(text.contains("нарушений 0"), text);
		// trackerPool не включён — строка всё равно есть: видно, что в пуле не идёт
		assertTrue(text.contains("в пуле: тик трекеров — нет, шаг 0 — нет"), text);
		assertFalse(t.get("trackerPool").getAsBoolean());
	}

	@Test
	void trackerPoolIsShown() {
		TrackerStats st = new TrackerStats();
		st.configure(true, ThreadsConfig.TrackerMode.COMPUTE, 4);
		st.pooling(true, true, true);
		st.state(TrackerStats.State.ACTIVE, "");
		ThreadsStatus s = ThreadsStatus.initial("v", on("compute"), 0, 1L).withLive(Map.of(), 0, List.of(),
			CreateStateStats.Snapshot.NONE, AxiomPermStats.Snapshot.NONE, st.snapshot(), 5L);
		assertTrue(ThreadsReport.text(s).contains("в пуле: тик трекеров — да, шаг 0 — да (\"trackerPool\": true)"),
			ThreadsReport.text(s));
		JsonObject t = JsonParser.parseString(s.toJsonString()).getAsJsonObject().getAsJsonObject("tracker");
		assertTrue(t.get("trackerPool").getAsBoolean());
		assertTrue(t.get("poolTick").getAsBoolean());
		assertTrue(t.get("poolStep0").getAsBoolean());
		// только свойство JVM
		st.pooling(false, false, true);
		s = s.withLive(Map.of(), 0, List.of(), CreateStateStats.Snapshot.NONE, AxiomPermStats.Snapshot.NONE, st.snapshot(), 6L);
		assertTrue(ThreadsReport.text(s).contains("в пуле: тик трекеров — нет, шаг 0 — да (свойство JVM стенда)"),
			ThreadsReport.text(s));
	}

	@Test
	void reportTellsWhyNotWorking() {
		TrackerStats st = new TrackerStats();
		st.configure(true, ThreadsConfig.TrackerMode.COMPUTE, 4);
		st.state(TrackerStats.State.VMP_ABSENT, "VMP не загружен");
		ThreadsStatus s = ThreadsStatus.initial("v", on("compute"), 0, 1L).withLive(Map.of(), 0, List.of(),
			CreateStateStats.Snapshot.NONE, AxiomPermStats.Snapshot.NONE, st.snapshot(), 5L);
		assertTrue(ThreadsReport.text(s).contains("Фаза трекера (этап 1): VMP не найден"), ThreadsReport.text(s));
		st.state(TrackerStats.State.FAILED, "ошибка в шаге 1");
		s = s.withLive(Map.of(), 0, List.of(), CreateStateStats.Snapshot.NONE, AxiomPermStats.Snapshot.NONE, st.snapshot(), 6L);
		assertTrue(ThreadsReport.text(s).contains("выключен после ошибки, режим compute, пул 4 — ошибка в шаге 1"), ThreadsReport.text(s));
		String off = ThreadsReport.text(ThreadsStatus.initial("v", pw.rozb.mc.threads.TestConfigs.allOff(), 0, 1L));
		assertTrue(off.contains("Фаза трекера (этап 1): выключена в конфиге"), off);
		// снимок без новых данных (старый withLive) учёт трекера не теряет
		assertEquals(TrackerStats.State.FAILED, s.withLive(Map.of(), 0, List.of(), 7L).tracker().state());
	}

	@Test
	void fullIsOnlyForTheStand() {
		var full = ThreadsConfig.TrackerMode.FULL;
		var compute = ThreadsConfig.TrackerMode.COMPUTE;
		assertEquals(compute, TrackerGate.resolve(full, false, true, true).mode());
		assertTrue(TrackerGate.resolve(full, false, true, true).note().contains("allowFull"));
		assertEquals(compute, TrackerGate.resolve(full, true, false, true).mode());
		assertEquals(compute, TrackerGate.resolve(full, true, true, false).mode());
		assertEquals(full, TrackerGate.resolve(full, true, true, true).mode());
		assertTrue(TrackerGate.resolve(full, true, true, true).note().isEmpty());
		// compute и sequential не трогаются
		assertEquals(compute, TrackerGate.resolve(compute, false, false, false).mode());
		assertEquals(ThreadsConfig.TrackerMode.SEQUENTIAL,
			TrackerGate.resolve(ThreadsConfig.TrackerMode.SEQUENTIAL, false, false, false).mode());
		// миксины full без свойства JVM не ставятся вовсе
		String base = "pw.rozb.mc.threads.mixin.tracker.";
		assertFalse(TrackerGate.apply(on("full"), base + "TrackerFlushMixin", false));
		assertFalse(TrackerGate.apply(on("full"), base + "TrackerPairingMixin", false));
		assertTrue(TrackerGate.apply(on("full"), base + "TrackerNearbyMixin", false));
	}

	@Test
	void gateAppliesOnlyWhatIsSwitchedOn() {
		ThreadsConfig off = pw.rozb.mc.threads.TestConfigs.allOff();
		ThreadsConfig compute = on("compute");
		ThreadsConfig full = on("full");
		String base = "pw.rozb.mc.threads.mixin.tracker.";
		for (String m : new String[] {"TrackerNearbyMixin", "TrackerEntityMixin", "TrackerNearbyAccess", "TrackerFlushMixin",
				"TrackerPairingMixin"}) {
			assertFalse(TrackerGate.apply(off, base + m, true), m);
			assertTrue(TrackerGate.apply(full, base + m, true), m);
		}
		assertTrue(TrackerGate.apply(compute, base + "TrackerNearbyMixin", true));
		assertFalse(TrackerGate.apply(compute, base + "TrackerFlushMixin", true));
		assertFalse(TrackerGate.apply(compute, base + "TrackerPairingMixin", true));
		assertFalse(TrackerGate.apply(on("sequential"), base + "TrackerFlushMixin", true));
	}

	@Test
	void mixinLoaderSeesWhatTheModSees(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
		// первый запуск: ThreadsMixinPlugin.onLoad пишет файл до решений о миксинах; загрузчик миксинов (TrackerGate, VmpFixes)
		// и мод читают одно и то же. Файл не создался — у обоих умолчания
		java.nio.file.Path f = dir.resolve("rozb_threads").resolve("config.json");
		assertEquals(ThreadsConfig.defaults(), TrackerGate.read(f));
		ThreadsConfig mod = ThreadsConfig.load(f).config();
		assertEquals(mod, TrackerGate.read(f));
		// умолчания и анонимное имя для отладочной отправки — его загрузчик миксинов видит тоже
		assertTrue(ThreadsConfig.DebugReport.AUTO_NAME.matcher(mod.debugReport().serverName()).matches());
		assertEquals(ThreadsConfig.DebugReport.DEFAULT, mod.debugReport().withName(""));
		com.google.gson.JsonObject dj = ThreadsConfig.defaults().toJson(), mj = mod.toJson();
		dj.remove("debugReport");
		mj.remove("debugReport");
		assertEquals(dj, mj);
		String base = "pw.rozb.mc.threads.mixin.tracker.";
		assertTrue(TrackerGate.apply(mod, base + "TrackerNearbyMixin", false));
		assertFalse(TrackerGate.apply(mod, base + "TrackerFlushMixin", false));
		java.nio.file.Files.writeString(f, "{ сломано");
		assertEquals(ThreadsConfig.defaults(), TrackerGate.read(f));
	}

	@Test
	void statsOnlyLoaderAndModAgreeNoTrackerMixins(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
		// "statsOnly": true при всём включённом: загрузчик миксинов (TrackerGate) видит тот же конфиг, что мод, — всё выключено
		java.nio.file.Path f = dir.resolve("config.json");
		java.nio.file.Files.writeString(f, """
			{"statsOnly": true, "stages": {"cheap": {"createStateCache": true, "axiomPermCache": true}, "tracker": true,
			 "entities": true, "blocks": true}, "trackerMode": "full", "trackerPool": true,
			 "debugReport": {"enabled": true, "serverName": "friend"}}""");
		ThreadsConfig mod = ThreadsConfig.load(f).config();
		ThreadsConfig loader = TrackerGate.read(f);
		assertEquals(mod, loader);
		assertTrue(loader.statsOnly());
		assertTrue(loader.debugReport().enabled());
		String base = "pw.rozb.mc.threads.mixin.tracker.";
		for (String m : new String[] {"TrackerNearbyMixin", "TrackerEntityMixin", "TrackerNearbyAccess", "TrackerFlushMixin",
				"TrackerPairingMixin", "TrackerSendMixin", "TrackerChunkMapAccess", "TrackerDebugSyncAccess"}) {
			assertFalse(TrackerGate.apply(loader, base + m, true), m);
		}
	}
}
