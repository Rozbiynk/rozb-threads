package pw.rozb.mc.threads.dryrun;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

/**
 * Итог сухого прогона: JSON (агрегаты и значения по тикам), Markdown с таблицами, сырые данные (gzip) и строки для
 * {@code /threads dryrun status}. Чистая Java.
 */
public final class DryRunReport {
	public static final String FORMAT = "rozb-threads dryrun 1";
	private static final Locale RU = Locale.forLanguageTag("ru");
	private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
	/** Размер области и потоки, которые идут в краткую сводку (исходные умолчания: область 8, пул 4). */
	static final int MAIN_SIZE = 8, MAIN_THREADS = 4;

	private DryRunReport() {
	}

	// ---------- файлы ----------

	/** Записать JSON, Markdown и сырые данные в {@code outDir}; вернуть пути. Запись атомарная (через .tmp). */
	public static List<Path> write(DryRunSession s, DryRunAnalysis.Result r) throws IOException {
		Files.createDirectories(s.outDir());
		String base = s.baseName();
		Path raw = s.outDir().resolve(base + ".raw.gz");
		Path json = s.outDir().resolve(base + ".json");
		Path md = s.outDir().resolve(base + ".md");
		writeRaw(s, raw);
		writeText(json, GSON.toJson(json(s, r, raw.getFileName().toString())) + "\n");
		writeText(md, markdown(s, r, json.getFileName().toString(), raw.getFileName().toString()));
		return List.of(json, md, raw);
	}

	private static void writeText(Path p, String text) throws IOException {
		Path tmp = p.resolveSibling(p.getFileName() + ".tmp");
		Files.writeString(tmp, text, StandardCharsets.UTF_8);
		Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
	}

