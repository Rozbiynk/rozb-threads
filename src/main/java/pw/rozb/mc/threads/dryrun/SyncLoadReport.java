package pw.rozb.mc.threads.dryrun;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.List;

/** Раздел «Загрузки из тика» в итогах сухого прогона: Markdown, JSON и строка для {@code status}. Чистая Java. */
final class SyncLoadReport {
	private SyncLoadReport() {
	}

	static final String METHOD = "Счётчик — HEAD и RETURN `ServerChunkCache.getChunk(int,int,ChunkStatus,boolean)` (приоритет 900, раньше "
		+ "HEAD-обработчиков C2ME и Async). На главном потоке событие — вызов, в котором сработал медленный путь: "
		+ "`runDistanceManagerUpdates` (holder нет или уровень ниже — тикет и загрузка) или `managedBlock` с неготовым "
		+ "условием (ожидание), либо `load=false` вернул `null`. Быстрый путь (кэш на 4 чанка Lithium, готовое будущее holder) "
		+ "событием не считается. На других потоках (пул Async, свои потоки модов) событие — нет готового чанка в holder "
		+ "(как `tryGetChunk` Async); время ожидания — по будущему, которое главный поток создал для этого чанка. "
		+ "«Точка безопасности» — событие с `load=true` (тикет или ожидание) на главном потоке в рамке категории, которая на "
		+ "этапе 2 уходит в области: сущности, тик чанка, спавн. Расстояние — по Чебышёву в чанках от чанка рамки (позиция "
		+ "сущности до тика, тикаемый чанк) до запрошенного; «в замке 3×3» — запрошенный чанк в той же или соседней области.";

	// ---------- Markdown ----------

