package pw.rozb.mc.threads.debugreport;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import pw.rozb.mc.threads.ThreadsConfig;
import pw.rozb.mc.threads.ThreadsState;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DebugReportTest {
	/** Принятый запрос локального сервера. */
	record Got(Map<String, List<String>> headers, JsonObject body) {
		String header(String name) {
			for (var e : headers.entrySet()) if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) return e.getValue().get(0);
			return null;
		}
	}

	/** Локальный приёмник на 127.0.0.1: запросы и код ответа. */
	static final class Receiver implements AutoCloseable {
		final HttpServer server;
		final List<Got> got = new CopyOnWriteArrayList<>();
		final AtomicInteger code = new AtomicInteger(200);

		Receiver() throws IOException {
			server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
			server.createContext("/api/report", ex -> {
				byte[] raw = ex.getRequestBody().readAllBytes();
				String json = new String(new GZIPInputStream(new ByteArrayInputStream(raw)).readAllBytes(), StandardCharsets.UTF_8);
				got.add(new Got(Map.copyOf(ex.getRequestHeaders()), JsonParser.parseString(json).getAsJsonObject()));
				ex.sendResponseHeaders(code.get(), -1);
				ex.close();
			});
			server.start();
		}

		String url() {
			return "http://127.0.0.1:" + server.getAddress().getPort() + "/api/report";
		}

		@Override
		public void close() {
			server.stop(0);
		}
	}

	@AfterEach
	void off() {
		DebugReporter r = DebugReporter.get();
		if (r != null) r.sender().stop(2000);
		DebugReporter.reset();
	}

	private static ThreadsConfig.DebugReport cfg(String endpoint, int period) {
		return new ThreadsConfig.DebugReport(true, "friend-1", endpoint, period, false,
			ThreadsConfig.DebugReport.SPOOL_MB_DEFAULT, ThreadsConfig.DebugReport.SPOOL_DAYS_DEFAULT,
			ThreadsConfig.DebugReport.SLOW_TICK_MS_DEFAULT, ThreadsConfig.DebugReport.SLOW_AUTOSAVE_MS_DEFAULT);
	}

	private static DebugStatic.Base base() {
		return new DebugStatic.Base("0.1.0+abc1234", "26.3", "0.20.1", "0.167.0+26.3",
			List.of(new DebugStatic.Mod("rozb_threads", "0.1.0"), new DebugStatic.Mod("lithium", "0.18")),
			ThreadsConfig.defaults().toJson(), 8, 4L << 30, List.of("-Xmx4G", "-Dmy.password=x", "-XX:+UseG1GC"));
	}

	// ---- конфиг ----

	@Test
	void configMissingOrEmptyIsOffWithoutWarnings() {
		// отладочная отправка выключена по умолчанию (opt-in)
		for (String text : new String[] {"{}", "{\"debugReport\":{}}", "{\"debugReport\":{\"serverName\":\"\"}}",
				"{\"debugReport\":{\"serverName\":null}}"}) {
			ThreadsConfig.Result r = ThreadsConfig.parse(text);
			assertEquals(ThreadsConfig.DebugReport.OFF, r.config().debugReport(), text);
			assertFalse(r.config().debugReport().enabled(), text);
			assertFalse(r.config().debugReport().needsName(), text);
			assertFalse(r.config().debugReport().active(), text);
			assertTrue(r.warnings().stream().noneMatch(w -> w.contains("debugReport")), r.warnings().toString());
		}
		assertFalse(ThreadsConfig.defaults().debugReport().enabled());
		assertFalse(ThreadsConfig.defaults().toJson().getAsJsonObject("debugReport").get("enabled").getAsBoolean());
		// явное включение без имени требует .instance-id (его читает/создаёт load)
		ThreadsConfig.Result onNoName = ThreadsConfig.parse("{\"debugReport\":{\"enabled\":true}}");
		assertTrue(onNoName.config().debugReport().enabled());
		assertTrue(onNoName.config().debugReport().needsName());
		assertFalse(onNoName.config().debugReport().active());
		assertNull(DebugReporter.start(onNoName.config().debugReport(), "soft", base(), "v", null));
		assertFalse(DebugReporter.on());
	}

	@Test
	void configExplicitFalseIsOff() {
		for (String text : new String[] {"{\"debugReport\":{\"enabled\":false}}",
				"{\"debugReport\":{\"enabled\":false,\"serverName\":\"friend\"}}"}) {
			ThreadsConfig.Result r = ThreadsConfig.parse(text);
			assertFalse(r.config().debugReport().enabled(), text);
			assertFalse(r.config().debugReport().needsName(), text);
			assertFalse(r.config().debugReport().active(), text);
			assertTrue(r.warnings().isEmpty(), r.warnings().toString());
			// запись и чтение: false остаётся false
			assertFalse(ThreadsConfig.parse(r.config().toJsonString()).config().debugReport().enabled(), text);
		}
	}

	@Test
	void configBrokenSectionIsOffNotOn() {
		// владелец явно что-то вписал, но криво — не отправлять
		for (String text : new String[] {"{\"debugReport\":false}", "{\"debugReport\":\"off\"}",
				"{\"debugReport\":{\"enabled\":\"false\"}}", "{\"debugReport\":{\"enabled\":0}}"}) {
			ThreadsConfig.Result r = ThreadsConfig.parse(text);
			assertFalse(r.config().debugReport().enabled(), text);
			assertTrue(r.warnings().stream().anyMatch(w -> w.contains("debugReport")), r.warnings().toString());
		}
	}

	@Test
	void configFullIsReadAndRoundTrips() {
		ThreadsConfig.Result r = ThreadsConfig.parse("{\"debugReport\":{\"enabled\":true,\"serverName\":\"Friend_srv.1\","
			+ "\"endpoint\":\"https://example.org/x\",\"periodSeconds\":120,\"includeProfile\":true}}");
		ThreadsConfig.DebugReport d = r.config().debugReport();
		assertEquals(new ThreadsConfig.DebugReport(true, "Friend_srv.1", "https://example.org/x", 120, true,
				ThreadsConfig.DebugReport.SPOOL_MB_DEFAULT, ThreadsConfig.DebugReport.SPOOL_DAYS_DEFAULT,
				ThreadsConfig.DebugReport.SLOW_TICK_MS_DEFAULT, ThreadsConfig.DebugReport.SLOW_AUTOSAVE_MS_DEFAULT), d);
		assertTrue(r.warnings().stream().noneMatch(w -> w.contains("debugReport")), r.warnings().toString());
		assertEquals(d, ThreadsConfig.parse(r.config().toJsonString()).config().debugReport());
	}

	@Test
	void configDefaultsForEnabled() {
		ThreadsConfig.DebugReport d = ThreadsConfig.parse("{\"debugReport\":{\"enabled\":true,\"serverName\":\"x\"}}").config().debugReport();
		assertTrue(d.enabled());
		assertEquals("https://threads.rozb.pw/api/report", d.endpoint());
		assertEquals(300, d.periodSeconds());
		assertFalse(d.includeProfile());
	}

	@Test
	void configWithBadNameStaysOff() {
		for (String name : new String[] {"\"имя\"", "\"a b\"", "\"" + "x".repeat(41) + "\"", "5"}) {
			String field = ",\"serverName\":" + name;
			ThreadsConfig.Result r = ThreadsConfig.parse("{\"debugReport\":{\"enabled\":true" + field + "}}");
			assertFalse(r.config().debugReport().enabled(), name);
			assertFalse(r.config().debugReport().needsName(), name);
			assertTrue(r.warnings().stream().anyMatch(w -> w.contains("отладочная отправка выключена")), r.warnings().toString());
			// и без enabled (по умолчанию включено) — тоже выключено
			assertFalse(ThreadsConfig.parse("{\"debugReport\":{\"serverName\":" + name + "}}").config().debugReport().enabled(), name);
		}
		// ровно 40 знаков — годится
		assertTrue(ThreadsConfig.parse("{\"debugReport\":{\"enabled\":true,\"serverName\":\"" + "x".repeat(40) + "\"}}")
			.config().debugReport().enabled());
	}

	@Test
	void configEndpointAndPeriodAreChecked() {
		ThreadsConfig.DebugReport d = ThreadsConfig.parse("{\"debugReport\":{\"enabled\":true,\"serverName\":\"s\","
			+ "\"endpoint\":\"http://example.org/x\",\"periodSeconds\":10}}").config().debugReport();
		assertEquals(ThreadsConfig.DebugReport.ENDPOINT_DEFAULT, d.endpoint());
		assertEquals(60, d.periodSeconds());
		assertEquals(3600, ThreadsConfig.parse("{\"debugReport\":{\"periodSeconds\":99999}}").config().debugReport().periodSeconds());
		assertEquals(300, ThreadsConfig.parse("{\"debugReport\":{\"periodSeconds\":\"x\"}}").config().debugReport().periodSeconds());
		assertTrue(ThreadsConfig.DebugReport.endpointOk("http://127.0.0.1:8080/api/report"));
		assertTrue(ThreadsConfig.DebugReport.endpointOk("http://localhost/api"));
		assertTrue(ThreadsConfig.DebugReport.endpointOk("https://threads.rozb.pw/api/report"));
		assertFalse(ThreadsConfig.DebugReport.endpointOk("https://user:pw@threads.rozb.pw/api/report"));
		assertFalse(ThreadsConfig.DebugReport.endpointOk("ftp://threads.rozb.pw/"));
		assertFalse(ThreadsConfig.DebugReport.endpointOk("не адрес"));
	}

	@Test
	void configSpoolAndSlowDefaults() {
		// умолчания четырёх новых полей: спул 32 МБ на 7 дней, медленный тик от 500 мс, медленное автосохранение от 2 с
		ThreadsConfig.DebugReport d = ThreadsConfig.DebugReport.DEFAULT;
		assertEquals(32, d.spoolMaxMegabytes());
		assertEquals(7, d.spoolMaxDays());
		assertEquals(500, d.slowTickMillis());
		assertEquals(2000, d.slowAutosaveMillis());
		assertEquals(d, ThreadsConfig.DebugReport.OFF);
		// в файле нет полей — берутся умолчания, без предупреждений
		ThreadsConfig.Result r = ThreadsConfig.parse("{\"debugReport\":{\"enabled\":true,\"serverName\":\"x\"}}");
		assertTrue(r.warnings().isEmpty(), r.warnings().toString());
		ThreadsConfig.DebugReport rd = r.config().debugReport();
		assertEquals(32, rd.spoolMaxMegabytes());
		assertEquals(7, rd.spoolMaxDays());
		assertEquals(500, rd.slowTickMillis());
		assertEquals(2000, rd.slowAutosaveMillis());
	}

	@Test
	void configSpoolAndSlowAreRead() {
		ThreadsConfig.Result r = ThreadsConfig.parse("{\"debugReport\":{\"enabled\":true,\"serverName\":\"s\","
			+ "\"spoolMaxMegabytes\":128,\"spoolMaxDays\":14,\"slowTickMillis\":1000,\"slowAutosaveMillis\":500}}");
		assertTrue(r.warnings().isEmpty(), r.warnings().toString());
		ThreadsConfig.DebugReport d = r.config().debugReport();
		assertEquals(128, d.spoolMaxMegabytes());
		assertEquals(14, d.spoolMaxDays());
		assertEquals(1000, d.slowTickMillis());
		assertEquals(500, d.slowAutosaveMillis());
		// запись и чтение: те же значения переживают круг
		assertEquals(d, ThreadsConfig.parse(r.config().toJsonString()).config().debugReport());
	}

	@Test
	void configSpoolAndSlowAreClampedWithWarning() {
		// меньше минимума — граница с предупреждением
		ThreadsConfig.Result low = ThreadsConfig.parse("{\"debugReport\":{\"spoolMaxMegabytes\":-5,\"spoolMaxDays\":0,"
			+ "\"slowTickMillis\":1,\"slowAutosaveMillis\":50}}");
		ThreadsConfig.DebugReport ld = low.config().debugReport();
		assertEquals(0, ld.spoolMaxMegabytes());
		assertEquals(1, ld.spoolMaxDays());
		assertEquals(200, ld.slowTickMillis());
		assertEquals(200, ld.slowAutosaveMillis());
		assertTrue(low.warnings().stream().anyMatch(w -> w.contains("spoolMaxMegabytes") && w.contains("меньше 0")),
			low.warnings().toString());
		assertTrue(low.warnings().stream().anyMatch(w -> w.contains("spoolMaxDays") && w.contains("меньше 1")),
			low.warnings().toString());
		assertTrue(low.warnings().stream().anyMatch(w -> w.contains("slowTickMillis") && w.contains("меньше 200")),
			low.warnings().toString());
		assertTrue(low.warnings().stream().anyMatch(w -> w.contains("slowAutosaveMillis") && w.contains("меньше 200")),
			low.warnings().toString());
		// больше максимума — граница с предупреждением
		ThreadsConfig.Result high = ThreadsConfig.parse("{\"debugReport\":{\"spoolMaxMegabytes\":9999,\"spoolMaxDays\":365,"
			+ "\"slowTickMillis\":999999,\"slowAutosaveMillis\":999999}}");
		ThreadsConfig.DebugReport hd = high.config().debugReport();
		assertEquals(512, hd.spoolMaxMegabytes());
		assertEquals(30, hd.spoolMaxDays());
		assertEquals(60000, hd.slowTickMillis());
		assertEquals(60000, hd.slowAutosaveMillis());
		assertTrue(high.warnings().stream().anyMatch(w -> w.contains("spoolMaxMegabytes") && w.contains("больше 512")),
			high.warnings().toString());
		assertTrue(high.warnings().stream().anyMatch(w -> w.contains("spoolMaxDays") && w.contains("больше 30")),
			high.warnings().toString());
		assertTrue(high.warnings().stream().anyMatch(w -> w.contains("slowTickMillis") && w.contains("больше 60000")),
			high.warnings().toString());
		assertTrue(high.warnings().stream().anyMatch(w -> w.contains("slowAutosaveMillis") && w.contains("больше 60000")),
			high.warnings().toString());
	}

	@Test
	void configSpoolAndSlowNonIntegerOrNonNumericFallBackWithWarning() {
		for (String v : new String[] {"1.5", "\"много\"", "true", "null", "{}"}) {
			for (String field : new String[] {"spoolMaxMegabytes", "spoolMaxDays", "slowTickMillis", "slowAutosaveMillis"}) {
				ThreadsConfig.Result r = ThreadsConfig.parse("{\"debugReport\":{\"" + field + "\":" + v + "}}");
				ThreadsConfig.DebugReport d = r.config().debugReport();
				assertEquals(ThreadsConfig.DebugReport.DEFAULT.spoolMaxMegabytes(), d.spoolMaxMegabytes(), field + "=" + v);
				assertEquals(ThreadsConfig.DebugReport.DEFAULT.spoolMaxDays(), d.spoolMaxDays(), field + "=" + v);
				assertEquals(ThreadsConfig.DebugReport.DEFAULT.slowTickMillis(), d.slowTickMillis(), field + "=" + v);
				assertEquals(ThreadsConfig.DebugReport.DEFAULT.slowAutosaveMillis(), d.slowAutosaveMillis(), field + "=" + v);
				assertTrue(r.warnings().stream().anyMatch(w -> w.contains("debugReport." + field)
					&& w.contains("не целое число")), field + "=" + v + ": " + r.warnings());
			}
		}
	}

	@Test
	void configSpoolZeroIsAllowedAndMeansSpoolOff() {
		// 0 — допустимая граница: спул выключен, без предупреждения
		ThreadsConfig.Result r = ThreadsConfig.parse("{\"debugReport\":{\"enabled\":true,\"serverName\":\"s\","
			+ "\"spoolMaxMegabytes\":0}}");
		assertTrue(r.warnings().isEmpty(), r.warnings().toString());
		assertEquals(0, r.config().debugReport().spoolMaxMegabytes());
	}

	@Test
	void configUnknownFieldStillWarned() {
		ThreadsConfig.Result r = ThreadsConfig.parse("{\"debugReport\":{\"enabled\":true,\"serverName\":\"s\",\"странное\":1}}");
		assertTrue(r.warnings().stream().anyMatch(w -> w.contains("неизвестные поля") && w.contains("странное")),
			r.warnings().toString());
	}

	@Test
	void configWarningsDoNotLeakValues() {
		ThreadsConfig.Result r = ThreadsConfig.parse("{\"debugReport\":{\"enabled\":true,\"serverName\":\"секрет имя\","
			+ "\"endpoint\":\"https://токен@host\"}}");
		assertFalse(r.warnings().isEmpty());
		for (String w : r.warnings()) assertFalse(w.contains("секрет") || w.contains("токен"), w);
	}

	// ---- выключено: ни потока, ни сети ----

	@Test
	void offMeansNoThreadNoNetworkNoBuffer() throws Exception {
		try (Receiver rx = new Receiver()) {
			ThreadsConfig.DebugReport off = new ThreadsConfig.DebugReport(false, "friend", rx.url(), 60, false,
				ThreadsConfig.DebugReport.SPOOL_MB_DEFAULT, ThreadsConfig.DebugReport.SPOOL_DAYS_DEFAULT,
				ThreadsConfig.DebugReport.SLOW_TICK_MS_DEFAULT, ThreadsConfig.DebugReport.SLOW_AUTOSAVE_MS_DEFAULT);
			assertNull(DebugReporter.start(off, "soft", base(), "v", null));
			assertNull(DebugReporter.start(ThreadsConfig.DebugReport.OFF, "soft", base(), "v", null));
			assertFalse(DebugReporter.on());
			// точки сбора — без экземпляра молча выходят
			DebugReporter.tickStart();
			assertFalse(DebugReporter.tickEnd());
			DebugReporter.phase(TickStats.Phase.ENTITIES, 1000);
			DebugReporter.violation("нарушение", 1, new IllegalStateException());
			DebugReporter.failure("timeout", "x", null, null, null);
			ThreadsState.violations().record("трекер: проверка без отправки");
			DebugReporter.stop();
			Thread.sleep(200);
			assertTrue(rx.got.isEmpty());
			assertTrue(Thread.getAllStackTraces().keySet().stream().noneMatch(t -> t.getName().equals("rozb-threads-debug-report")));
		}
	}

	// ---- буфер ----

	@Test
	void bufferCountsRepeatsUntilTaken() {
		DebugBuffer b = new DebugBuffer(0, 30_000);
		b.addEvent(1000, "violation", 1, "m", List.of("a.B.c:1"), "minecraft:zombie", "minecraft:overworld", 1, 2);
		b.addEvent(1001, "violation", 3, "m", List.of("a.B.c:1"), "minecraft:zombie", "minecraft:overworld", 1, 2);
		b.addEvent(1002, "violation", 1, "m", List.of("a.B.c:2"), "minecraft:zombie", "minecraft:overworld", 1, 2);
		DebugBuffer.Snapshot s = b.take(false, 2000);
		assertEquals(2, s.events().size());
		assertEquals(4, s.events().get(0).count());
		assertEquals(1000, s.events().get(0).t());
		// взятое в пачку уже не растёт: повтор — новая запись
		b.addEvent(1003, "violation", 1, "m", List.of("a.B.c:1"), "minecraft:zombie", "minecraft:overworld", 1, 2);
		assertEquals(3, b.eventCount());
	}

	@Test
	void bufferCursorMovesOnlyOnCommit() {
		DebugBuffer b = new DebugBuffer(0, 30_000);
		b.addSummary(summary(1000));
		b.addEvent(1000, "other", 1, "a", List.of(), null, null, null, null);
		DebugBuffer.Snapshot s1 = b.take(false, 1500);
		assertEquals(1, s1.summaries().size());
		// не отправилось — следующая пачка несёт то же и новое
		b.addSummary(summary(2000));
		DebugBuffer.Snapshot s2 = b.take(false, 2500);
		assertEquals(2, s2.summaries().size());
		assertEquals(1, s2.events().size());
		b.commit(s2);
		b.addSummary(summary(3000));
		DebugBuffer.Snapshot s3 = b.take(false, 3500);
		assertEquals(1, s3.summaries().size());
		assertEquals(3000, s3.summaries().get(0).t());
		assertEquals(0, s3.events().size());
		// пачка сбоя — весь буфер
		DebugBuffer.Snapshot full = b.take(true, 3500);
		assertEquals(3, full.summaries().size());
		assertEquals(1, full.events().size());
	}

	@Test
	void bufferKeepsTenMinutesAndCapsEvents() {
		DebugBuffer b = new DebugBuffer(0, 30_000);
		long t0 = 1_000_000;
		for (int i = 0; i <= 40; i++) b.addSummary(summary(t0 + i * 30_000L));
		// 20 минут сводок, держим 10 минут (и предел по числу)
		DebugBuffer.Snapshot s = b.take(true, t0 + 40 * 30_000L);
		assertTrue(s.summaries().size() <= 22, "сводок " + s.summaries().size());
		assertTrue(s.summaries().get(0).t() >= t0 + 40 * 30_000L - DebugBuffer.RETENTION_MIN_MILLIS);
		for (int i = 0; i < DebugBuffer.MAX_EVENTS + 50; i++) b.addEvent(t0 + 40 * 30_000L, "other", 1, "e" + i, List.of(), null, null, null, null);
		assertEquals(DebugBuffer.MAX_EVENTS, b.eventCount());
		// старые события выпали, новые остались
		List<DebugBuffer.Event> es = b.take(true, t0 + 40 * 30_000L).events();
		assertEquals("e" + (DebugBuffer.MAX_EVENTS + 49), es.get(es.size() - 1).msg());
		assertEquals("e50", es.get(0).msg());
	}

	private static DebugBuffer.Summary summary(long t) {
		return new DebugBuffer.Summary(t, 600, 30, 40, 50, 60, Map.of("entities", 12.5), 10, 1000, 7,
			new DebugBuffer.HotArea("minecraft:overworld", 3, -2, 8.25));
	}

	// ---- сводка тика ----

	@Test
	void tickStatsPercentilesPhasesAndHotArea() {
		TickStats st = new TickStats();
		assertNull(st.close(1));
		for (int i = 1; i <= 100; i++) {
			st.phase(TickStats.Phase.ENTITIES, i * 100_000L);
			st.phase(TickStats.Phase.ENTITIES, i * 100_000L); // второй мир
			st.areas(i);
			st.counts(10 * i, i % 7);
			st.tick(i * 1_000_000L);
		}
		st.hot("minecraft:overworld", ((long) 5 << 32) | (-7 & 0xFFFFFFFFL), 9_000_000L);
		st.hot("minecraft:the_nether", 1, 1_000_000L);
		DebugBuffer.Summary s = st.close(12345);
		assertEquals(12345, s.t());
		assertEquals(100, s.ticks());
		assertEquals(50.0, s.med());
		assertEquals(95.0, s.p95());
		assertEquals(99.0, s.p99());
		assertEquals(100.0, s.max());
		assertEquals(Set.of("entities"), s.phases().keySet());
		assertEquals(10.0, s.phases().get("entities"));
		assertEquals(Integer.valueOf(50), s.areas());
		assertEquals(500, s.entities());
		assertEquals(3, s.players());
		assertEquals(new DebugBuffer.HotArea("minecraft:overworld", 5, -7, 9.0), s.hotArea());
		// промежуток обнулён
		assertNull(st.close(2));
	}

	@Test
	void tickStatsWithoutAreaPhaseAsInStatsOnly() {
		// режим «только статистика»: фаз и областей нет — фазы пустые, areas и hotArea null; тик, сущности, игроки — те же
		TickStats st = new TickStats();
		for (int i = 1; i <= 9; i++) {
			st.counts(100 + i, 2);
			st.tick(i * 2_000_000L);
		}
		DebugBuffer.Summary s = st.close(1);
		assertEquals(9, s.ticks());
		assertEquals(10.0, s.med());
		assertEquals(18.0, s.max());
		assertTrue(s.phases().isEmpty());
		assertNull(s.areas());
		assertNull(s.hotArea());
		assertEquals(105, s.entities());
		assertEquals(2, s.players());
		JsonObject j = DebugBatch.summary(s);
		assertEquals(Set.of("t", "ticks", "mspt", "phases", "areas", "entities", "players", "hotArea"), j.keySet());
		assertTrue(j.get("areas").isJsonNull());
		assertTrue(j.get("hotArea").isJsonNull());
		assertEquals(0, j.getAsJsonObject("phases").size());
		// следующий промежуток с фазой областей — areas снова число; без counts в тике — сущностей 0
		st.areas(4);
		st.tick(1_000_000L);
		DebugBuffer.Summary s2 = st.close(2);
		assertEquals(Integer.valueOf(4), s2.areas());
		assertEquals(0, s2.entities());
	}

	@Test
	void staticCarriesStatsOnlyFlag() {
		assertFalse(DebugStatic.json(base(), null).get("statsOnly").getAsBoolean());
		DebugStatic.Base b = base();
		ThreadsConfig so = ThreadsConfig.parse("{\"statsOnly\":true}").config();
		DebugStatic.Base on = new DebugStatic.Base(b.modVersion(), b.game(), b.fabricLoader(), b.fabricApi(), b.mods(),
			so.toJson(), b.cpus(), b.heapMaxBytes(), b.jvmArgs(), so.statsOnly());
		JsonObject s = DebugStatic.json(on, "fabric");
		assertTrue(s.get("statsOnly").getAsBoolean());
		assertTrue(s.getAsJsonObject("config").get("statsOnly").getAsBoolean());
		assertFalse(s.getAsJsonObject("config").getAsJsonObject("stages").get("entities").getAsBoolean());
	}

	// ---- формат ----

	@Test
	void batchMatchesSchemaV1() {
		DebugBuffer.Event e = new DebugBuffer.Event(5, "violation", 2, "soft: m", List.of("n.m.X.y:1"), "minecraft:zombie",
			"minecraft:overworld", 1, -1);
		DebugBuffer.Event bare = new DebugBuffer.Event(6, "other", 1, "x", List.of(), null, null, null, null);
		JsonObject o = JsonParser.parseString(DebugBatch.toJsonString(DebugBatch.json("crash", "friend-1", "uuid", 7, 99,
			null, List.of(summary(4)), List.of(e, bare)))).getAsJsonObject();
		assertEquals(Set.of("schema", "kind", "server", "instance", "seq", "sentAt", "static", "summaries", "events"), o.keySet());
		assertEquals(1, o.get("schema").getAsInt());
		assertEquals("crash", o.get("kind").getAsString());
		assertEquals("friend-1", o.get("server").getAsString());
		assertEquals(7, o.get("seq").getAsLong());
		assertEquals(99, o.get("sentAt").getAsLong());
		assertTrue(o.get("static").isJsonNull());
		JsonObject s = o.getAsJsonArray("summaries").get(0).getAsJsonObject();
		assertEquals(Set.of("t", "ticks", "mspt", "phases", "areas", "entities", "players", "hotArea"), s.keySet());
		assertEquals(7, s.get("players").getAsInt());
		assertEquals(Set.of("med", "p95", "p99", "max"), s.getAsJsonObject("mspt").keySet());
		assertEquals(12.5, s.getAsJsonObject("phases").get("entities").getAsDouble());
		assertEquals(Set.of("dim", "ax", "az", "ms"), s.getAsJsonObject("hotArea").keySet());
		assertEquals(-2, s.getAsJsonObject("hotArea").get("az").getAsInt());
		JsonArray es = o.getAsJsonArray("events");
		JsonObject ev = es.get(0).getAsJsonObject();
		assertEquals(Set.of("t", "type", "count", "msg", "stack", "entity", "dim", "ax", "az"), ev.keySet());
		assertEquals(2, ev.get("count").getAsLong());
		assertEquals("n.m.X.y:1", ev.getAsJsonArray("stack").get(0).getAsString());
		JsonObject b = es.get(1).getAsJsonObject();
		assertEquals(Set.of("t", "type", "count", "msg", "stack", "entity", "dim", "ax", "az"), b.keySet());
		assertTrue(b.get("entity").isJsonNull() && b.get("ax").isJsonNull());
		assertEquals(0, b.getAsJsonArray("stack").size());
	}

	@Test
	void batchIsTrimmedFromOldestSummaries() throws Exception {
		List<DebugBuffer.Summary> ss = new ArrayList<>();
		for (int i = 0; i < 200; i++) ss.add(summary(i));
		List<DebugBuffer.Event> es = List.of(new DebugBuffer.Event(1, "other", 1, "важное", List.of(), null, null, null, null));
		DebugBatch.Encoded all = DebugBatch.encode("batch", "s", "i", 0, 0, null, ss, es, DebugBatch.LIMIT_BYTES);
		assertEquals(200, all.summaries());
		int limit = all.gzip().length / 3;
		DebugBatch.Encoded cut = DebugBatch.encode("batch", "s", "i", 0, 0, null, ss, es, limit);
		assertTrue(cut.gzip().length <= limit);
		assertTrue(cut.summaries() < 200 && cut.summaries() > 0);
		assertEquals(1, cut.events());
		JsonObject o = JsonParser.parseString(new String(new GZIPInputStream(new ByteArrayInputStream(cut.gzip())).readAllBytes(),
			StandardCharsets.UTF_8)).getAsJsonObject();
		JsonArray kept = o.getAsJsonArray("summaries");
		// остались самые новые
		assertEquals(199, kept.get(kept.size() - 1).getAsJsonObject().get("t").getAsLong());
	}

	// ---- тексты ----

	@Test
	void scrubRemovesNamesIdsAddressesAndCoordinates() {
		String s = DebugText.scrub("ServerPlayer['Steve'/123, l='ServerLevel[world]', x=100.50, y=64.00, z=-2000.25] "
			+ "uuid 123e4567-e89b-12d3-a456-426614174000 from 192.168.0.12:25565 в чанке 25,-14, замок 3×3, шаг 0");
		assertFalse(s.contains("Steve"), s);
		assertFalse(s.contains("123e4567"), s);
		assertFalse(s.contains("192.168"), s);
		assertFalse(s.contains("100.50") || s.contains("2000") || s.contains("25,") || s.contains("14"), s);
		assertTrue(s.contains("3×3") && s.contains("шаг 0"), s);
		assertTrue(DebugText.scrub("x".repeat(1000)).length() <= DebugText.MAX_MSG);
	}

	@Test
	void stackIsCompactedAndCapped() {
		Throwable t = deep(60);
		List<String> st = DebugText.stack(t);
		assertTrue(st.size() <= DebugText.MAX_FRAMES, st.toString());
		assertTrue(st.get(0).startsWith("p.r.m.t.d.DebugReportTest.deep:"), st.get(0));
		// рекурсия — одной строкой со счётчиком
		assertTrue(st.stream().anyMatch(f -> f.startsWith("×")), st.toString());
		assertEquals("n.m.w.e.Mob", DebugText.abbreviate("net.minecraft.world.entity.Mob"));
		assertEquals("n.m.w.e.Mob.tick:12", DebugText.compactText("net.minecraft.world.entity.Mob.tick(Mob.java:12)"));
		List<String> r = DebugText.stackFromReport("в работе областей: 1\nrozb-threads-area-0 — область 3,-2, RUNNABLE\n"
			+ "\tat java.base/java.lang.Thread.sleep(Thread.java:500)\n\tat net.minecraft.world.entity.Mob.tick(Mob.java:12)\n");
		assertEquals(List.of("thread rozb-threads-area-0", "j.l.Thread.sleep:500", "n.m.w.e.Mob.tick:12"), r);
		assertTrue(DebugText.throwable(new IllegalStateException("a", new NullPointerException("у 'Steve' 12345")))
			.startsWith("IllegalStateException ← NullPointerException: "));
	}

	private static Throwable deep(int n) {
		return n == 0 ? new IllegalStateException("x") : deep(n - 1);
	}

	@Test
	void staticHasVersionsModsBrandAndNoSecretsNoMotd() {
		JsonObject s = DebugStatic.json(base(), "fabric" + "x".repeat(600));
		assertEquals("0.1.0+abc1234", s.get("modVersion").getAsString());
		assertEquals("26.3", s.get("game").getAsString());
		assertEquals(8, s.get("cpus").getAsInt());
		assertEquals(4096, s.get("heapMaxMb").getAsLong());
		assertEquals(2, s.getAsJsonArray("mods").size());
		assertTrue(s.getAsJsonObject("config").has("stages"));
		List<String> args = new ArrayList<>();
		for (JsonElement e : s.getAsJsonArray("jvmArgs")) args.add(e.getAsString());
		assertEquals(List.of("-Xmx4G", "-XX:+UseG1GC"), args);
		assertTrue(s.get("brand").getAsString().startsWith("fabricx"));
		assertTrue(s.get("brand").getAsString().length() <= DebugText.MAX_STATIC);
		// : MOTD (там бывают название и адрес сервера) не отправляется
		assertFalse(s.has("motd"));
		assertFalse(s.has("motdPlain"));
		// в static нет ничего про игроков и адреса: только перечисленные поля
		assertEquals(java.util.Set.of("modVersion", "statsOnly", "game", "fabricLoader", "fabricApi", "java", "os", "cpus",
			"heapMaxMb", "jvmArgs", "mods", "config", "brand"), s.keySet());
		assertEquals(List.of("-Xmx1G"), DebugStatic.jvmArgs(List.of("-Xmx1G", "-Dapi.KEY=1", "-Djavax.net.ssl.keyStorePassword=x",
			"-Dbot.token=y", "-Dsecret=z")));
	}

	@Test
	void jvmArgsPathsBecomePlaceholderFormKept() {
		List<String> in = List.of(
			"-javaagent:/home/alice/agents/spark-agent.jar",
			"-Xlog:gc*:file=/var/log/mc/gc.log:time,uptime:filecount=5",
			"-Djava.io.tmpdir=/tmp/mc tmp",
			"-javaagent:C:\\Users\\Alice\\Minecraft\\agent.jar",
			"-XX:HeapDumpPath=D:/dumps",
			"-Dlog.dir=\\\\nas\\share\\logs",
			"-Dconf=~/mc/server.properties",
			"-Dother=~bob/x",
			"-agentpath:/opt/yourkit/libyjpagent.so=port=10001,listen=all",
			"-Djava.library.path=/usr/lib:/opt/lib",
			"-Dupdate.url=https://example.org/alice/feed",
			"-Xbootclasspath/a:/srv/boot.jar",
			"-Xmx12G", "-XX:+UseZGC", "-Dfile.encoding=UTF-8", "-Dmixin.debug.export=true",
			"-Xlog:gc*:file=gc.log:time", "-Dname=a/b", "-XX:ErrorFile=./hs_err.log");
		assertEquals(List.of(
			"-javaagent:<path>",
			"-Xlog:gc*:file=<path>:time,uptime:filecount=5",
			"-Djava.io.tmpdir=<path>",
			"-javaagent:<path>",
			"-XX:HeapDumpPath=<path>",
			"-Dlog.dir=<path>",
			"-Dconf=<path>",
			"-Dother=<path>",
			"-agentpath:<path>=port=10001,listen=all",
			"-Djava.library.path=<path>:<path>",
			"-Dupdate.url=<path>",
			"-Xbootclasspath/a:<path>",
			"-Xmx12G", "-XX:+UseZGC", "-Dfile.encoding=UTF-8", "-Dmixin.debug.export=true",
			"-Xlog:gc*:file=gc.log:time", "-Dname=a/b", "-XX:ErrorFile=./hs_err.log"), DebugStatic.jvmArgs(in));
		// в static уходит уже без путей
		DebugStatic.Base b = base();
		JsonObject s = DebugStatic.json(new DebugStatic.Base(b.modVersion(), b.game(), b.fabricLoader(), b.fabricApi(), b.mods(),
			b.config(), b.cpus(), b.heapMaxBytes(), List.of("-Xmx4G", "-javaagent:/home/alice/a.jar"), b.statsOnly()), null);
		List<String> args = new ArrayList<>();
		for (JsonElement e : s.getAsJsonArray("jvmArgs")) args.add(e.getAsString());
		assertEquals(List.of("-Xmx4G", "-javaagent:<path>"), args);
	}

	// ---- отправка на локальный сервер ----

	@Test
	void sendsGzipJsonWithHeadersAndStaticOnceUntilChanged() throws Exception {
		try (Receiver rx = new Receiver()) {
			AtomicLong now = new AtomicLong(1_000_000);
			DebugReporter r = DebugReporter.install(new DebugReporter(cfg(rx.url(), 60), "soft", base(), "0.1.0+abc", now::get, null));
			DebugReporter.serverInfo("fabric");
			r.buffer.addSummary(summary(now.get()));
			DebugReporter.violation("трекер: потерян зритель", 2, null);
			assertTrue(r.sender.sendOnce("batch", false));
			assertEquals(1, rx.got.size());
			Got g = rx.got.get(0);
			assertEquals("gzip", g.header("Content-Encoding"));
			assertEquals("application/json", g.header("Content-Type"));
			assertEquals("rozb-threads/0.1.0+abc", g.header("User-Agent"));
			JsonObject b = g.body();
			assertEquals(1, b.get("schema").getAsInt());
			assertEquals("batch", b.get("kind").getAsString());
			assertEquals("friend-1", b.get("server").getAsString());
			assertEquals(r.sender.instance(), b.get("instance").getAsString());
			assertEquals(0, b.get("seq").getAsLong());
			assertEquals("fabric", b.getAsJsonObject("static").get("brand").getAsString());
			assertFalse(b.getAsJsonObject("static").has("motd"));
			assertEquals(1, b.getAsJsonArray("summaries").size());
			JsonObject ev = b.getAsJsonArray("events").get(0).getAsJsonObject();
			assertEquals("violation", ev.get("type").getAsString());
			assertEquals(2, ev.get("count").getAsLong());
			assertEquals("soft: трекер: потерян зритель", ev.get("msg").getAsString());

			// второй раз static не повторяется, уже отправленное — тоже
			assertTrue(r.sender.sendOnce("batch", false));
			JsonObject b2 = rx.got.get(1).body();
			assertEquals(1, b2.get("seq").getAsLong());
			assertTrue(b2.get("static").isJsonNull());
			assertEquals(0, b2.getAsJsonArray("summaries").size());
			assertEquals(0, b2.getAsJsonArray("events").size());

			// brand тот же — static не повторяется; сменился — static снова
			DebugReporter.serverInfo("fabric");
			assertTrue(r.sender.sendOnce("batch", false));
			assertTrue(rx.got.get(2).body().get("static").isJsonNull());
			DebugReporter.serverInfo("Paper");
			assertTrue(r.sender.sendOnce("batch", false));
			assertEquals("Paper", rx.got.get(3).body().getAsJsonObject("static").get("brand").getAsString());
		}
	}

	@Test
	void failedSendKeepsDataForNextBatch() throws Exception {
		try (Receiver rx = new Receiver()) {
			AtomicLong now = new AtomicLong(1_000_000);
			DebugReporter r = DebugReporter.install(new DebugReporter(cfg(rx.url(), 60), "soft", base(), "v", now::get, null));
			DebugReporter.other("первое", 1);
			rx.code.set(500);
			assertFalse(r.sender.sendOnce("batch", false));
			assertEquals(1, r.sender.failedCount());
			rx.code.set(200);
			DebugReporter.other("второе", 1);
			assertTrue(r.sender.sendOnce("batch", false));
			JsonObject b = rx.got.get(1).body();
			// static не дошёл в первый раз — идёт снова; события — оба
			assertFalse(b.get("static").isJsonNull());
			assertEquals(2, b.getAsJsonArray("events").size());
			assertEquals(1, b.get("seq").getAsLong());
		}
	}

	@Test
	void networkErrorDoesNotThrow() {
		// порт, который никто не слушает: отправка не удаётся, но не бросает
		DebugReporter r = DebugReporter.install(new DebugReporter(cfg("http://127.0.0.1:1/api/report", 60), "soft", base(), "v",
			System::currentTimeMillis, null));
		DebugReporter.other("x", 1);
		assertFalse(r.sender.sendOnce("batch", false));
		assertEquals(1, r.buffer.take(false, System.currentTimeMillis()).events().size());
	}

	@Test
	void failureSendsCrashWithFullBufferAndStopSendsFinal() throws Exception {
		try (Receiver rx = new Receiver()) {
			DebugReporter r = DebugReporter.start(cfg(rx.url(), 3600), "strict", base(), "v", null);
			assertNotNull(r);
			assertTrue(DebugReporter.on());
			r.buffer.addSummary(summary(System.currentTimeMillis()));
			r.buffer.commit(r.buffer.take(false, System.currentTimeMillis())); // как будто уже ушло обычной пачкой
			DebugReporter.failure("poolException", "фаза трекера: ошибка в шаге 'Steve' 12345", new IllegalStateException("x"),
				null, ((long) 4 << 32) | 9L);
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
			while (rx.got.isEmpty() && System.nanoTime() < deadline) Thread.sleep(20);
			assertEquals(1, rx.got.size());
			JsonObject crash = rx.got.get(0).body();
			assertEquals("crash", crash.get("kind").getAsString());
			// весь буфер, включая уже отправленную сводку
			assertEquals(1, crash.getAsJsonArray("summaries").size());
			JsonObject ev = crash.getAsJsonArray("events").get(0).getAsJsonObject();
			assertEquals("poolException", ev.get("type").getAsString());
			assertEquals(4, ev.get("ax").getAsInt());
			assertEquals(9, ev.get("az").getAsInt());
			assertFalse(ev.get("msg").getAsString().contains("Steve"));
			assertTrue(ev.getAsJsonArray("stack").size() > 0);

			DebugReporter.stop();
			assertFalse(DebugReporter.on());
			assertEquals(2, rx.got.size());
			JsonObject stop = rx.got.get(1).body();
			assertEquals("stop", stop.get("kind").getAsString());
			assertEquals(1, stop.get("seq").getAsLong());
			assertTrue(Thread.getAllStackTraces().keySet().stream().noneMatch(t -> t.getName().equals("rozb-threads-debug-report")));
		}
	}

	@Test
	void tickHooksCloseSummaryAndAreaViolationHasAreaAndEntity() throws Exception {
		AtomicLong now = new AtomicLong(1_000_000);
		DebugReporter r = DebugReporter.install(new DebugReporter(cfg("http://127.0.0.1:1/x", 60), "soft", base(), "v", now::get, null));
		DebugReporter.entityNames(t -> "minecraft:" + t);
		for (int i = 0; i < 10; i++) {
			DebugReporter.tickStart();
			DebugReporter.phase(TickStats.Phase.TRACKER, 2_000_000);
			assertFalse(DebugReporter.tickEnd());
		}
		now.addAndGet(DebugReporter.SUMMARY_MILLIS);
		DebugReporter.tickStart();
		assertTrue(DebugReporter.tickEnd());
		DebugReporter.phaseDim("minecraft:overworld");
		DebugReporter.areaViolation("чтение чанка вне своего замка 3×3", ((long) -3 << 32) | (5 & 0xFFFFFFFFL), "zombie",
			new IllegalStateException());
		DebugBuffer.Snapshot s = r.buffer.take(true, now.get());
		assertEquals(1, s.summaries().size());
		assertEquals(11, s.summaries().get(0).ticks());
		assertEquals(2.0, s.summaries().get(0).phases().get("tracker"));
		DebugBuffer.Event e = s.events().get(0);
		assertEquals("minecraft:zombie", e.entity());
		assertEquals("minecraft:overworld", e.dim());
		assertEquals(-3, e.ax());
		assertEquals(5, e.az());
		assertTrue(e.msg().startsWith("soft: чтение чанка"));
	}

	@Test
	void gcStatsInSummaryAndBatch() {
		TickStats st = new TickStats(() -> new DebugBuffer.Gc(4, 37));
		st.tick(10_000_000L);
		DebugBuffer.Summary s = st.close(1000);
		assertEquals(new DebugBuffer.Gc(4, 37), s.gc());
		JsonObject j = DebugBatch.summary(s);
		assertTrue(j.has("gc"));
		assertEquals(4, j.getAsJsonObject("gc").get("count").getAsLong());
		assertEquals(37, j.getAsJsonObject("gc").get("ms").getAsLong());
	}

	@Test
	void staticCarriesActiveStagesAcrossBrandChanges() throws Exception {
		try (Receiver rx = new Receiver()) {
			AtomicLong now = new AtomicLong(1_000_000);
			DebugReporter r = DebugReporter.install(new DebugReporter(cfg(rx.url(), 60), "soft", base(), "v", now::get, null));
			Map<String, Boolean> stages = new java.util.LinkedHashMap<>();
			stages.put("entities", true);
			stages.put("tracker", false);
			stages.put("vmp", false);
			DebugReporter.serverInfo("fabric", stages);
			assertTrue(r.sender.sendOnce("batch", false));
			JsonObject st1 = rx.got.get(0).body().getAsJsonObject("static");
			assertTrue(st1.getAsJsonObject("activeStages").get("entities").getAsBoolean());
			assertFalse(st1.getAsJsonObject("activeStages").get("tracker").getAsBoolean());
			assertFalse(st1.getAsJsonObject("activeStages").get("vmp").getAsBoolean());
			// смена brand сохраняет activeStages
			DebugReporter.serverInfo("Paper");
			assertTrue(r.sender.sendOnce("batch", false));
			JsonObject st2 = rx.got.get(1).body().getAsJsonObject("static");
			assertEquals("Paper", st2.get("brand").getAsString());
			assertTrue(st2.getAsJsonObject("activeStages").get("entities").getAsBoolean());
		}
	}

	@Test
	void slowTickCapturesStackWithContextAndCooldown() {
		AtomicLong nowMs = new AtomicLong(1_000_000L);
		AtomicLong nowNs = new AtomicLong(10_000_000_000L);
		DebugReporter r = DebugReporter.install(new DebugReporter(cfg("http://127.0.0.1:1/x", 60), "soft", base(), "v",
			nowMs::get, nowNs::get, null));
		// с контекстом autoSave порог 2 с: 1.5 с ещё тишина, 2.5 с -> slowTick с (autoSave)
		DebugReporter.stallContext(() -> "autoSave");
		DebugReporter.tickStart();
		nowNs.addAndGet(1_500_000_000L);
		r.checkStall();
		assertEquals(0, r.buffer.eventCount());
		nowNs.addAndGet(1_000_000_000L);
		r.checkStall();
		assertEquals(1, r.buffer.eventCount());
		// повторная проверка на том же тике не дублирует
		nowNs.addAndGet(4_000_000_000L);
		r.checkStall();
		assertEquals(1, r.buffer.eventCount());
		DebugReporter.tickEnd();
		// новый долгий тик раньше cooldown 60 с не шлёт ещё снимок
		nowMs.addAndGet(30_000L);
		DebugReporter.tickStart();
		nowNs.addAndGet(6_000_000_000L);
		r.checkStall();
		assertEquals(1, r.buffer.eventCount());
		DebugReporter.tickEnd();
		// после cooldown 60 с без контекста порог 500 мс: 400 мс не срабатывает, ещё 200 мс (всего 600 мс) снимает
		nowMs.addAndGet(40_000L);
		DebugReporter.stallContext(() -> null);
		DebugReporter.tickStart();
		nowNs.addAndGet(400_000_000L);
		r.checkStall();
		assertEquals(1, r.buffer.eventCount());
		nowNs.addAndGet(200_000_000L);
		r.checkStall();
		DebugBuffer.Snapshot snap = r.buffer.take(true, nowMs.get());
		assertEquals(2, snap.events().size());
		DebugBuffer.Event e1 = snap.events().get(0);
		assertEquals("slowTick", e1.type());
		assertTrue(e1.msg().contains("дольше 2 с (autoSave)"), e1.msg());
		assertFalse(e1.stack().isEmpty());
		DebugBuffer.Event e2 = snap.events().get(1);
		assertEquals("slowTick", e2.type());
		assertTrue(e2.msg().contains("дольше 500 мс"), e2.msg());
		assertFalse(e2.msg().contains("autoSave"), e2.msg());
	}

	@Test
	void slowTickUsesConfiguredThresholdAndCapturesBusyWorker() throws Exception {
		AtomicLong nowMs = new AtomicLong(1_000_000L);
		AtomicLong nowNs = new AtomicLong(10_000_000_000L);
		ThreadsConfig.DebugReport c = new ThreadsConfig.DebugReport(true, "friend-1", "http://127.0.0.1:1/x", 60, false,
			ThreadsConfig.DebugReport.SPOOL_MB_DEFAULT, ThreadsConfig.DebugReport.SPOOL_DAYS_DEFAULT, 300,
			ThreadsConfig.DebugReport.SLOW_AUTOSAVE_MS_DEFAULT);
		DebugReporter r = DebugReporter.install(new DebugReporter(c, "soft", base(), "v", nowMs::get, nowNs::get, null));
		DebugReporter.stallContext(() -> null);
		java.util.concurrent.atomic.AtomicBoolean stop = new java.util.concurrent.atomic.AtomicBoolean();
		Thread worker = new Thread(() -> {
			long x = 0;
			while (!stop.get()) x += System.nanoTime() & 1;
			if (x < 0) System.out.println(x);
		}, "rozb-threads-test-worker");
		worker.setDaemon(true);
		worker.start();
		try {
			Thread.sleep(100);
			DebugReporter.tickStart();
			// порог 300 мс из конфига: 200 мс тихо, 400 мс — снимок главного потока и занятого рабочего потока
			nowNs.addAndGet(200_000_000L);
			r.checkStall();
			assertEquals(0, r.buffer.eventCount());
			nowNs.addAndGet(200_000_000L);
			r.checkStall();
			DebugBuffer.Snapshot snap = r.buffer.take(true, nowMs.get());
			assertEquals(2, snap.events().size(), snap.events().toString());
			assertTrue(snap.events().get(0).msg().contains("дольше 300 мс"), snap.events().get(0).msg());
			DebugBuffer.Event w = snap.events().get(1);
			assertEquals("slowTick", w.type());
			assertTrue(w.msg().contains("рабочий поток"), w.msg());
			assertFalse(w.stack().isEmpty());
		} finally {
			stop.set(true);
			worker.join(2000);
			DebugReporter.tickEnd();
		}
	}

	@Test
	void pauseCollectorFilterExcludesConcurrentAndCycles() {
		assertTrue(TickStats.isPauseCollector("ZGC Minor Pauses"));
		assertTrue(TickStats.isPauseCollector("ZGC Major Pauses"));
		assertTrue(TickStats.isPauseCollector("G1 Young Generation"));
		assertTrue(TickStats.isPauseCollector("G1 Old Generation"));
		assertFalse(TickStats.isPauseCollector("ZGC Minor Cycles"));
		assertFalse(TickStats.isPauseCollector("ZGC Major Cycles"));
		assertFalse(TickStats.isPauseCollector("Shenandoah Cycles"));
		assertFalse(TickStats.isPauseCollector("G1 Concurrent GC"));
	}

	@Test
	void autosaveEventRecorded() {
		AtomicLong now = new AtomicLong(1_000_000L);
		DebugReporter r = DebugReporter.install(new DebugReporter(cfg("http://127.0.0.1:1/x", 60), "soft", base(), "v", now::get, null));
		DebugReporter.autosave("плановое: всего 420 мс (players 100, levelData 20, chunks 10 [startSpread 3], entities 250, other 40; чанков 500, миров 2)");
		DebugBuffer.Snapshot snap = r.buffer.take(true, now.get());
		assertEquals(1, snap.events().size());
		assertEquals("autosave", snap.events().get(0).type());
		assertTrue(snap.events().get(0).msg().contains("420 мс"));
	}

	@Test
	void entityProfileEventPreservesLabelsAndNumbers() {
		AtomicLong now = new AtomicLong(1_000_000L);
		DebugReporter r = DebugReporter.install(new DebugReporter(cfg("http://127.0.0.1:1/x", 60), "soft", base(), "v", now::get, null));
		String msg = "areas (12.4 cpu-мс/тик, 840 шт): villager 412/8.2мс (66%); zombie 180/2.1мс (17%)";
		DebugReporter.entityProfile(msg);
		assertEquals(60_000L, DebugReporter.periodMillis());
		assertEquals(now.get(), DebugReporter.clockMillis());
		DebugBuffer.Snapshot snap = r.buffer.take(true, now.get());
		assertEquals(1, snap.events().size());
		assertEquals("entityProfile", snap.events().get(0).type());
		assertEquals(1L, snap.events().get(0).count());
		assertEquals(msg, snap.events().get(0).msg());
	}

	@Test
	void idleTopFrameFilterMatchesJava25WaitParkSleepAndKeepsRealWork() {
		assertTrue(WorkerStacks.isIdleTopFrame(new StackTraceElement("java.lang.Object", "wait", "Object.java", 389)));
		assertTrue(WorkerStacks.isIdleTopFrame(new StackTraceElement("java.lang.Object", "wait0", "Object.java", -2)));
		assertTrue(WorkerStacks.isIdleTopFrame(new StackTraceElement("jdk.internal.misc.Unsafe", "park", "Unsafe.java", -2)));
		assertTrue(WorkerStacks.isIdleTopFrame(new StackTraceElement("sun.misc.Unsafe", "park", "Unsafe.java", 0)));
		assertTrue(WorkerStacks.isIdleTopFrame(new StackTraceElement("java.util.concurrent.locks.LockSupport", "parkNanos", "LockSupport.java", 271)));
		assertTrue(WorkerStacks.isIdleTopFrame(new StackTraceElement("java.util.concurrent.locks.LockSupport", "parkUntil", "LockSupport.java", 441)));
		assertTrue(WorkerStacks.isIdleTopFrame(new StackTraceElement("java.lang.Thread", "sleep", "Thread.java", 509)));
		assertTrue(WorkerStacks.isIdleTopFrame(new StackTraceElement("java.lang.Thread", "sleep0", "Thread.java", -2)));
		assertTrue(WorkerStacks.isIdleTopFrame(new StackTraceElement("java.lang.Thread", "sleepNanos0", "Thread.java", -2)));

		assertFalse(WorkerStacks.isIdleTopFrame(null));
		assertFalse(WorkerStacks.isIdleTopFrame(new StackTraceElement("pw.rozb.mc.threads.area.AreaPhase", "loop", "AreaPhase.java", 610)));
		assertFalse(WorkerStacks.isIdleTopFrame(new StackTraceElement("net.minecraft.world.level.NaturalSpawner", "spawnForChunk", "NaturalSpawner.java", 212)));
		assertFalse(WorkerStacks.isIdleTopFrame(new StackTraceElement("com.example.Custom", "wait", "Custom.java", 10)));
		assertFalse(WorkerStacks.isIdleTopFrame(new StackTraceElement("com.example.Custom", "sleep", "Custom.java", 12)));
	}

	@Test
	void busyWorkersSkipsWaitingWorkerThread() throws Exception {
		Object monitor = new Object();
		java.util.concurrent.atomic.AtomicBoolean done = new java.util.concurrent.atomic.AtomicBoolean();
		Thread waiting = new Thread(() -> {
			synchronized (monitor) {
				while (!done.get()) {
					try {
						monitor.wait();
					} catch (InterruptedException ignored) {
					}
				}
			}
		}, "rozb-threads-test-waiting");
		waiting.setDaemon(true);
		waiting.start();
		try {
			long deadline = System.currentTimeMillis() + 2000L;
			while (waiting.getState() != Thread.State.WAITING && System.currentTimeMillis() < deadline) {
				Thread.sleep(5);
			}
			assertEquals(Thread.State.WAITING, waiting.getState());
			assertTrue(WorkerStacks.busyWorkers(10).stream()
				.noneMatch(e -> "rozb-threads-test-waiting".equals(e.getKey().getName())));
		} finally {
			synchronized (monitor) {
				done.set(true);
				monitor.notifyAll();
			}
			waiting.join(2000);
		}
	}

	@Test
	void workerStacksLabelsAndExcludesStatus() {
		assertEquals("рабочий поток областей занят дольше порога: ", WorkerStacks.label("rozb-threads-area-1"));
		assertEquals("рабочий поток трекера занят дольше порога: ", WorkerStacks.label("rozb-threads-tracker-0"));
		assertEquals("фоновый поток I/O занят дольше порога: ", WorkerStacks.label("rozb-threads-autosave-io"));
		assertEquals("фоновый поток I/O занят дольше порога: ", WorkerStacks.label("rozb-threads-invrestore-io"));
		assertEquals("рабочий поток мода занят дольше порога: ", WorkerStacks.label("rozb-threads-test-worker"));
		assertTrue(WorkerStacks.isIo("rozb-threads-autosave-io"));
		assertTrue(WorkerStacks.isIo("rozb-threads-invrestore-io"));
		assertFalse(WorkerStacks.isIo("rozb-threads-area-1"));
		assertTrue(WorkerStacks.isExcluded("rozb-threads-status"));
		assertFalse(WorkerStacks.isExcluded("rozb-threads-area-1"));
	}

	@Test
	void busyWorkersPrioritizesComputeOverIoAndSkipsStatus() throws Exception {
		java.util.concurrent.atomic.AtomicBoolean stop = new java.util.concurrent.atomic.AtomicBoolean();
		java.util.function.Function<String, Thread> spawn = name -> {
			Thread t = new Thread(() -> {
				long x = 0;
				while (!stop.get()) x += System.nanoTime() & 1;
				if (x < 0) System.out.println(x);
			}, name);
			t.setDaemon(true);
			t.start();
			return t;
		};
		java.util.List<Thread> threads = java.util.List.of(
			spawn.apply("rozb-threads-status"),
			spawn.apply("rozb-threads-autosave-io"),
			spawn.apply("rozb-threads-invrestore-io"),
			spawn.apply("rozb-threads-area-91"),
			spawn.apply("rozb-threads-tracker-92")
		);
		try {
			Thread.sleep(100);
			var picked = WorkerStacks.busyWorkers(2, 1);
			java.util.List<String> names = picked.stream().map(e -> e.getKey().getName()).toList();
			assertEquals(3, names.size(), names.toString());
			assertFalse(names.contains("rozb-threads-status"), names.toString());
			assertTrue(names.subList(0, 2).contains("rozb-threads-area-91"), names.toString());
			assertTrue(names.subList(0, 2).contains("rozb-threads-tracker-92"), names.toString());
			assertTrue(WorkerStacks.isIo(names.get(2)), names.toString());
		} finally {
			stop.set(true);
			for (Thread t : threads) t.join(2000);
		}
	}

	@Test
	void checkStallIgnoresIdleStateEvenWithZeroClock() {
		AtomicLong nowMs = new AtomicLong(1_000_000L);
		AtomicLong nowNs = new AtomicLong(0L);
		DebugReporter r = DebugReporter.install(new DebugReporter(cfg("http://127.0.0.1:1/x", 60), "soft", base(), "v",
			nowMs::get, nowNs::get, null));
		nowNs.set(60_000_000_000L);
		r.checkStall();
		assertEquals(0, r.buffer.eventCount());

		nowNs.set(0L);
		DebugReporter.tickStart();
		nowNs.set(1_000_000_000L);
		r.checkStall();
		assertEquals(1, r.buffer.eventCount());
		assertTrue(DebugReporter.tickEnd() || true);
		nowNs.set(120_000_000_000L);
		r.checkStall();
		assertEquals(1, r.buffer.eventCount());
	}
}
