package pw.rozb.mc.threads;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ThreadsConfigTest {
	@Test
	void defaultsAreTheMeasuredSet() {
		// : одни умолчания для всех — что на замерах дало прирост, включено; что нет или не мерилось — выключено
		ThreadsConfig d = ThreadsConfig.defaults();
		assertTrue(d.stages().cheap().createStateCache());
		assertTrue(d.stages().cheap().axiomPermCache());
		assertTrue(d.stages().cheap().invRestoreCache());
		assertTrue(d.stages().cheap().ledgerFastLog());
		assertTrue(d.stages().tracker());
		assertTrue(d.stages().entities());
		assertFalse(d.stages().blocks());
		assertEquals(8, d.areaSizeChunks());
		assertEquals(ThreadsConfig.POOL_AUTO, d.poolThreads());
		assertEquals(ThreadsConfig.ViolationMode.SOFT, d.violationMode());
		assertEquals(2, d.createStateCachePeriodTicks());
		assertEquals(ThreadsConfig.TrackerMode.COMPUTE, d.trackerMode());
		assertTrue(d.mainThreadEntities().isEmpty());
		assertTrue(d.markedMods().isEmpty());
		assertTrue(d.trackerPool());
		assertTrue(d.areaChunkCache());
		assertTrue(d.fastLayouts());
		assertTrue(d.spawnCapSkip());
		assertTrue(d.fixes().vmpGhostViewers());
		assertEquals(new ThreadsConfig.Autosave(true, 30), d.autosave());
		// на замере хуже, ещё не мерились или по желанию владельца
		assertFalse(d.globalMobCap());
		assertFalse(d.areaOrderByTime());
		assertFalse(d.fixes().vmpFarSync());
		// отладочная отправка выключена по умолчанию (opt-in)
		assertFalse(d.debugReport().enabled());
		assertEquals(ThreadsConfig.DebugReport.DEFAULT, d.debugReport());
		assertEquals(ThreadsConfig.DebugReport.OFF, d.debugReport());
		assertEquals("", d.debugReport().serverName());
		assertEquals("https://threads.rozb.pw/api/report", d.debugReport().endpoint());
		assertEquals(300, d.debugReport().periodSeconds());
		assertFalse(d.debugReport().includeProfile());
		// подробный лог выключен по умолчанию
		assertFalse(d.verboseLogs());
	}

	/** Тот же конфиг без анонимного имени — чтобы сравнивать с {@link ThreadsConfig#defaults}. */
	private static ThreadsConfig unnamed(ThreadsConfig c) {
		ThreadsConfig.DebugReport dr = c.debugReport();
		assertTrue(ThreadsConfig.DebugReport.AUTO_NAME.matcher(dr.serverName()).matches(), dr.serverName());
		return new ThreadsConfig(c.stages(), c.areaSizeChunks(), c.poolThreads(), c.violationMode(),
			c.createStateCachePeriodTicks(), c.mainThreadEntities(), c.markedMods(), c.trackerMode(), c.trackerPool(),
			c.areaChunkCache(), c.fastLayouts(), c.spawnCapSkip(), c.globalMobCap(), c.areaOrderByTime(), c.fixes(), c.autosave(),
			dr.withName(""), c.statsOnly());
	}

	@Test
	void autoNameIsOnlyRandomHex() {
		java.util.Set<String> seen = new java.util.HashSet<>();
		for (int i = 0; i < 200; i++) {
			String n = ThreadsConfig.newAutoName();
			assertTrue(n.matches("auto-[0-9a-f]{8}"), n);
			assertTrue(ThreadsConfig.DebugReport.AUTO_NAME.matcher(n).matches(), n);
			// годится как serverName
			assertTrue(ThreadsConfig.DebugReport.NAME.matcher(n).matches(), n);
			seen.add(n);
		}
		// случайные, а не из чего-то постоянного (хост, адрес, путь)
		assertTrue(seen.size() > 190, "повторов слишком много: " + seen.size());
		// имя процесса — одно на запуск
		assertEquals(ThreadsConfig.autoName(), ThreadsConfig.autoName());
		assertTrue(ThreadsConfig.autoName().matches("auto-[0-9a-f]{8}"));
	}

	@Test
	void defaultsFileShowsEverySwitch() {
		ThreadsConfig d = ThreadsConfig.defaults();
		ThreadsConfig.Result r = ThreadsConfig.parse(d.toJsonString());
		assertTrue(r.warnings().isEmpty(), r.warnings().toString());
		assertEquals(d, r.config());
		// все выключатели пишутся явно, и выключенные до замера — владелец сервера видит их в файле
		JsonObject j = d.toJson();
		for (String k : new String[] {"trackerPool", "areaChunkCache", "fastLayouts", "spawnCapSkip", "globalMobCap",
				"areaOrderByTime", "verboseLogs", "autosave", "fixes"}) {
			assertTrue(j.has(k), k);
		}
		assertFalse(j.get("globalMobCap").getAsBoolean());
		assertFalse(j.get("areaOrderByTime").getAsBoolean());
		assertFalse(j.get("verboseLogs").getAsBoolean());
		assertTrue(j.getAsJsonObject("fixes").has("vmpFarSync"));
		assertFalse(j.getAsJsonObject("fixes").get("vmpFarSync").getAsBoolean());
		// в autosave есть пометка о влиянии на окно потери блоков при аварийном падении
		assertTrue(j.getAsJsonObject("autosave").has("_note"));
		// убранных исправления Async и конвейера спавна в файле нет
		assertFalse(j.getAsJsonObject("fixes").has("asyncLockOrder"));
		assertFalse(j.has("spawnInEntities"));
		// отладочная отправка видна в файле: владелец видит "enabled": false и где её включить
		JsonObject dr = j.getAsJsonObject("debugReport");
		assertFalse(dr.get("enabled").getAsBoolean());
		assertEquals("https://threads.rozb.pw/api/report", dr.get("endpoint").getAsString());
		assertEquals(300, dr.get("periodSeconds").getAsInt());
		assertFalse(dr.has("includeProfile"));
	}

	@Test
	void fullFileIsRead() {
		ThreadsConfig.Result r = ThreadsConfig.parse("""
			{"stages":{"cheap":{"createStateCache":true,"axiomPermCache":false,"invRestoreCache":false,"ledgerFastLog":false},"tracker":true,"entities":false,"blocks":true},
			 "areaSizeChunks":16,"poolThreads":2,"violationMode":"STRICT","createStateCachePeriodTicks":4,
			 "mainThreadEntities":["minecraft:tnt","item"],"markedMods":["rozb_core","lithium"],"trackerMode":"sequential",
			 "fixes":{"vmpGhostViewers":true}}
			""");
		assertTrue(r.warnings().isEmpty(), r.warnings().toString());
		ThreadsConfig c = r.config();
		assertTrue(c.stages().cheap().createStateCache());
		assertFalse(c.stages().cheap().axiomPermCache());
		assertFalse(c.stages().cheap().invRestoreCache());
		assertFalse(c.stages().cheap().ledgerFastLog());
		assertTrue(c.stages().tracker());
		assertFalse(c.stages().entities());
		assertTrue(c.stages().blocks());
		assertEquals(16, c.areaSizeChunks());
		assertEquals(2, c.poolThreads());
		assertEquals(ThreadsConfig.ViolationMode.STRICT, c.violationMode());
		assertEquals(4, c.createStateCachePeriodTicks());
		assertEquals(List.of("minecraft:tnt", "minecraft:item"), c.mainThreadEntities());
		assertEquals(List.of("rozb_core", "lithium"), c.markedMods());
		assertEquals(ThreadsConfig.TrackerMode.SEQUENTIAL, c.trackerMode());
		assertTrue(c.fixes().vmpGhostViewers());
	}

	@Test
	void emptyFileIsDefaultsWithoutWarnings() {
		ThreadsConfig.Result r = ThreadsConfig.parse("{}");
		assertEquals(ThreadsConfig.defaults(), r.config());
		assertTrue(r.warnings().isEmpty(), r.warnings().toString());
		// пустые вложенные объекты — тоже умолчания
		ThreadsConfig.Result nested = ThreadsConfig.parse("{\"stages\":{\"cheap\":{}},\"fixes\":{},\"autosave\":{}}");
		assertEquals(ThreadsConfig.defaults(), nested.config());
		assertTrue(nested.warnings().isEmpty(), nested.warnings().toString());
	}

	@Test
	void partialFileKeepsGivenAndDefaultsRest() {
		// выключить что-то — один ключ в файле; остальное — умолчания, без предупреждений
		ThreadsConfig.Result r = ThreadsConfig.parse("{\"poolThreads\":3,\"stages\":{\"entities\":false},\"fixes\":{\"vmpGhostViewers\":false}}");
		assertTrue(r.warnings().isEmpty(), r.warnings().toString());
		ThreadsConfig c = r.config();
		ThreadsConfig d = ThreadsConfig.defaults();
		assertEquals(3, c.poolThreads());
		assertFalse(c.stages().entities());
		assertFalse(c.fixes().vmpGhostViewers());
		assertEquals(d.stages().cheap(), c.stages().cheap());
		assertTrue(c.stages().tracker());
		assertEquals(d.areaSizeChunks(), c.areaSizeChunks());
		assertEquals(d.violationMode(), c.violationMode());
		assertEquals(d.trackerPool(), c.trackerPool());
		assertEquals(d.autosave(), c.autosave());
		assertEquals(d.fixes().vmpFarSync(), c.fixes().vmpFarSync());
	}

	@Test
	void oldFileWithAsyncLockOrderIsReadSilently() {
		// : ключа больше нет; на живом он записан — старый файл читается без предупреждения
		for (String v : new String[] {"true", "false", "\"мусор\""}) {
			ThreadsConfig.Result r = ThreadsConfig.parse("{\"fixes\":{\"vmpGhostViewers\":true,\"asyncLockOrder\":" + v + "}}");
			assertTrue(r.warnings().isEmpty(), v + " " + r.warnings());
			assertEquals(ThreadsConfig.defaults(), r.config(), v);
			assertFalse(r.config().toJsonString().contains("asyncLockOrder"));
		}
	}

	@Test
	void oldFileWithSpawnInEntitiesIsReadSilently() {
		// : ключа больше нет; в старых файлах (ночной набор, стенды) он записан — читается без предупреждения
		for (String v : new String[] {"true", "false", "\"мусор\"", "null"}) {
			ThreadsConfig.Result r = ThreadsConfig.parse("{\"spawnInEntities\":" + v + "}");
			assertTrue(r.warnings().isEmpty(), v + " " + r.warnings());
			assertEquals(ThreadsConfig.defaults(), r.config(), v);
			assertFalse(r.config().toJsonString().contains("spawnInEntities"));
		}
	}

	@Test
	void fixesAreReadAndChecked() {
		assertTrue(ThreadsConfig.parse("{\"fixes\":{\"vmpGhostViewers\":true}}").config().fixes().vmpGhostViewers());
		assertFalse(ThreadsConfig.parse("{\"fixes\":{\"vmpGhostViewers\":false}}").config().fixes().vmpGhostViewers());
		// не объект, не true/false — умолчание (включено), с предупреждением про fixes
		for (String bad : new String[] {"{\"fixes\":true}", "{\"fixes\":[1]}", "{\"fixes\":{\"vmpGhostViewers\":\"true\"}}",
				"{\"fixes\":{\"vmpGhostViewers\":1}}"}) {
			ThreadsConfig.Result r = ThreadsConfig.parse(bad);
			assertEquals(ThreadsConfig.Fixes.DEFAULT, r.config().fixes(), bad);
			assertTrue(r.warnings().stream().anyMatch(w -> w.contains("fixes")), bad);
		}
		// неизвестный флаг внутри fixes не ломает известный
		assertFalse(ThreadsConfig.parse("{\"fixes\":{\"vmpGhostViewers\":false,\"other\":1}}").config().fixes().vmpGhostViewers());
		// круг через текст файла
		ThreadsConfig off = ThreadsConfig.parse("{\"fixes\":{\"vmpGhostViewers\":false}}").config();
		assertEquals(off, ThreadsConfig.parse(off.toJsonString()).config());
		assertTrue(off.toJsonString().contains("\"vmpGhostViewers\": false"));
	}

	@Test
	void farSyncOffByDefaultAndChecked() {
		assertFalse(ThreadsConfig.Fixes.NONE.vmpFarSync());
		assertFalse(ThreadsConfig.parse("{}").config().fixes().vmpFarSync());
		ThreadsConfig.Result on = ThreadsConfig.parse("{\"fixes\":{\"vmpGhostViewers\":false,\"vmpFarSync\":true}}");
		assertTrue(on.config().fixes().vmpFarSync());
		assertFalse(on.config().fixes().vmpGhostViewers());
		// кривое значение — выключено, с предупреждением
		ThreadsConfig.Result bad = ThreadsConfig.parse("{\"fixes\":{\"vmpGhostViewers\":false,\"vmpFarSync\":\"да\"}}");
		assertFalse(bad.config().fixes().vmpFarSync());
		assertTrue(bad.warnings().stream().anyMatch(w -> w.contains("fixes.vmpFarSync")), bad.warnings().toString());
		// круг через текст файла
		assertEquals(on.config(), ThreadsConfig.parse(on.config().toJsonString()).config());
		assertTrue(on.config().toJsonString().contains("\"vmpFarSync\": true"));
		assertTrue(ThreadsConfig.parse("{}").config().toJsonString().contains("\"vmpFarSync\": false"));
	}

	@Test
	void brokenSyntaxGivesDefaultsAndWarning() {
		for (String bad : new String[] {"{", "не json", "", "   ", "[1,2]", "null", "42", "{\"a\":"}) {
			ThreadsConfig.Result r = ThreadsConfig.parse(bad);
			assertEquals(ThreadsConfig.defaults(), r.config(), bad);
			assertEquals(1, r.warnings().size(), bad);
		}
		assertEquals(ThreadsConfig.defaults(), ThreadsConfig.parse(null).config());
	}

	@Test
	void invRestoreCacheIsReadAndChecked() {
		assertTrue(ThreadsConfig.defaults().toJsonString().contains("\"invRestoreCache\": true"));
		ThreadsConfig off = ThreadsConfig.parse("{\"stages\":{\"cheap\":{\"invRestoreCache\":false}}}").config();
		assertFalse(off.stages().cheap().invRestoreCache());
		assertEquals(off, ThreadsConfig.parse(off.toJsonString()).config());
		ThreadsConfig.Result bad = ThreadsConfig.parse("{\"stages\":{\"cheap\":{\"invRestoreCache\":\"да\"}}}");
		assertTrue(bad.config().stages().cheap().invRestoreCache());
		assertTrue(bad.warnings().stream().anyMatch(w -> w.contains("stages.cheap.invRestoreCache")), bad.warnings().toString());
	}

	@Test
	void ledgerFastLogIsReadAndChecked() {
		assertTrue(ThreadsConfig.defaults().toJsonString().contains("\"ledgerFastLog\": true"));
		ThreadsConfig off = ThreadsConfig.parse("{\"stages\":{\"cheap\":{\"ledgerFastLog\":false}}}").config();
		assertFalse(off.stages().cheap().ledgerFastLog());
		assertEquals(off, ThreadsConfig.parse(off.toJsonString()).config());
		ThreadsConfig.Result bad = ThreadsConfig.parse("{\"stages\":{\"cheap\":{\"ledgerFastLog\":123}}}");
		assertTrue(bad.config().stages().cheap().ledgerFastLog());
		assertTrue(bad.warnings().stream().anyMatch(w -> w.contains("stages.cheap.ledgerFastLog")), bad.warnings().toString());
	}

	@Test
	void wrongValuesAreReplaced() {
		ThreadsConfig.Result r = ThreadsConfig.parse("""
			{"stages":{"cheap":{"createStateCache":"yes","axiomPermCache":1},"tracker":"true","entities":null,"blocks":[]},
			 "areaSizeChunks":0,"poolThreads":"4","violationMode":"loud","createStateCachePeriodTicks":2.5,
			 "mainThreadEntities":"tnt","markedMods":{"a":1}}
			""");
		assertEquals(ThreadsConfig.defaults(), r.config());
		assertEquals(11, r.warnings().size(), r.warnings().toString());
		ThreadsConfig.Result notObjects = ThreadsConfig.parse("{\"stages\":1,\"autosave\":\"да\",\"fixes\":[]}");
		assertEquals(ThreadsConfig.defaults(), notObjects.config());
		assertEquals(3, notObjects.warnings().size(), notObjects.warnings().toString());
		ThreadsConfig.Result cheap = ThreadsConfig.parse("{\"stages\":{\"cheap\":true}}");
		assertEquals(ThreadsConfig.defaults(), cheap.config());
		assertTrue(cheap.warnings().stream().anyMatch(w -> w.contains("stages.cheap")), cheap.warnings().toString());
	}

	@Test
	void rangesAreChecked() {
		assertEquals(8, ThreadsConfig.parse("{\"areaSizeChunks\":65}").config().areaSizeChunks());
		assertEquals(64, ThreadsConfig.parse("{\"areaSizeChunks\":64}").config().areaSizeChunks());
		assertEquals(ThreadsConfig.POOL_AUTO, ThreadsConfig.parse("{\"poolThreads\":-1}").config().poolThreads());
		assertEquals(ThreadsConfig.POOL_AUTO, ThreadsConfig.parse("{\"poolThreads\":99999999999}").config().poolThreads());
		assertEquals(2, ThreadsConfig.parse("{\"createStateCachePeriodTicks\":0}").config().createStateCachePeriodTicks());
		assertEquals(6, ThreadsConfig.parse("{\"poolThreads\":6.0}").config().poolThreads());
		assertEquals(6, ThreadsConfig.parse("{\"poolThreads\":6e0}").config().poolThreads());
	}

	@Test
	void poolZeroMeansAuto() {
		ThreadsConfig auto = ThreadsConfig.parse("{\"poolThreads\":0}").config();
		assertEquals(ThreadsConfig.POOL_AUTO, auto.poolThreads());
		assertEquals(ThreadsConfig.autoPool(Runtime.getRuntime().availableProcessors()), auto.effectivePoolThreads());
		assertEquals(auto, ThreadsConfig.parse(auto.toJsonString()).config());   // ноль переживает запись и чтение
		assertEquals(3, ThreadsConfig.parse("{\"poolThreads\":3}").config().effectivePoolThreads());
		// три четверти потоков процессора, не меньше одного
		assertEquals(1, ThreadsConfig.autoPool(1));
		assertEquals(1, ThreadsConfig.autoPool(2));
		assertEquals(3, ThreadsConfig.autoPool(4));
		assertEquals(4, ThreadsConfig.autoPool(6));
		assertEquals(6, ThreadsConfig.autoPool(8));
		assertEquals(12, ThreadsConfig.autoPool(16));
		assertEquals(ThreadsConfig.POOL_MAX, ThreadsConfig.autoPool(1024));
	}

	@Test
	void trackerModeIsReadAndChecked() {
		assertEquals(ThreadsConfig.TrackerMode.COMPUTE, ThreadsConfig.defaults().trackerMode());
		ThreadsConfig.Result legacyFull = ThreadsConfig.parse("{\"trackerMode\":\" Full \"}");
		assertEquals(ThreadsConfig.TrackerMode.COMPUTE, legacyFull.config().trackerMode());
		assertTrue(legacyFull.warnings().stream().anyMatch(w -> w.contains("full")));
		assertEquals(ThreadsConfig.TrackerMode.SEQUENTIAL,
			ThreadsConfig.parse("{\"trackerMode\":\"sequential\"}").config().trackerMode());
		for (String bad : new String[] {"\"fast\"", "1", "true", "null", "[\"full\"]", "{}"}) {
			ThreadsConfig.Result r = ThreadsConfig.parse("{\"trackerMode\":" + bad + "}");
			assertEquals(ThreadsConfig.TrackerMode.COMPUTE, r.config().trackerMode(), bad);
			assertTrue(r.warnings().stream().anyMatch(w -> w.contains("trackerMode")), bad);
		}
		// нет поля — умолчание без предупреждения
		ThreadsConfig.Result missing = ThreadsConfig.parse("{}");
		assertEquals(ThreadsConfig.TrackerMode.COMPUTE, missing.config().trackerMode());
		assertTrue(missing.warnings().isEmpty());
		// значение не попадает в предупреждение
		assertTrue(ThreadsConfig.parse("{\"trackerMode\":\"секрет-1\"}").warnings().stream().noneMatch(w -> w.contains("секрет")));
		// круг через текст файла
		ThreadsConfig seq = ThreadsConfig.parse("{\"trackerMode\":\"sequential\"}").config();
		assertEquals(seq, ThreadsConfig.parse(seq.toJsonString()).config());
	}

	@Test
	void switchesInRootAreReadAndChecked() {
		// выключатели корня: умолчание, нет поля — умолчание без предупреждения, кривое — умолчание с предупреждением
		Map<String, Predicate<ThreadsConfig>> keys = Map.of(
			"trackerPool", ThreadsConfig::trackerPool,
			"areaChunkCache", ThreadsConfig::areaChunkCache,
			"fastLayouts", ThreadsConfig::fastLayouts,
			"spawnCapSkip", ThreadsConfig::spawnCapSkip,
			"globalMobCap", ThreadsConfig::globalMobCap,
			"areaOrderByTime", ThreadsConfig::areaOrderByTime);
		ThreadsConfig d = ThreadsConfig.defaults();
		keys.forEach((k, get) -> {
			boolean def = get.test(d);
			assertEquals(def, get.test(ThreadsConfig.parse("{}").config()), k);
			assertTrue(d.toJsonString().contains("\"" + k + "\": " + def), k);
			for (boolean v : new boolean[] {true, false}) {
				ThreadsConfig.Result r = ThreadsConfig.parse("{\"" + k + "\":" + v + "}");
				assertEquals(v, get.test(r.config()), k + " " + v);
				assertTrue(r.warnings().isEmpty(), k + " " + r.warnings());
				assertEquals(r.config(), ThreadsConfig.parse(r.config().toJsonString()).config(), k);
			}
			for (String bad : new String[] {"\"true\"", "1", "null", "[true]", "{}"}) {
				ThreadsConfig.Result r = ThreadsConfig.parse("{\"" + k + "\":" + bad + "}");
				assertEquals(def, get.test(r.config()), k + " " + bad);
				assertTrue(r.warnings().stream().anyMatch(w -> w.contains("поле " + k + " не true/false")), k + " " + bad + " " + r.warnings());
			}
		});
	}

	@Test
	void verboseLogsParsedAndPreserved() {
		// false — то же, что умолчание, без предупреждений
		ThreadsConfig.Result off = ThreadsConfig.parse("{\"verboseLogs\":false}");
		assertTrue(off.warnings().isEmpty(), off.warnings().toString());
		assertFalse(off.config().verboseLogs());
		assertEquals(ThreadsConfig.defaults(), off.config());
		// true — читается, переживает запись и чтение
		ThreadsConfig.Result on = ThreadsConfig.parse("{\"verboseLogs\":true}");
		assertTrue(on.warnings().isEmpty(), on.warnings().toString());
		assertTrue(on.config().verboseLogs());
		assertEquals(on.config(), ThreadsConfig.parse(on.config().toJsonString()).config());
		// кривое значение — умолчание (false) с предупреждением про verboseLogs
		for (String bad : new String[] {"\"true\"", "1", "null", "{}"}) {
			ThreadsConfig.Result r = ThreadsConfig.parse("{\"verboseLogs\":" + bad + "}");
			assertFalse(r.config().verboseLogs(), bad);
			assertTrue(r.warnings().stream().anyMatch(w -> w.contains("verboseLogs")), bad + " " + r.warnings());
		}
		// смена имени отправки подробный лог не трогает
		assertTrue(ThreadsConfig.withDebugName(on.config(), "srv").verboseLogs());
	}

	@Test
	void autosaveIsReadAndChecked() {
		ThreadsConfig d = ThreadsConfig.defaults();
		assertEquals(new ThreadsConfig.Autosave(true, 30), d.autosave());
		assertEquals(ThreadsConfig.Autosave.DEFAULT, ThreadsConfig.parse("{}").config().autosave());
		assertTrue(d.toJsonString().contains("\"spread\": true"));
		assertTrue(d.toJsonString().contains("\"spreadSeconds\": 30"));

		ThreadsConfig.Result on = ThreadsConfig.parse("{\"autosave\":{\"spread\":true,\"spreadSeconds\":45}}");
		assertTrue(on.warnings().isEmpty(), on.warnings().toString());
		assertEquals(new ThreadsConfig.Autosave(true, 45), on.config().autosave());
		assertEquals(on.config(), ThreadsConfig.parse(on.config().toJsonString()).config());
		ThreadsConfig.Result off = ThreadsConfig.parse("{\"autosave\":{\"spread\":false}}");
		assertEquals(new ThreadsConfig.Autosave(false, 30), off.config().autosave());
		assertTrue(off.warnings().isEmpty(), off.warnings().toString());

		// не объект, не true/false — умолчание (включено) с предупреждением
		for (String bad : new String[] {"{\"autosave\":true}", "{\"autosave\":[1]}", "{\"autosave\":{\"spread\":\"true\"}}",
				"{\"autosave\":{\"spread\":1,\"spreadSeconds\":30}}"}) {
			ThreadsConfig.Result r = ThreadsConfig.parse(bad);
			assertEquals(ThreadsConfig.Autosave.DEFAULT, r.config().autosave(), bad);
			assertTrue(r.warnings().stream().anyMatch(w -> w.contains("autosave")), bad + " " + r.warnings());
		}
		// срок вне диапазона или не целый — 30 с предупреждением, выключатель не страдает
		for (String bad : new String[] {"0", "241", "-5", "2.5", "\"30\"", "1e10"}) {
			ThreadsConfig.Result r = ThreadsConfig.parse("{\"autosave\":{\"spread\":false,\"spreadSeconds\":" + bad + "}}");
			assertEquals(new ThreadsConfig.Autosave(false, 30), r.config().autosave(), bad);
			assertTrue(r.warnings().stream().anyMatch(w -> w.contains("autosave.spreadSeconds")), bad + " " + r.warnings());
		}
		assertEquals(1, ThreadsConfig.parse("{\"autosave\":{\"spread\":true,\"spreadSeconds\":1}}").config().autosave().spreadSeconds());
		assertEquals(240, ThreadsConfig.parse("{\"autosave\":{\"spread\":true,\"spreadSeconds\":240}}").config().autosave().spreadSeconds());
		assertTrue(d.toJsonString().contains("\"spreadEntities\": true"));
		assertTrue(d.toJsonString().contains("\"spreadPlayers\": true"));
		assertTrue(d.toJsonString().contains("\"asyncFiles\": true"));
		ThreadsConfig.Result custom = ThreadsConfig.parse(
			"{\"autosave\":{\"spread\":true,\"spreadSeconds\":30,\"spreadEntities\":false,\"spreadPlayers\":true,\"asyncFiles\":false}}");
		assertTrue(custom.warnings().isEmpty(), custom.warnings().toString());
		assertEquals(new ThreadsConfig.Autosave(true, 30, false, true, false), custom.config().autosave());
		assertEquals(custom.config(), ThreadsConfig.parse(custom.config().toJsonString()).config());
		ThreadsConfig.Result noPlayers = ThreadsConfig.parse("{\"autosave\":{\"spreadPlayers\":false}}");
		assertTrue(noPlayers.warnings().isEmpty(), noPlayers.warnings().toString());
		assertEquals(new ThreadsConfig.Autosave(true, 30, true, false, true), noPlayers.config().autosave());
	}

	@Test
	void autoPoolTable() {
		// poolThreads: 0 — три четверти логических потоков, вниз; таблица в 
		int[] expected = {1, 2, 3, 3, 4, 5, 6};
		for (int n = 2; n <= 8; n++) assertEquals(expected[n - 2], ThreadsConfig.autoPool(n), "потоков " + n);
	}

	@Test
	void modeIsCaseInsensitive() {
		assertEquals(ThreadsConfig.ViolationMode.STRICT, ThreadsConfig.parse("{\"violationMode\":\" Strict \"}").config().violationMode());
	}

	@Test
	void listsSkipBadItemsAndDeduplicate() {
		ThreadsConfig.Result r = ThreadsConfig.parse("""
			{"mainThreadEntities":["tnt","minecraft:tnt","BAD ID",5,null,"modid:thing/x"],
			 "markedMods":["lithium","lithium","X","a",7,"ok-mod_1"]}
			""");
		assertEquals(List.of("minecraft:tnt", "modid:thing/x"), r.config().mainThreadEntities());
		assertEquals(List.of("lithium", "ok-mod_1"), r.config().markedMods());
		assertTrue(r.warnings().stream().anyMatch(w -> w.contains("mainThreadEntities")));
		assertTrue(r.warnings().stream().anyMatch(w -> w.contains("markedMods")));
	}

	@Test
	void unknownFieldsWarnButNothingBreaks() {
		ThreadsConfig.Result r = ThreadsConfig.parse("{\"poolThreads\":5,\"extra\":1}");
		assertEquals(5, r.config().poolThreads());
		assertTrue(r.warnings().stream().anyMatch(w -> w.contains("extra")));
		// dryRun читает DryRunGate — для разбора он не чужой
		assertTrue(ThreadsConfig.parse("{\"dryRun\":true}").warnings().isEmpty());
	}

	@Test
	void warningsDoNotLeakValues() {
		ThreadsConfig.Result r = ThreadsConfig.parse("{\"violationMode\":\"секрет-123\",\"poolThreads\":\"токен-456\","
			+ "\"markedMods\":[\"ПАРОЛЬ-789\"]}");
		for (String w : r.warnings()) {
			assertFalse(w.contains("секрет") || w.contains("токен") || w.contains("ПАРОЛЬ"), w);
		}
	}

	@Test
	void missingFileIsCreatedWithDefaults(@TempDir Path dir) throws Exception {
		Path f = dir.resolve("rozb_threads").resolve("config.json");
		ThreadsConfig.Result r = ThreadsConfig.load(f);
		// умолчания без отладочной отправки (opt-in) и без файла .instance-id
		assertEquals(ThreadsConfig.defaults(), r.config());
		assertFalse(r.config().debugReport().active());
		assertTrue(r.warnings().isEmpty());
		assertTrue(Files.exists(f));
		assertFalse(Files.exists(f.resolveSibling(ThreadsConfig.INSTANCE_ID_FILE)));
		assertEquals(r.config().toJsonString(), Files.readString(f));
		assertTrue(Files.readString(f).contains("\"_note\""));
		// созданный файл читается без предупреждений и не меняется
		String text = Files.readString(f);
		ThreadsConfig.Result again = ThreadsConfig.load(f);
		assertEquals(r.config(), again.config());
		assertTrue(again.warnings().isEmpty());
		assertEquals(text, Files.readString(f));
	}

	@Test
	void enabledDebugReportWithoutNameStoresIdInSeparateFile(@TempDir Path dir) throws Exception {
		// config.json никогда не перезаписывается: анонимное имя живёт в .instance-id рядом
		Path f = dir.resolve("config.json");
		Path idFile = dir.resolve(ThreadsConfig.INSTANCE_ID_FILE);
		String text = "{\n  // комментарий владельца\n  \"poolThreads\": 5,\n  \"debugReport\": {\"enabled\": true}\n}\n";
		Files.writeString(f, text);
		ThreadsConfig.Result r = ThreadsConfig.load(f);
		String name = r.config().debugReport().serverName();
		assertTrue(ThreadsConfig.DebugReport.AUTO_NAME.matcher(name).matches(), name);
		assertTrue(r.config().debugReport().active());
		assertEquals(5, r.config().poolThreads());
		assertTrue(r.warnings().isEmpty(), r.warnings().toString());
		// пользовательский config.json не тронут ни на байт
		assertEquals(text, Files.readString(f));
		assertTrue(Files.exists(idFile));
		assertEquals(name, Files.readString(idFile).strip());
		// следующий запуск читает то же имя из .instance-id
		assertEquals(name, ThreadsConfig.load(f).config().debugReport().serverName());
		assertEquals(text, Files.readString(f));
	}

	@Test
	void existingSectionWithoutNameReadsExistingInstanceId(@TempDir Path dir) throws Exception {
		Path f = dir.resolve("config.json");
		Path idFile = dir.resolve(ThreadsConfig.INSTANCE_ID_FILE);
		Files.writeString(idFile, "auto-deadbeef\n");
		for (String section : new String[] {"{\"enabled\": true, \"periodSeconds\": 600}",
				"{\"enabled\": true, \"periodSeconds\": 600, \"serverName\": \"\"}",
				"{\"enabled\": true, \"serverName\": null, \"periodSeconds\": 600}"}) {
			String text = "{\"statsOnly\": true, \"debugReport\": " + section + "}";
			Files.writeString(f, text);
			ThreadsConfig.Result r = ThreadsConfig.load(f);
			assertTrue(r.warnings().isEmpty(), r.warnings().toString());
			assertTrue(r.config().statsOnly(), section);
			assertTrue(r.config().debugReport().active(), section);
			assertEquals("auto-deadbeef", r.config().debugReport().serverName(), section);
			assertEquals(600, r.config().debugReport().periodSeconds());
			assertEquals(text, Files.readString(f));
		}
	}

	@Test
	void explicitFalseOrOmittedSendsNothingAndKeepsFile(@TempDir Path dir) throws Exception {
		Path f = dir.resolve("config.json");
		for (String text : new String[] {"{\"poolThreads\": 5}", "{\"debugReport\": {\"enabled\": false}}",
				"{\"statsOnly\": true}", "{\"statsOnly\": true, \"debugReport\": {\"enabled\": false}}"}) {
			Files.writeString(f, text);
			ThreadsConfig.Result r = ThreadsConfig.load(f);
			assertFalse(r.config().debugReport().enabled(), text);
			assertFalse(r.config().debugReport().active(), text);
			assertEquals("", r.config().debugReport().serverName(), text);
			assertTrue(r.warnings().isEmpty(), r.warnings().toString());
			assertEquals(text, Files.readString(f));
			assertFalse(Files.exists(f.resolveSibling(ThreadsConfig.INSTANCE_ID_FILE)), text);
		}
	}

	@Test
	void fileWithOwnNameIsKept(@TempDir Path dir) throws Exception {
		Path f = dir.resolve("config.json");
		String text = "{\"debugReport\": {\"enabled\": true, \"serverName\": \"my-server\"}}";
		Files.writeString(f, text);
		ThreadsConfig.Result r = ThreadsConfig.load(f);
		assertEquals("my-server", r.config().debugReport().serverName());
		assertTrue(r.config().debugReport().active());
		assertEquals(text, Files.readString(f));
		assertFalse(Files.exists(f.resolveSibling(ThreadsConfig.INSTANCE_ID_FILE)));
	}

	@Test
	void existingBrokenFileIsKeptAsIs(@TempDir Path dir) throws Exception {
		Path f = dir.resolve("config.json");
		Files.writeString(f, "{ сломано");
		ThreadsConfig.Result r = ThreadsConfig.load(f);
		// умолчания без отправки — сервер не падает, файл не трогается
		assertEquals(ThreadsConfig.defaults(), r.config());
		assertFalse(r.config().debugReport().active());
		assertEquals(1, r.warnings().size(), r.warnings().toString());
		assertEquals("{ сломано", Files.readString(f));
		// корень не объект — то же
		Files.writeString(f, "[1, 2]");
		assertEquals(ThreadsConfig.defaults(), ThreadsConfig.load(f).config());
		assertEquals("[1, 2]", Files.readString(f));
	}

	@Test
	void unwritableDirKeepsInstanceIdInMemory(@TempDir Path dir) throws Exception {
		Path sub = Files.createDirectory(dir.resolve("ro"));
		Path f = sub.resolve("config.json");
		String text = "{\"poolThreads\": 5, \"debugReport\": {\"enabled\": true}}";
		Files.writeString(f, text);
		org.junit.jupiter.api.Assumptions.assumeTrue(sub.toFile().setWritable(false), "права каталога не меняются");
		try {
			org.junit.jupiter.api.Assumptions.assumeFalse(Files.isWritable(sub), "запуск от root: запись всё равно пройдёт");
			ThreadsConfig.Result r = ThreadsConfig.load(f);
			assertEquals(5, r.config().poolThreads());
			assertTrue(r.config().debugReport().active());
			assertTrue(r.warnings().stream().anyMatch(w -> w.contains(".instance-id") && w.contains("только в памяти")),
				r.warnings().toString());
			assertEquals(text, Files.readString(f));
		} finally {
			sub.toFile().setWritable(true);
		}
	}

	@Test
	void unreadableOrUncreatableDoesNotThrow(@TempDir Path dir) throws Exception {
		// «файл» — каталог: чтение падает, но не бросает наружу
		Path asDir = dir.resolve("config.json");
		Files.createDirectory(asDir);
		ThreadsConfig.Result r = ThreadsConfig.load(asDir);
		assertEquals(ThreadsConfig.defaults(), r.config());
		assertEquals(1, r.warnings().size());
		// родитель — обычный файл: каталог создать нельзя
		Path blocker = dir.resolve("blocker");
		Files.writeString(blocker, "x");
		ThreadsConfig.Result r2 = ThreadsConfig.load(blocker.resolve("config.json"));
		assertEquals(ThreadsConfig.defaults(), r2.config());
		assertEquals(1, r2.warnings().size());
	}

	@Test
	void deployConfigsParseWithoutWarnings() throws Exception {
		// заготовки для живого (deploy/): разбор без предупреждений
		Path deploy = Path.of(System.getenv().getOrDefault("ROZB_THREADS_CONFIG_DIR", "../../deploy"));
		Path live = deploy.resolve("threads-live.json"), night = deploy.resolve("threads-night.json");
		org.junit.jupiter.api.Assumptions.assumeTrue(Files.exists(live) && Files.exists(night), "нет deploy/ рядом с модулем");
		String liveText = Files.readString(live), nightText = Files.readString(night);
		assertFalse(liveText.contains("asyncLockOrder"));
		assertFalse(nightText.contains("asyncLockOrder"));
		assertFalse(liveText.contains("spawnInEntities"));
		assertFalse(nightText.contains("spawnInEntities"));
		ThreadsConfig.Result l = ThreadsConfig.parse(liveText), n = ThreadsConfig.parse(nightText);
		assertEquals(List.of(), l.warnings());
		assertEquals(List.of(), n.warnings());
		ThreadsConfig ld = l.config();
		assertEquals(List.of("rozbchat", "rozb_clans", "rozb_core", "rozb_economy", "rozb_playersave", "rozb_portals",
			"rozb_shops", "rozb_state"), ld.markedMods());
		assertEquals("rubilnik", ld.debugReport().serverName());
		assertTrue(ld.debugReport().active());
		assertEquals(ThreadsConfig.defaults(), new ThreadsConfig(ld.stages(), ld.areaSizeChunks(), ld.poolThreads(),
			ld.violationMode(), ld.createStateCachePeriodTicks(), ld.mainThreadEntities(), List.of(), ld.trackerMode(),
			ld.trackerPool(), ld.areaChunkCache(), ld.fastLayouts(), ld.spawnCapSkip(), ld.globalMobCap(),
			ld.areaOrderByTime(), ld.fixes(), ld.autosave(), ThreadsConfig.DebugReport.DEFAULT, false));
		assertEquals(ld.debugReport(), n.config().debugReport());
		ThreadsConfig c = n.config();
		assertTrue(c.areaChunkCache());
		assertTrue(c.fastLayouts());
		assertTrue(c.spawnCapSkip());
		assertEquals(new ThreadsConfig.Autosave(true, 30), c.autosave());
		assertTrue(c.mainThreadEntities().isEmpty());
		ThreadsConfig expected = new ThreadsConfig(l.config().stages(), l.config().areaSizeChunks(), l.config().poolThreads(),
			l.config().violationMode(), l.config().createStateCachePeriodTicks(), List.of(), l.config().markedMods(),
			l.config().trackerMode(), l.config().trackerPool(), true, true, true, false, false, l.config().fixes(),
			new ThreadsConfig.Autosave(true, 30), l.config().debugReport(), false);
		assertEquals(expected, c);
	}

	@Test
	void loadLeavesNoTempFileBehind(@TempDir Path dir) {
		Path file = dir.resolve("config.json");
		ThreadsConfig.Result r = ThreadsConfig.load(file);
		assertEquals(List.of(), r.warnings());
		assertTrue(Files.isRegularFile(file));
		assertFalse(Files.exists(dir.resolve("config.json.tmp")));
	}
}