	static void markdown(StringBuilder b, SyncLoadStats.Result r) {
		b.append("\n## Загрузки из тика (точки безопасности этапа 2)\n\n").append(METHOD).append("\n\n");
		b.append("Тиков: ").append(r.ticks()).append(".\n\n");
		b.append("| за тик | среднее | 95% | максимум | тиков, где не 0 |\n|---|---|---|---|---|\n");
		series(b, "**точки безопасности** (load=true, сущности / тик чанка / спавн)", r.safety(), 2);
		series(b, "все load=true мимо быстрого пути, главный поток (без вложенных)", r.loadMain(), 2);
		series(b, "из событий главного потока — с ожиданием в managedBlock", r.waitMain(), 2);
		series(b, "load=false → null, главный поток", r.nullMain(), 2);
		series(b, "время точек безопасности, мс", r.safetyMs(), 3);
		series(b, "время всех load=true главного потока, мс", r.loadMs(), 3);
		series(b, "вызовов getChunk на главном потоке", r.mainCalls(), 0);
		series(b, "другие потоки: неготовых load=true", r.offLoad(), 2);
		series(b, "другие потоки: неготовых load=false", r.offNoLoad(), 2);
		series(b, "другие потоки: вызовов getChunk", r.offCalls(), 0);

		b.append("\nДлительность одного события, мс (от первого признака медленного пути до возврата):\n\n")
			.append("| | событий | медиана | 95% | 99% | максимум | среднее |\n|---|---|---|---|---|---|---|\n");
		dur(b, "точки безопасности", r.safetyDur());
		dur(b, "все load=true главного потока", r.loadDur());
		dur(b, "ожидание потока пула (Async)", r.offWaitDur());
		b.append("\n| длительность | точки безопасности | все load=true |\n|---|---|---|\n");
		for (int i = 0; i < SyncLoadStats.DUR_RU.length; i++) {
			b.append("| ").append(SyncLoadStats.DUR_RU[i]).append(" | ").append(r.durHist()[0][i]).append(" | ")
				.append(r.durHist()[1][i]).append(" |\n");
		}

		b.append("\n### По контексту и исходу\n\n| load | контекст | исход | событий | за тик | с ожиданием | среднее, мс | максимум, мс |\n")
			.append("|---|---|---|---|---|---|---|---|\n");
		for (SyncLoadStats.Row row : r.rows()) {
			b.append("| ").append(row.load()).append(" | ").append(SyncLoadStats.ctxRu(row.ctx()))
				.append(SyncLoadStats.areaStage2(row.ctx()) ? " *(область)*" : "").append(" | ")
				.append(SyncLoadStats.outRu(row.outcome())).append(" | ").append(row.count()).append(" | ")
				.append(DryRunReport.f3(r.ticks() == 0 ? 0 : (double) row.count() / r.ticks())).append(" | ")
				.append(row.blocked()).append(" | ").append(DryRunReport.f3(row.meanMs())).append(" | ")
				.append(DryRunReport.f3(row.maxMs())).append(" |\n");
		}

		b.append("\n### По статусу\n\n| load | статус | ");
		for (int o = 0; o < SyncLoadStats.OUT_COUNT; o++) b.append(SyncLoadStats.outId(o)).append(" | ");
		b.append("\n|---|---|");
		for (int o = 0; o < SyncLoadStats.OUT_COUNT; o++) b.append("---|");
		b.append("\n");
		for (int l = 1; l >= 0; l--) {
			for (int st = 0; st < SyncLoadStats.ST_COUNT; st++) {
				long sum = 0;
				for (long v : r.byStatus()[l][st]) sum += v;
				if (sum == 0) continue;
				b.append("| ").append(l == 1).append(" | ").append(SyncLoadStats.statusId(st)).append(" | ");
				for (int o = 0; o < SyncLoadStats.OUT_COUNT; o++) b.append(r.byStatus()[l][st][o]).append(" | ");
				b.append("\n");
			}
		}

		b.append("\n### Расстояние до запрошенного чанка (load=true, есть рамка)\n\n| контекст | событий | ");
		for (String d : SyncLoadStats.DIST_RU) b.append(d).append(" | ");
		for (int sz : SyncLoadStats.LOCK_SIZES) b.append("в замке 3×3 обл. ").append(sz).append(" | ");
		b.append("\n|---|---|");
		for (int i = 0; i < SyncLoadStats.DIST_RU.length + SyncLoadStats.LOCK_SIZES.length; i++) b.append("---|");
		b.append("\n");
		for (int c = 0; c < SyncLoadStats.CTX_COUNT; c++) {
			long n = r.withPos()[c];
			if (n == 0) continue;
			b.append("| ").append(SyncLoadStats.ctxRu(c)).append(" | ").append(n).append(" | ");
			for (long v : r.dist()[c]) b.append(v).append(" | ");
			for (int i = 0; i < SyncLoadStats.LOCK_SIZES.length; i++) b.append(DryRunReport.pct((double) r.lockFit()[c][i] / n)).append(" | ");
			b.append("\n");
		}

		boolean anyOutside = false;
		for (long v : r.outsideWaits()) anyOutside |= v > 0;
		if (anyOutside) {
			b.append("\nОжидания очереди чанков вне `getChunk` (главный поток, например `getChunkFuture`):\n\n")
				.append("| контекст | ожиданий | всего, мс |\n|---|---|---|\n");
			for (int c = 0; c < SyncLoadStats.CTX_COUNT; c++) {
				if (r.outsideWaits()[c] == 0) continue;
				b.append("| ").append(SyncLoadStats.ctxRu(c)).append(" | ").append(r.outsideWaits()[c]).append(" | ")
					.append(DryRunReport.f2(r.outsideWaitNs()[c] / 1e6)).append(" |\n");
			}
		}

		b.append("\n### Кто просит\n\nПо отобранным стекам: первые ").append(SyncLoadStats.SAMPLE_FIRST)
			.append(" событий каждой группы (load=true главного потока, load=false главного потока, другие потоки), дальше — каждое ")
			.append(SyncLoadStats.SAMPLE_EVERY).append("-е; всего в выборке ").append(r.samples())
			.append(r.droppedSamples() > 0 ? " (сверх предела отброшено " + r.droppedSamples() + ")" : "")
			.append(". Событий по группам: ").append(r.groupEvents()[0]).append(" / ").append(r.groupEvents()[1]).append(" / ")
			.append(r.groupEvents()[2]).append(". Ключ — первый кадр вне обвязки доступа к чанку (`Level`, `LevelReader`, ")
			.append("`ServerChunkCache`…) и через «→» — последний кадр обвязки перед ним.\n");
		sources(b, "Точки безопасности", r.safetyCallers());
		sources(b, "Все события", r.callers());
		b.append("\n#### Полные стеки (8 кадров выше `getChunk`)\n\n| в выборке | load=true | с ожиданием | стек |\n|---|---|---|---|\n");
		for (SyncLoadStats.Source s : r.stacks()) {
			b.append("| ").append(s.samples()).append(" | ").append(s.load()).append(" | ").append(s.blocked()).append(" | `")
				.append(s.key()).append("` |\n");
		}
	}

