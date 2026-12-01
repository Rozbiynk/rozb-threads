package pw.rozb.mc.threads;

import com.google.gson.JsonObject;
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
		// одни умолчания для всех — что на замерах дало прирост, включено; что нет или не мерилось — выключено
		ThreadsConfig d = ThreadsConfig.defaults();
		assertTrue(d.stages().cheap().createStateCache());
		assertTrue(d.stages().cheap().axiomPermCache());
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
		// на замере хуже или ещё не мерились
		assertFalse(d.spawnInEntities());
		assertFalse(d.areaOrderByTime());
		assertFalse(d.fixes().vmpFarSync());
		// отладочный режим — не скорость, а отправка данных
		assertFalse(d.debugReport().enabled());
		assertEquals(ThreadsConfig.DebugReport.OFF, d.debugReport());
	}

	@Test
	void defaultsFileShowsEverySwitch() {
		ThreadsConfig d = ThreadsConfig.defaults();
		ThreadsConfig.Result r = ThreadsConfig.parse(d.toJsonString());
		assertTrue(r.warnings().isEmpty(), r.warnings().toString());
		assertEquals(d, r.config());
		// все выключатели пишутся явно, и выключенные до замера — владелец сервера видит их в файле
		JsonObject j = d.toJson();
		for (String k : new String[] {"trackerPool", "areaChunkCache", "fastLayouts", "spawnCapSkip", "spawnInEntities",
				"areaOrderByTime", "autosave", "fixes"}) {
			assertTrue(j.has(k), k);
		}
		assertFalse(j.get("spawnInEntities").getAsBoolean());
		assertFalse(j.get("areaOrderByTime").getAsBoolean());
		assertTrue(j.getAsJsonObject("fixes").has("vmpFarSync"));
		assertFalse(j.getAsJsonObject("fixes").get("vmpFarSync").getAsBoolean());
		// убранного исправления Async и отладочного режима в файле нет
		assertFalse(j.getAsJsonObject("fixes").has("asyncLockOrder"));
		assertFalse(j.has("debugReport"));
	}

	@Test
	void fullFileIsRead() {
		ThreadsConfig.Result r = ThreadsConfig.parse("""
			{"stages":{"cheap":{"createStateCache":true,"axiomPermCache":false},"tracker":true,"entities":false,"blocks":true},
			 "areaSizeChunks":16,"poolThreads":2,"violationMode":"STRICT","createStateCachePeriodTicks":4,
			 "mainThreadEntities":["minecraft:tnt","item"],"markedMods":["rozb_core","lithium"],"trackerMode":"full",
			 "fixes":{"vmpGhostViewers":true}}
			""");
		assertTrue(r.warnings().isEmpty(), r.warnings().toString());
		ThreadsConfig c = r.config();
		assertTrue(c.stages().cheap().createStateCache());
		assertFalse(c.stages().cheap().axiomPermCache());
		assertTrue(c.stages().tracker());
		assertFalse(c.stages().entities());
		assertTrue(c.stages().blocks());
		assertEquals(16, c.areaSizeChunks());
		assertEquals(2, c.poolThreads());
		assertEquals(ThreadsConfig.ViolationMode.STRICT, c.violationMode());
		assertEquals(4, c.createStateCachePeriodTicks());
		assertEquals(List.of("minecraft:tnt", "minecraft:item"), c.mainThreadEntities());
		assertEquals(List.of("rozb_core", "lithium"), c.markedMods());
		assertEquals(ThreadsConfig.TrackerMode.FULL, c.trackerMode());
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
		// ключа больше нет; в старых файлах он ещё записан — такой файл читается без предупреждения
		for (String v : new String[] {"true", "false", "\"мусор\""}) {
			ThreadsConfig.Result r = ThreadsConfig.parse("{\"fixes\":{\"vmpGhostViewers\":true,\"asyncLockOrder\":" + v + "}}");
			assertTrue(r.warnings().isEmpty(), v + " " + r.warnings());
			assertEquals(ThreadsConfig.defaults(), r.config(), v);
			assertFalse(r.config().toJsonString().contains("asyncLockOrder"));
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
		assertEquals(ThreadsConfig.TrackerMode.FULL, ThreadsConfig.parse("{\"trackerMode\":\" Full \"}").config().trackerMode());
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
		ThreadsConfig full = ThreadsConfig.parse("{\"trackerMode\":\"full\"}").config();
		assertEquals(full, ThreadsConfig.parse(full.toJsonString()).config());
	}

	@Test
	void switchesInRootAreReadAndChecked() {
		// выключатели корня: умолчание, нет поля — умолчание без предупреждения, кривое — умолчание с предупреждением
		Map<String, Predicate<ThreadsConfig>> keys = Map.of(
			"trackerPool", ThreadsConfig::trackerPool,
			"areaChunkCache", ThreadsConfig::areaChunkCache,
			"fastLayouts", ThreadsConfig::fastLayouts,
			"spawnCapSkip", ThreadsConfig::spawnCapSkip,
			"spawnInEntities", ThreadsConfig::spawnInEntities,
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
	}

	@Test
	void autoPoolTable() {
		// poolThreads: 0 — три четверти логических потоков, вниз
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
		assertEquals(ThreadsConfig.defaults(), r.config());
		assertTrue(r.warnings().isEmpty());
		assertTrue(Files.exists(f));
		assertEquals(ThreadsConfig.defaults().toJsonString(), Files.readString(f));
		// созданный файл читается без предупреждений
		ThreadsConfig.Result again = ThreadsConfig.load(f);
		assertEquals(ThreadsConfig.defaults(), again.config());
		assertTrue(again.warnings().isEmpty());
	}

	@Test
	void existingBrokenFileIsKeptAsIs(@TempDir Path dir) throws Exception {
		Path f = dir.resolve("config.json");
		Files.writeString(f, "{ сломано");
		ThreadsConfig.Result r = ThreadsConfig.load(f);
		assertEquals(ThreadsConfig.defaults(), r.config());
		assertFalse(r.warnings().isEmpty());
		assertEquals("{ сломано", Files.readString(f));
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
		// файл не создался — умолчания, их же увидит загрузчик миксинов (файла нет)
		assertEquals(ThreadsConfig.defaults(), r2.config());
		assertEquals(1, r2.warnings().size());
	}
}
