package pw.rozb.mc.threads;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Режим «только статистика» ({@code "statsOnly": true}): разбор ключа, «всё выключено, кроме debugReport», решение загрузчика миксинов. */
class StatsOnlyTest {
	/** Всё, что можно включить, включено; плюс ключ и отладочная отправка. */
	private static final String EVERYTHING_ON = """
		{"statsOnly": true,
		 "stages": {"cheap": {"createStateCache": true, "axiomPermCache": true, "invRestoreCache": true, "ledgerFastLog": true}, "tracker": true, "entities": true, "blocks": true},
		 "areaSizeChunks": 16, "poolThreads": 3, "violationMode": "strict", "createStateCachePeriodTicks": 5,
		 "mainThreadEntities": ["minecraft:villager"], "markedMods": ["lithium"], "trackerMode": "sequential",
		 "trackerPool": true, "areaChunkCache": true, "fastLayouts": true, "spawnCapSkip": true,
		 "areaOrderByTime": true, "fixes": {"vmpGhostViewers": true, "vmpFarSync": true},
		 "autosave": {"spread": true, "spreadSeconds": 60}, "dryRun": true,
		 "debugReport": {"enabled": true, "serverName": "friend-srv", "periodSeconds": 120}}""";

	@Test
	void keyIsOffByDefaultAndWrittenToDefaultsFile() {
		assertFalse(ThreadsConfig.defaults().statsOnly());
		assertFalse(ThreadsConfig.parse("{}").config().statsOnly());
		JsonObject j = ThreadsConfig.defaults().toJson();
		assertTrue(j.has(ThreadsConfig.STATS_ONLY));
		assertFalse(j.get(ThreadsConfig.STATS_ONLY).getAsBoolean());
		// ключ знаком разбору: без предупреждений, true/false переживают запись и чтение
		ThreadsConfig.Result off = ThreadsConfig.parse("{\"statsOnly\":false}");
		assertTrue(off.warnings().isEmpty(), off.warnings().toString());
		assertEquals(ThreadsConfig.defaults(), off.config());
		ThreadsConfig.Result on = ThreadsConfig.parse("{\"statsOnly\":true}");
		assertTrue(on.warnings().isEmpty(), on.warnings().toString());
		assertTrue(on.config().statsOnly());
		assertEquals(on.config(), ThreadsConfig.parse(on.config().toJsonString()).config());
	}

	@Test
	void notBooleanIsWarnedAndOff() {
		for (String v : new String[] {"\"true\"", "1", "null", "{}"}) {
			ThreadsConfig.Result r = ThreadsConfig.parse("{\"statsOnly\":" + v + "}");
			assertFalse(r.config().statsOnly(), v);
			assertEquals(ThreadsConfig.defaults(), r.config(), v);
			assertTrue(r.warnings().stream().anyMatch(w -> w.contains("statsOnly")), r.warnings().toString());
		}
	}

	@Test
	void everythingOffExceptDebugReport() {
		ThreadsConfig.Result r = ThreadsConfig.parse(EVERYTHING_ON);
		assertTrue(r.warnings().isEmpty(), r.warnings().toString());
		ThreadsConfig c = r.config();
		assertTrue(c.statsOnly());
		assertFalse(c.stages().cheap().createStateCache());
		assertFalse(c.stages().cheap().axiomPermCache());
		assertFalse(c.stages().cheap().invRestoreCache());
		assertFalse(c.stages().cheap().ledgerFastLog());
		assertFalse(c.stages().tracker());
		assertFalse(c.stages().entities());
		assertFalse(c.stages().blocks());
		assertFalse(c.trackerPool());
		assertFalse(c.areaChunkCache());
		assertFalse(c.fastLayouts());
		assertFalse(c.spawnCapSkip());
		assertFalse(c.areaOrderByTime());
		assertEquals(ThreadsConfig.Fixes.NONE, c.fixes());
		assertFalse(c.autosave().spread());
		assertFalse(c.autosave().asyncFiles());
		assertTrue(c.mainThreadEntities().isEmpty());
		assertTrue(c.markedMods().isEmpty());
		// числа и режимы — умолчания, не из файла
		ThreadsConfig d = ThreadsConfig.defaults();
		assertEquals(d.areaSizeChunks(), c.areaSizeChunks());
		assertEquals(d.poolThreads(), c.poolThreads());
		assertEquals(d.violationMode(), c.violationMode());
		assertEquals(d.trackerMode(), c.trackerMode());
		// отладочная отправка — как в файле
		assertEquals(new ThreadsConfig.DebugReport(true, "friend-srv", ThreadsConfig.DebugReport.ENDPOINT_DEFAULT, 120, false,
				ThreadsConfig.DebugReport.SPOOL_MB_DEFAULT, ThreadsConfig.DebugReport.SPOOL_DAYS_DEFAULT,
				ThreadsConfig.DebugReport.SLOW_TICK_MS_DEFAULT, ThreadsConfig.DebugReport.SLOW_AUTOSAVE_MS_DEFAULT),
			c.debugReport());
		assertEquals(ThreadsConfig.statsOnlyConfig(c.debugReport()), c);
		// запись и чтение: тот же конфиг
		assertEquals(c, ThreadsConfig.parse(c.toJsonString()).config());
	}