	private static void sources(StringBuilder b, String title, List<SyncLoadStats.Source> list) {
		b.append("\n#### ").append(title).append("\n\n");
		if (list.isEmpty()) {
			b.append("Нет.\n");
			return;
		}
		b.append("| в выборке | load=true | с ожиданием | время, мс | источник | пример стека |\n|---|---|---|---|---|---|\n");
		for (SyncLoadStats.Source s : list) {
			b.append("| ").append(s.samples()).append(" | ").append(s.load()).append(" | ").append(s.blocked()).append(" | ")
				.append(DryRunReport.f2(s.sumMs())).append(" | `").append(s.key()).append("` | `").append(s.example()).append("` |\n");
		}
	}

	private static void series(StringBuilder b, String name, SyncLoadStats.Series s, int digits) {
		b.append("| ").append(name).append(" | ").append(fmt(s.mean(), digits)).append(" | ").append(fmt(s.p95(), digits))
			.append(" | ").append(fmt(s.max(), digits)).append(" | ").append(DryRunReport.pct(s.nonZeroShare())).append(" |\n");
	}

	private static String fmt(double v, int digits) {
		return switch (digits) {
			case 0 -> DryRunReport.f0(v);
			case 2 -> DryRunReport.f2(v);
			default -> DryRunReport.f3(v);
		};
	}

	private static void dur(StringBuilder b, String name, SyncLoadStats.Durations d) {
		b.append("| ").append(name).append(" | ").append(d.n()).append(" | ").append(DryRunReport.f3(d.median())).append(" | ")
			.append(DryRunReport.f3(d.p95())).append(" | ").append(DryRunReport.f3(d.p99())).append(" | ")
			.append(DryRunReport.f3(d.max())).append(" | ").append(DryRunReport.f3(d.mean())).append(" |\n");
	}

	// ---------- JSON ----------

	static JsonObject json(SyncLoadStats.Result r) {
		JsonObject o = new JsonObject();
		o.addProperty("method", METHOD);
		o.addProperty("ticks", r.ticks());
		JsonObject pt = new JsonObject();
		pt.add("safetyPoints", series(r.safety()));
		pt.add("loadMain", series(r.loadMain()));
		pt.add("waitMain", series(r.waitMain()));
		pt.add("nullMain", series(r.nullMain()));
		pt.add("safetyMs", series(r.safetyMs()));
		pt.add("loadMs", series(r.loadMs()));
		pt.add("mainCalls", series(r.mainCalls()));
		pt.add("offLoad", series(r.offLoad()));
		pt.add("offNoLoad", series(r.offNoLoad()));
		pt.add("offCalls", series(r.offCalls()));
		o.add("perTick", pt);
		JsonObject du = new JsonObject();
		du.add("safety", dur(r.safetyDur()));
		du.add("loadMain", dur(r.loadDur()));
		du.add("offWait", dur(r.offWaitDur()));
		JsonArray hist = new JsonArray();
		for (int i = 0; i < SyncLoadStats.DUR_RU.length; i++) {
			JsonObject h = new JsonObject();
			h.addProperty("bucket", SyncLoadStats.DUR_RU[i]);
			h.addProperty("safety", r.durHist()[0][i]);
			h.addProperty("loadMain", r.durHist()[1][i]);
			hist.add(h);
		}
		du.add("histogram", hist);
		o.add("durationsMs", du);
		JsonArray rows = new JsonArray();
		for (SyncLoadStats.Row row : r.rows()) {
			JsonObject x = new JsonObject();
			x.addProperty("load", row.load());
			x.addProperty("context", SyncLoadStats.ctxId(row.ctx()));
			x.addProperty("areaStage2", SyncLoadStats.areaStage2(row.ctx()));
			x.addProperty("outcome", SyncLoadStats.outId(row.outcome()));
			x.addProperty("count", row.count());
			x.addProperty("blocked", row.blocked());
			x.addProperty("meanMs", row.meanMs());
			x.addProperty("maxMs", row.maxMs());
			rows.add(x);
		}
		o.add("byContext", rows);
		JsonArray st = new JsonArray();
		for (int l = 1; l >= 0; l--) {
			for (int s = 0; s < SyncLoadStats.ST_COUNT; s++) {
				JsonObject x = new JsonObject();
				x.addProperty("load", l == 1);
				x.addProperty("status", SyncLoadStats.statusId(s));
				for (int out = 0; out < SyncLoadStats.OUT_COUNT; out++) x.addProperty(SyncLoadStats.outId(out), r.byStatus()[l][s][out]);
				st.add(x);
			}
		}
		o.add("byStatus", st);
		JsonArray dist = new JsonArray();
		for (int c = 0; c < SyncLoadStats.CTX_COUNT; c++) {
			if (r.withPos()[c] == 0) continue;
			JsonObject x = new JsonObject();
			x.addProperty("context", SyncLoadStats.ctxId(c));
			x.addProperty("events", r.withPos()[c]);
			JsonObject buckets = new JsonObject();
			for (int i = 0; i < SyncLoadStats.DIST_RU.length; i++) buckets.addProperty(SyncLoadStats.DIST_RU[i], r.dist()[c][i]);
			x.add("chebyshevChunks", buckets);
			JsonObject lock = new JsonObject();
			for (int i = 0; i < SyncLoadStats.LOCK_SIZES.length; i++) lock.addProperty(String.valueOf(SyncLoadStats.LOCK_SIZES[i]), r.lockFit()[c][i]);
			x.add("inLock3x3ByAreaSize", lock);
			dist.add(x);
		}
		o.add("distance", dist);
		JsonArray ow = new JsonArray();
		for (int c = 0; c < SyncLoadStats.CTX_COUNT; c++) {
			if (r.outsideWaits()[c] == 0) continue;
			JsonObject x = new JsonObject();
			x.addProperty("context", SyncLoadStats.ctxId(c));
			x.addProperty("waits", r.outsideWaits()[c]);
			x.addProperty("ms", r.outsideWaitNs()[c] / 1e6);
			ow.add(x);
		}
		o.add("outsideGetChunkWaits", ow);
		JsonObject smp = new JsonObject();
		smp.addProperty("first", SyncLoadStats.SAMPLE_FIRST);
		smp.addProperty("every", SyncLoadStats.SAMPLE_EVERY);
		smp.addProperty("samples", r.samples());
		smp.addProperty("dropped", r.droppedSamples());
		JsonArray ge = new JsonArray();
		for (long v : r.groupEvents()) ge.add(v);
		smp.add("groupEvents", ge);
		o.add("sampling", smp);
		o.add("safetyCallers", sources(r.safetyCallers()));
		o.add("callers", sources(r.callers()));
		o.add("stacks", sources(r.stacks()));
		return o;
	}