	/**
	 * Сырые данные для пересчёта (формат — в {@link #RAW_FORMAT}): заголовок, затем по тикам фазы сервера и миры с
	 * фазами и чанками в формате {@link ChunkCostCodec}.
	 */
	static void writeRaw(DryRunSession s, Path p) throws IOException {
		Path tmp = p.resolveSibling(p.getFileName() + ".tmp");
		try (OutputStream fo = Files.newOutputStream(tmp);
			 DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(fo, 1 << 16), 1 << 16))) {
			out.writeUTF(FORMAT);
			List<String> names = s.worldNames();
			out.writeInt(names.size());
			for (String n : names) out.writeUTF(n);
			out.writeInt(DryRunCategory.COUNT);
			out.writeInt(DryRunPoint.SERVER_COUNT);
			out.writeInt(DryRunPoint.WORLD_COUNT);
			out.writeInt(s.ticks().size());
			for (DryRunSession.TickRecord t : s.ticks()) {
				out.writeInt(t.index());
				for (long v : t.serverPhases()) out.writeLong(v);
				out.writeLong(t.records());
				out.writeInt(t.worlds().size());
				for (DryRunSession.WorldTick w : t.worlds()) {
					out.writeInt(w.world());
					for (long v : w.phases()) out.writeLong(v);
					out.writeInt(w.blob().length);
					out.write(w.blob());
				}
			}
		}
		Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
	}

	static final String RAW_FORMAT = "gzip; DataOutputStream (big-endian): UTF формат; int число миров, UTF имена; "
		+ "int число категорий; int число фаз сервера; int число фаз мира; int число тиков; на тик: int номер, long[фазы "
		+ "сервера] нс, long записей, int число миров; на мир: int номер мира, long[фазы мира] нс, int длина, байты чанков "
		+ "(ChunkCostCodec: varint число чанков; на чанк zigzag-varint dx, dz от прошлого чанка, байт-маска категорий, "
		+ "varint нс по каждой категории маски). Порядок категорий и фаз — массивы categories, serverPhases, worldPhases.";

	// ---------- JSON ----------

	static JsonObject json(DryRunSession s, DryRunAnalysis.Result r, String rawName) {
		JsonObject o = new JsonObject();
		o.addProperty("format", FORMAT);
		o.addProperty("label", s.label());
		o.addProperty("startedAt", Instant.ofEpochMilli(s.startedAtMillis()).toString());
		o.addProperty("collectedAt", Instant.ofEpochMilli(s.collectedAtMillis()).toString());
		o.addProperty("ticks", r.ticks());
		o.addProperty("targetTicks", s.targetTicks());
		o.addProperty("stopReason", s.stopReason());
		JsonObject meta = new JsonObject();
		s.meta().forEach(meta::addProperty);
		o.add("meta", meta);
		JsonArray cats = new JsonArray();
		for (DryRunCategory c : DryRunCategory.values()) {
			JsonObject co = new JsonObject();
			co.addProperty("id", c.id());
			co.addProperty("ru", c.ru());
			co.addProperty("stage2", c.stage2());
			co.addProperty("stage3", c.stage3());
			cats.add(co);
		}
		o.add("categories", cats);
		o.add("serverPhases", ids(DryRunPoint.Kind.SERVER));
		o.add("worldPhases", ids(DryRunPoint.Kind.WORLD));
		o.add("areaSizes", ints(AreaSim.SIZES));
		o.add("lockRadii", ints(AreaSim.RADII));
		o.add("threads", ints(AreaSim.THREADS));
		o.addProperty("conflict", "области конфликтуют, если номера отличаются не больше чем на 2r по обеим осям (замок (2r+1)×(2r+1), r — lockRadii; ключи вариантов: «8» — r = 1, «4r2» — r = 2)");
		o.addProperty("schedule", "жадное: свободный поток берёт самую дорогую не конфликтующую с выполняющимися область, "
			+ "нет такой — ждёт; время фазы — конец последней области");
		o.addProperty("predictedTick", "тик мира − областная работа варианта + время фазы");

		JsonObject server = new JsonObject();
		server.add("tickMs", stats(r.serverTick()));
		server.add("worldsMs", stats(r.worlds()));
		server.add("connectionMs", stats(r.connection()));
		server.add("sendChunksMs", stats(r.sendChunks()));
		o.add("server", server);

		JsonObject oh = new JsonObject();
		oh.addProperty("recordsPerTickMedian", r.overhead().recordsPerTickMedian());
		oh.addProperty("nsPerRecord", round(r.overhead().nsPerRecord()));
		oh.addProperty("msPerTickEstimate", round(r.overhead().msPerTickEstimate()));
		oh.addProperty("shareOfMedianTick", round(r.overhead().shareOfMedianTick()));
		o.add("overhead", oh);

		JsonObject pts = new JsonObject();
		for (DryRunPoint p : DryRunPoint.values()) {
			JsonObject po = new JsonObject();
			po.addProperty("where", p.where());
			po.addProperty("calls", r.pointCalls()[p.ordinal()]);
			pts.add(p.id(), po);
		}
		o.add("points", pts);

		JsonArray worlds = new JsonArray();
		for (DryRunAnalysis.WorldResult w : r.worldResults()) worlds.add(world(w));
		o.add("worlds", worlds);

		if (s.syncLoads() != null) o.add("syncLoads", SyncLoadReport.json(s.syncLoads().result()));

		JsonObject raw = new JsonObject();
		raw.addProperty("file", rawName);
		raw.addProperty("format", RAW_FORMAT);
		o.add("raw", raw);
		return o;
	}

	private static JsonObject world(DryRunAnalysis.WorldResult w) {
		JsonObject o = new JsonObject();
		o.addProperty("name", w.name());
		o.addProperty("ticks", w.ticks());
		o.add("worldTickMs", stats(w.worldTick()));
		JsonObject cm = new JsonObject();
		for (DryRunCategory c : DryRunCategory.values()) cm.addProperty(c.id(), round(w.catMeanMs()[c.ordinal()]));
		o.add("categoriesMeanMs", cm);
		JsonObject pm = new JsonObject();
		for (DryRunPoint p : DryRunPoint.values()) if (p.kind() == DryRunPoint.Kind.WORLD) pm.addProperty(p.id(), round(w.phaseMeanMs()[p.slot()]));
		o.add("phasesMeanMs", pm);
		JsonArray rec = new JsonArray();
		for (DryRunAnalysis.Reconcile x : w.reconcile()) {
			JsonObject ro = new JsonObject();
			ro.addProperty("phase", x.phase().id());
			ro.add("categories", catIds(x.catMask()));
			ro.addProperty("categoriesMeanMs", round(x.catMeanMs()));
			ro.addProperty("phaseMeanMs", round(x.phaseMeanMs()));
			ro.addProperty("ratio", round(x.ratio()));
			rec.add(ro);
		}
		o.add("reconcile", rec);
		JsonObject aw = new JsonObject(), share = new JsonObject(), sim = new JsonObject();
		for (DryRunCategory.Variant v : DryRunCategory.Variant.values()) {
			aw.add(v.id(), stats(w.areaWork()[v.ordinal()]));
			share.addProperty(v.id(), round(w.areaShare()[v.ordinal()]));
			JsonObject vs = new JsonObject();
			for (int si = 0; si < AreaSim.SIZES.length; si++) {
				JsonObject ss = new JsonObject();
				for (int pi = 0; pi < AreaSim.THREADS.length; pi++) {
					DryRunAnalysis.Combo c = w.combos()[v.ordinal()][si][pi];
					JsonObject co = new JsonObject();
					co.addProperty("phaseMedianMs", round(c.phaseMedianMs()));
					co.addProperty("phaseP95Ms", round(c.phaseP95Ms()));
					co.addProperty("speedupMedian", round(c.speedupMedian()));
					co.addProperty("speedupTotal", round(c.speedupTotal()));
					co.addProperty("lowerBoundMedianMs", round(c.lowerMedianMs()));
					co.addProperty("idealMedianMs", round(c.idealMedianMs()));
					co.addProperty("predictedTickMedianMs", round(c.predictedTickMedianMs()));
					co.addProperty("predictedTickP95Ms", round(c.predictedTickP95Ms()));
					ss.add(String.valueOf(AreaSim.THREADS[pi]), co);
				}
				vs.add(AreaSim.label(si), ss);
			}
			sim.add(v.id(), vs);
		}
		o.add("areaWorkMs", aw);
		o.add("areaShareOfWorldTick", share);
		o.add("mainEntitiesMs", stats(w.mainEntities()));
		o.add("sim", sim);
		JsonObject areas = new JsonObject(), tops = new JsonObject();
		for (int si = 0; si < AreaSim.SIZES.length; si++) {
			DryRunAnalysis.AreaStats a = w.areas()[si];
			JsonObject ao = new JsonObject();
			ao.addProperty("activeMedian", a.activeMedian());
			ao.addProperty("activeP95", a.activeP95());
			ao.addProperty("largestGroupMedian", a.largestGroupMedian());
			ao.addProperty("largestGroupP95", a.largestGroupP95());
			ao.addProperty("costliestGroupShareMedian", round(a.costliestGroupShareMedian()));
			ao.addProperty("maxWindowShareMedian", round(a.windowShareMedian()));
			ao.addProperty("maxAreaShareMedian", round(a.maxAreaShareMedian()));
			areas.add(AreaSim.label(si), ao);
			JsonArray ta = new JsonArray();
			for (DryRunAnalysis.TopArea t : w.top().get(si)) {
				JsonObject to = new JsonObject();
				to.addProperty("ax", t.ax());
				to.addProperty("az", t.az());
				to.addProperty("centerX", t.centerX());
				to.addProperty("centerZ", t.centerZ());
				to.addProperty("share", round(t.share()));
				to.addProperty("msPerTick", round(t.msPerTick()));
				JsonObject tc = new JsonObject();
				for (DryRunCategory c : DryRunCategory.values()) tc.addProperty(c.id(), round(t.catMsPerTick()[c.ordinal()]));
				to.add("categoriesMsPerTick", tc);
				ta.add(to);
			}
			tops.add(AreaSim.label(si), ta);
		}
		o.add("areas", areas);
		o.add("topAreas", tops);
		o.add("perTick", perTick(w.perTick()));
		return o;
	}

	private static JsonObject perTick(DryRunAnalysis.PerTick p) {
		JsonObject o = new JsonObject();
		o.add("tick", ints(p.tick()));
		o.add("worldTickNs", longs(p.worldTick()));
		JsonObject cats = new JsonObject();
		for (DryRunCategory c : DryRunCategory.values()) cats.add(c.id(), longs(p.cats()[c.ordinal()]));
		o.add("categoriesNs", cats);
		JsonObject ph = new JsonObject();
		for (DryRunPoint pt : DryRunPoint.values()) if (pt.kind() == DryRunPoint.Kind.WORLD) ph.add(pt.id(), longs(p.phases()[pt.slot()]));
		o.add("phasesNs", ph);
		JsonObject aw = new JsonObject(), sp = new JsonObject();
		for (DryRunCategory.Variant v : DryRunCategory.Variant.values()) {
			aw.add(v.id(), longs(p.areaWork()[v.ordinal()]));
			JsonObject vs = new JsonObject();
			for (int si = 0; si < AreaSim.SIZES.length; si++) {
				JsonObject ss = new JsonObject();
				for (int pi = 0; pi < AreaSim.THREADS.length; pi++) ss.add(String.valueOf(AreaSim.THREADS[pi]), longs(p.makespan()[v.ordinal()][si][pi]));
				vs.add(AreaSim.label(si), ss);
			}
			sp.add(v.id(), vs);
		}
		o.add("areaWorkNs", aw);
		o.add("phaseNs", sp);
		JsonObject act = new JsonObject(), big = new JsonObject();
		for (int si = 0; si < AreaSim.SIZES.length; si++) {
			act.add(AreaSim.label(si), ints(p.active()[si]));
			big.add(AreaSim.label(si), ints(p.largestGroup()[si]));
		}
		o.add("activeAreas", act);
		o.add("largestGroup", big);
		return o;
	}

	private static JsonObject stats(DryRunAnalysis.Stats s) {
		JsonObject o = new JsonObject();
		o.addProperty("median", round(s.median()));
		o.addProperty("p95", round(s.p95()));
		o.addProperty("max", round(s.max()));
		o.addProperty("mean", round(s.mean()));
		return o;
	}

	private static JsonArray ids(DryRunPoint.Kind k) {
		JsonArray a = new JsonArray();
		for (DryRunPoint p : DryRunPoint.values()) if (p.kind() == k) a.add(p.id());
		return a;
	}

	private static JsonArray catIds(int mask) {
		JsonArray a = new JsonArray();
		for (DryRunCategory c : DryRunCategory.values()) if ((mask & (1 << c.ordinal())) != 0) a.add(c.id());
		return a;
	}

	private static JsonArray ints(int[] v) {
		JsonArray a = new JsonArray();
		for (int x : v) a.add(x);
		return a;
	}

	private static JsonArray longs(long[] v) {
		JsonArray a = new JsonArray();
		for (long x : v) a.add(x);
		return a;
	}

	private static double round(double v) {
		return Math.round(v * 1000.0) / 1000.0;
	}

	// ---------- Markdown ----------

	static String markdown(DryRunSession s, DryRunAnalysis.Result r, String jsonName, String rawName) {
		StringBuilder b = new StringBuilder();
		b.append("# Сухой прогон rozb-threads").append(s.label().isEmpty() ? "" : " «" + s.label() + "»").append("\n\n");
		b.append("Этап 0, сухой прогон: обычный тик, мод меряет время каждой будущей работы ")
			.append("области с привязкой к чанку и считает, сколько заняла бы фаза областей. Начало ")
			.append(Instant.ofEpochMilli(s.startedAtMillis())).append(", тиков ").append(r.ticks()).append(" из ")
			.append(s.targetTicks()).append(" (").append(s.stopReason()).append("). Данные — `").append(jsonName)
			.append("`, сырые для пересчёта — `").append(rawName).append("`.\n\n");
		b.append("Абсолютные миллисекунды — на процессоре машины замера; доли и ускорения переносятся на другую машину ")
			.append("лучше, чем миллисекунды. Конфликт областей — номера отличаются не больше чем на 2 по обеим осям (замок 3×3); ")
			.append("расписание жадное (самая дорогая свободная область первой). «Ускорение» — областная работа в одном ")
			.append("потоке, делённая на время фазы (медиана по тикам). «Прогноз тика» — тик мира минус областная работа ")
			.append("плюс время фазы; он верен, только если при замере не было Async (иначе тик сущностей уже был параллельным, ")
			.append("сумма по сущностям больше их фазы, и прогноз не выводится).\n\n");
		b.append("## Условия\n\n| | |\n|---|---|\n");
		for (Map.Entry<String, String> e : s.meta().entrySet()) b.append("| ").append(e.getKey()).append(" | ").append(e.getValue()).append(" |\n");
		b.append("\n## Сервер\n\n| мс | медиана | 95% | максимум | среднее |\n|---|---|---|---|---|\n");
		row(b, "тик сервера", r.serverTick());
		row(b, "тики миров, сумма", r.worlds());
		row(b, "сеть и тик игроков (`tickConnection`)", r.connection());
		row(b, "отправка чанков", r.sendChunks());
		DryRunAnalysis.Overhead oh = r.overhead();
		b.append("\nНакладные расходы замера (оценка): записей за тик ").append(f0(oh.recordsPerTickMedian()))
			.append(" (медиана), одна запись ≈ ").append(f1(oh.nsPerRecord())).append(" нс → ≈ ")
			.append(f2(oh.msPerTickEstimate())).append(" мс за тик, ").append(pct(oh.shareOfMedianTick()))
			.append(" медианы тика сервера.\n");

		for (DryRunAnalysis.WorldResult w : r.worldResults()) {
			if (w.areaWork()[DryRunCategory.Variant.STAGE3.ordinal()].max() == 0 && w.worldTick().median() < 0.05) {
				b.append("\n## Мир ").append(w.name()).append("\n\nТиков ").append(w.ticks())
					.append(", работы в чанках нет, медиана тика ").append(f2(w.worldTick().median())).append(" мс.\n");
				continue;
			}
			worldMd(b, w, async(s));
		}
		if (s.syncLoads() != null) SyncLoadReport.markdown(b, s.syncLoads().result());
		b.append("\n## Точки внедрения\n\nВызовов за сбор (0 — точка не применилась или такой работы не было).\n\n")
			.append("| точка | где | вызовов |\n|---|---|---|\n");
		for (DryRunPoint p : DryRunPoint.values()) {
			b.append("| ").append(p.id()).append(" | ").append(p.where()).append(" | ").append(r.pointCalls()[p.ordinal()]).append(" |\n");
		}
		return b.toString();
	}

	/** Был ли при замере Async: тогда тик сущностей уже шёл параллельно и прогноз тика не считается. */
	static boolean async(DryRunSession s) {
		return s.meta().getOrDefault(ASYNC_KEY, "").startsWith("да");
	}

	/** Ключ условия «Async загружен» в {@link DryRunSession#meta()}; значение начинается с «да» или «нет». */
	public static final String ASYNC_KEY = "Async загружен";

	private static void worldMd(StringBuilder b, DryRunAnalysis.WorldResult w, boolean async) {
		int s3 = DryRunCategory.Variant.STAGE3.ordinal(), s2 = DryRunCategory.Variant.STAGE2.ordinal();
		b.append("\n## Мир ").append(w.name()).append("\n\nТиков: ").append(w.ticks()).append(".\n\n");
		b.append("| мс за тик | медиана | 95% | максимум | среднее |\n|---|---|---|---|---|\n");
		row(b, "тик мира", w.worldTick());
		row(b, "областная работа в одном потоке, этап 3", w.areaWork()[s3]);
		row(b, "областная работа в одном потоке, этап 2", w.areaWork()[s2]);
		row(b, "сущности главного потока", w.mainEntities());
		b.append("\nДоля областной работы в тике мира: этап 3 — ").append(pct(w.areaShare()[s3])).append(", этап 2 — ")
			.append(pct(w.areaShare()[s2])).append(".\n\n");
		b.append("### Категории и фазы (среднее за тик)\n\n| категория | мс | доля тика мира |\n|---|---|---|\n");
		double tick = w.worldTick().mean();
		for (DryRunCategory c : DryRunCategory.values()) {
			b.append("| ").append(c.ru()).append(c.stage3() ? "" : " (не в области)").append(" | ")
				.append(f3(w.catMeanMs()[c.ordinal()])).append(" | ").append(pct(tick == 0 ? 0 : w.catMeanMs()[c.ordinal()] / tick)).append(" |\n");
		}
		b.append("\n| фаза тика мира | мс | доля тика мира |\n|---|---|---|\n");
		for (DryRunPoint p : DryRunPoint.values()) {
			if (p.kind() != DryRunPoint.Kind.WORLD) continue;
			double v = w.phaseMeanMs()[p.slot()];
			b.append("| ").append(p.where()).append(" | ").append(f3(v)).append(" | ").append(pct(tick == 0 ? 0 : v / tick)).append(" |\n");
		}
		b.append("\nНе уходит в области: трекер (`ChunkMap.tick`), остаток `tickChunks` (createState, особые спавнеры), ")
			.append("управление сущностями, рассылка block events, сеть — разница между тиком мира и суммой категорий.\n\n");
		b.append("Сверка: сумма записей по чанкам против времени фазы (меньше 1 — обвязка фазы: обход списков, ")
			.append("проверки, задачи чанков C2ME посреди тика; больше 1 — работа шла в нескольких потоках).\n\n")
			.append("| фаза | категории, мс | фаза, мс | отношение |\n|---|---|---|---|\n");
		for (DryRunAnalysis.Reconcile x : w.reconcile()) {
			StringBuilder cs = new StringBuilder();
			for (DryRunCategory c : DryRunCategory.values()) if ((x.catMask() & (1 << c.ordinal())) != 0) cs.append(cs.isEmpty() ? "" : " + ").append(c.id());
			b.append("| ").append(x.phase().id()).append(" (").append(cs).append(") | ").append(f3(x.catMeanMs())).append(" | ")
				.append(f3(x.phaseMeanMs())).append(" | ").append(f3(x.ratio())).append(" |\n");
		}
		for (DryRunCategory.Variant v : new DryRunCategory.Variant[]{DryRunCategory.Variant.STAGE3, DryRunCategory.Variant.STAGE2}) {
			b.append("\n### ").append(capital(v.ru())).append("\n\n")
				.append("| область, чанков | потоков | фаза, медиана мс | фаза, 95% мс | ускорение (медиана) | ускорение (по сумме) | ")
				.append("нижняя граница, мс | идеал без конфликтов, мс | прогноз тика мира, медиана мс | прогноз, 95% мс |\n")
				.append("|---|---|---|---|---|---|---|---|---|---|\n");
			for (int si = 0; si < AreaSim.SIZES.length; si++) {
				for (int pi = 0; pi < AreaSim.THREADS.length; pi++) {
					DryRunAnalysis.Combo c = w.combos()[v.ordinal()][si][pi];
					b.append("| ").append(AreaSim.label(si)).append(" | ").append(AreaSim.THREADS[pi]).append(" | ")
						.append(f2(c.phaseMedianMs())).append(" | ").append(f2(c.phaseP95Ms())).append(" | ×")
						.append(f2(c.speedupMedian())).append(" | ×").append(f2(c.speedupTotal())).append(" | ")
						.append(f2(c.lowerMedianMs())).append(" | ").append(f2(c.idealMedianMs())).append(" | ")
						.append(async ? "—" : f2(c.predictedTickMedianMs())).append(" | ")
						.append(async ? "—" : f2(c.predictedTickP95Ms())).append(" |\n");
				}
			}
		}
		b.append("\n### Области за тик (работа этапа 3)\n\nГруппа — области, связанные конфликтами по цепочке: внутри ")
			.append("неё замки мешают друг другу.\n\n")
			.append("| область, чанков | активных, медиана | активных, 95% | в самой большой группе, медиана | 95% | ")
			.append("доля работы самой дорогой группы | доля самого дорогого окна 3×3 | доля самой дорогой области |\n")
			.append("|---|---|---|---|---|---|---|---|\n");
		for (int si = 0; si < AreaSim.SIZES.length; si++) {
			DryRunAnalysis.AreaStats a = w.areas()[si];
			b.append("| ").append(AreaSim.label(si)).append(" | ").append(f0(a.activeMedian())).append(" | ")
				.append(f0(a.activeP95())).append(" | ").append(f0(a.largestGroupMedian())).append(" | ")
				.append(f0(a.largestGroupP95())).append(" | ").append(pct(a.costliestGroupShareMedian())).append(" | ")
				.append(pct(a.windowShareMedian())).append(" | ").append(pct(a.maxAreaShareMedian())).append(" |\n");
		}
		for (int si = 0; si < AreaSim.SIZES.length; si++) {
			if (AreaSim.SIZES[si] != MAIN_SIZE || AreaSim.RADII[si] != 1) continue;
			b.append("\n### Топ-").append(DryRunAnalysis.TOP).append(" областей ").append(MAIN_SIZE).append("×").append(MAIN_SIZE)
				.append(" чанков\n\nДоля — от всей работы этапа 3 за сбор; категории — мс за тик.\n\n")
				.append("| # | область | центр, блоки | доля | мс за тик");
			for (DryRunCategory c : DryRunCategory.values()) b.append(" | ").append(c.id());
			b.append(" |\n|---|---|---|---|---");
			for (int k = 0; k < DryRunCategory.COUNT; k++) b.append("|---");
			b.append("|\n");
			int i = 1;
			for (DryRunAnalysis.TopArea t : w.top().get(si)) {
				b.append("| ").append(i++).append(" | ").append(t.ax()).append(", ").append(t.az()).append(" | ")
					.append(t.centerX()).append(", ").append(t.centerZ()).append(" | ").append(pct(t.share())).append(" | ")
					.append(f2(t.msPerTick()));
				for (DryRunCategory c : DryRunCategory.values()) b.append(" | ").append(f2(t.catMsPerTick()[c.ordinal()]));
				b.append(" |\n");
			}
		}
	}

	private static void row(StringBuilder b, String name, DryRunAnalysis.Stats s) {
		b.append("| ").append(name).append(" | ").append(f2(s.median())).append(" | ").append(f2(s.p95())).append(" | ")
			.append(f2(s.max())).append(" | ").append(f2(s.mean())).append(" |\n");
	}

	private static String capital(String s) {
		return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
	}

	static String f0(double v) {
		return String.format(RU, "%.0f", v);
	}

	static String f1(double v) {
		return String.format(RU, "%.1f", v);
	}

	static String f2(double v) {
		return String.format(RU, "%.2f", v);
	}

	static String f3(double v) {
		return String.format(RU, "%.3f", v);
	}

	static String pct(double v) {
		return String.format(RU, "%.1f%%", v * 100);
	}

	// ---------- status ----------

	/** Строки ответа {@code /threads dryrun status}. */
	public static List<String> status(DryRunSession s) {
		List<String> out = new ArrayList<>();
		if (s == null) {
			out.add("Сухой прогон не запускался. Запуск: /threads dryrun start <тиков> [метка]");
			return out;
		}
		String name = "Сухой прогон" + (s.label().isEmpty() ? "" : " «" + s.label() + "»");
		switch (s.state()) {
			case WAITING -> out.add(name + ": " + s.state().ru() + ", тиков " + s.targetTicks());
			case COLLECTING -> out.add(name + ": " + s.state().ru() + ", тиков " + s.encodedTicks() + " из " + s.targetTicks()
				+ ", данных " + s.bytes() / (1 << 20) + " МБ из " + s.byteBudget() / (1 << 20)
				+ (s.syncLoads() != null ? "; счётчик загрузок из тика включён" : ""));
			case ANALYZING -> out.add(name + ": " + s.state().ru() + " (" + s.stopReason() + "), тиков " + s.encodedTicks());
			case FAILED -> out.add(name + ": " + s.state().ru() + " — " + s.error());
			case DONE -> {
				DryRunAnalysis.Result r = s.result();
				out.add(name + ": готов, тиков " + r.ticks() + " (" + s.stopReason() + "); тик сервера медиана "
					+ f2(r.serverTick().median()) + " мс, 95% " + f2(r.serverTick().p95()) + " мс");
				out.addAll(summary(r, async(s)));
				if (s.syncLoads() != null) out.add(SyncLoadReport.line(s.syncLoads().result()));
				for (Path p : s.files()) out.add("  " + p);
			}
		}
		if (s.state() != DryRunSession.State.WAITING) {
			long[] calls = s.state() == DryRunSession.State.DONE ? s.result().pointCalls() : s.pointCalls();
			List<String> silent = new ArrayList<>();
			for (DryRunPoint p : DryRunPoint.values()) if (calls[p.ordinal()] == 0) silent.add(p.id());
			out.add("Точки внедрения: сработали " + (DryRunPoint.COUNT - silent.size()) + " из " + DryRunPoint.COUNT
				+ (silent.isEmpty() ? "" : "; ни разу: " + String.join(", ", silent)
				+ " (не применилась или такой работы не было)"));
		}
		return out;
	}

	/** Краткий итог по мирам с работой: доля областной работы, фаза при области 8 и 4 потоках, лучшая комбинация. */
	static List<String> summary(DryRunAnalysis.Result r, boolean async) {
		List<String> out = new ArrayList<>();
		int si8 = indexOf(AreaSim.SIZES, MAIN_SIZE), pi4 = indexOf(AreaSim.THREADS, MAIN_THREADS);
		for (DryRunAnalysis.WorldResult w : r.worldResults()) {
			int s3 = DryRunCategory.Variant.STAGE3.ordinal(), s2 = DryRunCategory.Variant.STAGE2.ordinal();
			if (w.areaWork()[s3].mean() < 0.05) continue; // меньше 0,05 мс за тик — мир без игроков, в сводке шум
			DryRunAnalysis.Combo c3 = w.combos()[s3][si8][pi4], c2 = w.combos()[s2][si8][pi4];
			out.add("  " + w.name() + ": тик мира медиана " + f2(w.worldTick().median()) + " мс; областная работа (этап 3) "
				+ f2(w.areaWork()[s3].median()) + " мс = " + pct(w.areaShare()[s3]) + " тика");
			out.add("    область " + MAIN_SIZE + ", " + MAIN_THREADS + " потока: этап 3 — фаза " + f2(c3.phaseMedianMs())
				+ " мс, ×" + f2(c3.speedupMedian()) + tick(c3, async) + "; этап 2 — фаза " + f2(c2.phaseMedianMs()) + " мс, ×"
				+ f2(c2.speedupMedian()) + tick(c2, async));
			int bs = 0;
			for (int si = 0; si < AreaSim.SIZES.length; si++) {
				if (w.combos()[s3][si][pi4].speedupMedian() > w.combos()[s3][bs][pi4].speedupMedian()) bs = si;
			}
			out.add("    лучший размер при " + MAIN_THREADS + " потоках (этап 3): " + AreaSim.label(bs) + " чанков, ×"
				+ f2(w.combos()[s3][bs][pi4].speedupMedian()) + "; в самой большой группе медиана "
				+ f0(w.areas()[si8].largestGroupMedian()) + " из " + f0(w.areas()[si8].activeMedian()) + " областей " + MAIN_SIZE);
		}
		if (out.isEmpty()) out.add("  работы в чанках не было — нет игроков или миры заморожены");
		return out;
	}

	private static String tick(DryRunAnalysis.Combo c, boolean async) {
		return async ? "" : ", тик ≈ " + f2(c.predictedTickMedianMs()) + " мс";
	}

	private static int indexOf(int[] a, int v) {
		for (int i = 0; i < a.length; i++) if (a[i] == v) return i;
		return 0;
	}
}