	@Test
	void verboseLogsCoexistsWithStatsOnly() {
		ThreadsConfig.Result r = ThreadsConfig.parse("{\"statsOnly\":true,\"verboseLogs\":true}");
		assertTrue(r.warnings().isEmpty(), r.warnings().toString());
		assertTrue(r.config().statsOnly());
		assertTrue(r.config().verboseLogs());
		assertEquals(r.config(), ThreadsConfig.parse(r.config().toJsonString()).config());
	}

	@Test
	void debugReportFollowsItsOwnSwitch() {
		// отправка выключена по умолчанию (opt-in) — и в этом режиме, ключ её не трогает
		ThreadsConfig c = ThreadsConfig.parse("{\"statsOnly\":true}").config();
		assertEquals(ThreadsConfig.DebugReport.OFF, c.debugReport());
		assertFalse(c.debugReport().enabled());
		// явное включение без имени требует .instance-id (его подставит load)
		ThreadsConfig.Result on = ThreadsConfig.parse("{\"statsOnly\":true,\"debugReport\":{\"enabled\":true}}");
		assertTrue(on.config().debugReport().enabled());
		assertTrue(on.config().debugReport().needsName());
		assertTrue(on.config().statsOnly());
		assertTrue(on.warnings().isEmpty(), on.warnings().toString());
		// явный отказ действует и в этом режиме
		ThreadsConfig.Result off = ThreadsConfig.parse("{\"statsOnly\":true,\"debugReport\":{\"enabled\":false}}");
		assertFalse(off.config().debugReport().enabled());
		assertTrue(off.config().statsOnly());
		assertTrue(off.warnings().isEmpty(), off.warnings().toString());
	}

	@Test
	void warningsAboutOtherKeysStay() {
		// кривые остальные ключи не действуют, но владелец узнаёт о них до того, как снимет statsOnly
		ThreadsConfig.Result r = ThreadsConfig.parse("{\"statsOnly\":true,\"poolThreads\":\"много\",\"странное\":1}");
		assertTrue(r.config().statsOnly());
		assertEquals(2, r.warnings().size(), r.warnings().toString());
	}

	@Test
	void conflictsDoNothingAndKeepTheKey() {
		ThreadsConfig c = ThreadsConfig.parse(EVERYTHING_ON).config();
		ThreadsConflicts.Result r = ThreadsConflicts.apply(c, id -> true);
		assertTrue(r.notes().isEmpty(), r.notes().toString());
		assertEquals(c, r.config());
		// этап 2 не запрошен — и проверка несовместимых модов (Async и т. п.) ничего не пишет
		assertNull(AreaAsyncGuard.conflict(c.stages().entities(), id -> true));
		// а в обычном режиме конфликт сохраняет выключатель как был
		ThreadsConfig full = ThreadsConfig.defaults();
		assertFalse(ThreadsConflicts.apply(full, id -> true).config().statsOnly());
	}