	private static JsonObject series(SyncLoadStats.Series s) {
		JsonObject o = new JsonObject();
		o.addProperty("mean", s.mean());
		o.addProperty("p95", s.p95());
		o.addProperty("max", s.max());
		o.addProperty("nonZeroShare", s.nonZeroShare());
		return o;
	}

	private static JsonObject dur(SyncLoadStats.Durations d) {
		JsonObject o = new JsonObject();
		o.addProperty("n", d.n());
		o.addProperty("median", d.median());
		o.addProperty("p95", d.p95());
		o.addProperty("p99", d.p99());
		o.addProperty("max", d.max());
		o.addProperty("mean", d.mean());
		return o;
	}

	private static JsonArray sources(List<SyncLoadStats.Source> list) {
		JsonArray a = new JsonArray();
		for (SyncLoadStats.Source s : list) {
			JsonObject x = new JsonObject();
			x.addProperty("key", s.key());
			x.addProperty("samples", s.samples());
			x.addProperty("load", s.load());
			x.addProperty("blocked", s.blocked());
			x.addProperty("ms", s.sumMs());
			x.addProperty("example", s.example());
			a.add(x);
		}
		return a;
	}

	/** Строка для {@code /threads dryrun status} и лога. */
	static String line(SyncLoadStats.Result r) {
		return "  загрузки из тика: точек безопасности за тик " + DryRunReport.f2(r.safety().mean()) + " (95% "
			+ DryRunReport.f0(r.safety().p95()) + ", макс " + DryRunReport.f0(r.safety().max()) + "), их время "
			+ DryRunReport.f3(r.safetyMs().mean()) + " мс/тик; все load=true главного потока "
			+ DryRunReport.f2(r.loadMain().mean()) + "/тик; load=false → null " + DryRunReport.f2(r.nullMain().mean())
			+ "/тик; другие потоки неготовых load=true " + DryRunReport.f2(r.offLoad().mean()) + "/тик";
	}
}
