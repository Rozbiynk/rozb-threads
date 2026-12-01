package pw.rozb.mc.threads.dryrun;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.DataInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DryRunAnalysisTest {
	private static final long MS = 1_000_000L;
	private static final int E = DryRunCategory.ENTITY.ordinal();
	private static final int S2 = DryRunCategory.Variant.STAGE2.ordinal();
	private static final int S3 = DryRunCategory.Variant.STAGE3.ordinal();

	/**
	 * Сеанс из {@code ticks} тиков: в каждом тике два скопления сущностей по 10 мс в чанках {@code a} и {@code b},
	 * блок-сущность 4 мс в чанке {@code a}, тик мира 30 мс.
	 */
	private static DryRunSession run(int ticks, int[] a, int[] b, Path out) {
		AtomicLong clock = new AtomicLong();
		DryRunRecorder rec = new DryRunRecorder(clock::get, Runnable::run);
		DryRunSession s = new DryRunSession("syn", ticks, 1L << 30, Map.of("тест", "да"), out);
		rec.start(s);
		int w = rec.registerWorld("minecraft:overworld");
		for (int t = 0; t < ticks; t++) {
			rec.serverTickStart();
			rec.worldStart(w);
			frame(rec, clock, w, E, a, 10 * MS);
			frame(rec, clock, w, E, b, 10 * MS);
			frame(rec, clock, w, DryRunCategory.BLOCK_ENTITY.ordinal(), a, 4 * MS);
			frame(rec, clock, w, DryRunCategory.ENTITY_MAIN.ordinal(), b, MS);
			rec.phase(w, DryRunPoint.WORLD_TICK, 30 * MS);
			rec.phase(w, DryRunPoint.ENTITIES, 22 * MS);
			rec.phase(w, DryRunPoint.BLOCK_ENTITIES, 5 * MS);
			rec.serverTickEnd(35 * MS);
		}
		s.worldNames(rec.worldNames());
		return s;
	}

	private static void frame(DryRunRecorder rec, AtomicLong clock, int w, int cat, int[] at, long ns) {
		DryRunRecorder.Frames f = rec.enter(w, cat, at[0], at[1], DryRunPoint.ENTITY);
		clock.addAndGet(ns);
		f.exit();
	}

	private static DryRunAnalysis.Combo combo(DryRunAnalysis.WorldResult w, int v, int size, int threads) {
		int si = -1, pi = -1;
		for (int i = 0; i < AreaSim.SIZES.length; i++) if (AreaSim.SIZES[i] == size && AreaSim.RADII[i] == 1) si = i;
		for (int i = 0; i < AreaSim.THREADS.length; i++) if (AreaSim.THREADS[i] == threads) pi = i;
		return w.combos()[v][si][pi];
	}

	@Test
	void neighbouringClustersDoNotParalleliseFarOnesDo(@TempDir Path dir) {
		// соседние: чанки 0 и 8 — при области 8 это области 0 и 1 (конфликт), при области 2 — 0 и 4 (нет конфликта)
		DryRunAnalysis.WorldResult near = DryRunAnalysis.run(run(20, new int[]{0, 0}, new int[]{8, 0}, dir),
			List.of("minecraft:overworld"), 2, 50).worldResults().get(0);
		assertEquals(24, near.areaWork()[S3].median(), 1e-9);
		assertEquals(20, near.areaWork()[S2].median(), 1e-9);
		assertEquals(1.0, near.mainEntities().median(), 1e-9);
		assertEquals(24, combo(near, S3, 8, 4).phaseMedianMs(), 1e-9);
		assertEquals(1.0, combo(near, S3, 8, 4).speedupMedian(), 1e-9);
		assertEquals(14, combo(near, S3, 2, 2).phaseMedianMs(), 1e-9);
		assertEquals(24 / 14.0, combo(near, S3, 2, 2).speedupMedian(), 1e-9);
		// прогноз тика: 30 − 24 + 24 = 30 (выигрыша нет) и 30 − 24 + 14 = 20
		assertEquals(30, combo(near, S3, 8, 4).predictedTickMedianMs(), 1e-9);
		assertEquals(20, combo(near, S3, 2, 2).predictedTickMedianMs(), 1e-9);
		assertEquals(24, combo(near, S3, 8, 4).lowerMedianMs(), 1e-9);
		assertEquals(2, near.areas()[2].activeMedian(), 1e-9); // область 8
		assertEquals(2, near.areas()[2].largestGroupMedian(), 1e-9);
		assertEquals(1, near.areas()[0].largestGroupMedian(), 1e-9); // область 2: две отдельные группы

		// далёкие: чанки (0,0) и (800,800) — параллелятся при любом размере
		DryRunAnalysis.WorldResult far = DryRunAnalysis.run(run(20, new int[]{0, 0}, new int[]{800, 800}, dir),
			List.of("minecraft:overworld"), 2, 50).worldResults().get(0);
		for (int size : AreaSim.SIZES) {
			assertEquals(14, combo(far, S3, size, 2).phaseMedianMs(), 1e-9, "область " + size);
			assertEquals(10, combo(far, S2, size, 4).phaseMedianMs(), 1e-9, "область " + size);
			assertEquals(2.0, combo(far, S2, size, 3).speedupMedian(), 1e-9);
		}
		// идеал без конфликтов = max(самая дорогая область, сумма / потоков)
		assertEquals(14, combo(far, S3, 8, 2).idealMedianMs(), 1e-9);
		assertEquals(14, combo(near, S3, 8, 2).idealMedianMs(), 1e-9);
		assertEquals(10, combo(far, S2, 8, 2).idealMedianMs(), 1e-9);
	}

	@Test
	void sharesTopAndReconcile(@TempDir Path dir) {
		DryRunAnalysis.Result r = DryRunAnalysis.run(run(10, new int[]{0, 0}, new int[]{800, 800}, dir),
			List.of("minecraft:overworld"), 1, 50);
		DryRunAnalysis.WorldResult w = r.worldResults().get(0);
		assertEquals(10, w.ticks());
		assertEquals(24 / 30.0, w.areaShare()[S3], 1e-9);
		assertEquals(20 / 30.0, w.areaShare()[S2], 1e-9);
		List<DryRunAnalysis.TopArea> top8 = w.top().get(2);
		assertEquals(2, top8.size());
		assertEquals(0, top8.get(0).ax());
		assertEquals(14.0 / 24, top8.get(0).share(), 1e-9);
		assertEquals(64, top8.get(0).centerX()); // область 0 размера 8: блоки 0..127, центр 64
		assertEquals(4, top8.get(0).catMsPerTick()[DryRunCategory.BLOCK_ENTITY.ordinal()], 1e-9);
		assertEquals(100, top8.get(1).ax());
		DryRunAnalysis.Reconcile ent = w.reconcile().get(0);
		assertEquals(DryRunPoint.ENTITIES, ent.phase());
		assertEquals(21, ent.catMeanMs(), 1e-9);
		assertEquals(21 / 22.0, ent.ratio(), 1e-9);
		assertEquals(35, r.serverTick().median(), 1e-9);
		assertEquals(4, r.overhead().recordsPerTickMedian(), 1e-9);
		assertEquals(4 * 50 / 1e6, r.overhead().msPerTickEstimate(), 1e-12);
	}

	@Test
	void writesJsonMarkdownAndRaw(@TempDir Path dir) throws Exception {
		DryRunSession s = run(5, new int[]{0, 0}, new int[]{8, 0}, dir.resolve("out"));
		DryRunAnalysis.Result r = DryRunAnalysis.run(s, s.worldNames(), 1, 50);
		List<Path> files = DryRunReport.write(s, r);
		assertEquals(3, files.size());
		for (Path p : files) assertTrue(Files.size(p) > 0, p.toString());
		assertTrue(files.get(0).getFileName().toString().matches("dryrun-\\d{4}-\\d{2}-\\d{2}-\\d{6}-syn\\.json"));
		JsonObject o = JsonParser.parseString(Files.readString(files.get(0))).getAsJsonObject();
		assertEquals(DryRunReport.FORMAT, o.get("format").getAsString());
		JsonObject w = o.getAsJsonArray("worlds").get(0).getAsJsonObject();
		assertEquals("minecraft:overworld", w.get("name").getAsString());
		assertEquals(24.0, w.getAsJsonObject("sim").getAsJsonObject("stage3").getAsJsonObject("8").getAsJsonObject("4")
			.get("phaseMedianMs").getAsDouble(), 1e-9);
		assertEquals(5, w.getAsJsonObject("perTick").getAsJsonArray("worldTickNs").size());
		String md = Files.readString(files.get(1));
		assertTrue(md.contains("### Топ-10 областей 8×8 чанков"), md);
		assertTrue(md.contains("| 8 | 4 | 24,00 | 24,00 | ×1,00 |"), md);
		try (InputStream in = new GZIPInputStream(Files.newInputStream(files.get(2)));
			 DataInputStream d = new DataInputStream(in)) {
			assertEquals(DryRunReport.FORMAT, d.readUTF());
			assertEquals(1, d.readInt());
			assertEquals("minecraft:overworld", d.readUTF());
		}
		List<String> st = DryRunReport.status(s);
		assertTrue(st.get(0).contains("сбор окончен"), st.toString());
	}

	@Test
	void calibrationGivesPlausibleCost() {
		double ns = DryRunAnalysis.calibrate();
		assertTrue(ns > 0 && ns < 10_000, "нс на запись: " + ns);
	}
}