	@Test
	void mixinLoaderAppliesNothing() throws Exception {
		ThreadsConfig c = ThreadsConfig.parse(EVERYTHING_ON).config();
		assertTrue(ThreadsMixinPlugin.blockedByStatsOnly(c));
		assertFalse(ThreadsMixinPlugin.blockedByStatsOnly(ThreadsConfig.defaults()));
		assertFalse(ThreadsMixinPlugin.blockedByStatsOnly(TestConfigs.allOff()));
		// список миксинов мода не пуст: проверка в shouldApplyMixin стоит первой и снимает их все
		try (InputStream in = StatsOnlyTest.class.getResourceAsStream("/rozb_threads.mixins.json")) {
			JsonObject json = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
			assertEquals("pw.rozb.mc.threads.ThreadsMixinPlugin", json.get("plugin").getAsString());
			int n = 0;
			for (JsonElement ignored : json.getAsJsonArray("mixins")) n++;
			assertTrue(n > 50, "миксинов " + n);
			assertFalse(json.has("server") || json.has("client"), "все миксины — в общем списке под плагином");
		}
	}

	@Test
	void firstRunWithoutFileIsNotStatsOnly(@TempDir Path dir) throws Exception {
		// первый запуск: файл пишется с "statsOnly": false — и мод, и загрузчик миксинов видят обычный режим
		Path f = dir.resolve("rozb_threads").resolve("config.json");
		ThreadsConfig mod = ThreadsConfig.load(f).config();
		assertFalse(mod.statsOnly());
		assertTrue(Files.readString(f).contains("\"statsOnly\": false"));
		assertFalse(ThreadsConfig.load(f).config().statsOnly());
		// владелец вписал ключ — следующий запуск в режиме «только статистика»
		Files.writeString(f, Files.readString(f).replace("\"statsOnly\": false", "\"statsOnly\": true"));
		assertTrue(ThreadsConfig.load(f).config().statsOnly());
	}

	@Test
	void threadsCommandSaysStatsOnly() {
		ThreadsConfig c = ThreadsConfig.parse("{\"statsOnly\":true}").config();
		ThreadsStatus s = ThreadsStatus.initial("0.1.0", c, 0, 0);
		List<String> on = ThreadsReport.lines(s, true, "https://threads.rozb.pw/api/report под именем «auto-0a1b2c3d», раз в 300 с");
		assertTrue(on.stream().anyMatch(l -> l.startsWith("Режим: только статистика")), on.toString());
		assertTrue(on.stream().anyMatch(l -> l.contains("debugReport") && l.contains("включена")
			&& l.contains("https://threads.rozb.pw/api/report") && l.contains("\"enabled\": false")), on.toString());
		assertTrue(on.stream().anyMatch(l -> l.startsWith("Нарушения: ")), on.toString());
		// строк этапов и кэшей нет: их миксины не ставились, «не применился» сбивал бы с толку
		assertTrue(on.stream().noneMatch(l -> l.startsWith("Кэш createState") || l.startsWith("Этапы:")), on.toString());
		List<String> noSend = ThreadsReport.lines(s, true, null);
		assertTrue(noSend.stream().anyMatch(l -> l.contains("debugReport") && l.contains("выключена")), noSend.toString());
		// обычный режим — без строки режима, но со строкой отправки (она включена по умолчанию)
		ThreadsStatus d = ThreadsStatus.initial("0.1.0", ThreadsConfig.defaults(), 0, 0);
		List<String> normal = ThreadsReport.lines(d, false, null);
		assertTrue(normal.stream().noneMatch(l -> l.contains("только статистика")), normal.toString());
		assertTrue(normal.stream().anyMatch(l -> l.startsWith("Отладочная отправка (debugReport): выключена")), normal.toString());
		List<String> sending = ThreadsReport.lines(d, false, "https://threads.rozb.pw/api/report под именем «x», раз в 300 с");
		assertTrue(sending.stream().anyMatch(l -> l.startsWith("Отладочная отправка (debugReport): включена")
			&& l.contains("https://threads.rozb.pw/api/report") && l.contains("config/rozb_threads/config.json")), sending.toString());
	}
}
