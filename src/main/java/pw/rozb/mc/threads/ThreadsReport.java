package pw.rozb.mc.threads;

import pw.rozb.mc.threads.tracker.TrackerStats;
import pw.rozb.mc.threads.vmpfix.VmpFixes;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Текст команды {@code /threads} по снимку; чистая Java, чтобы проверять без сервера. */
public final class ThreadsReport {
	private static final Locale RU = Locale.forLanguageTag("ru");

	private ThreadsReport() {
	}

	public static List<String> lines(ThreadsStatus s) {
		return lines(s, ThreadsState.statsOnly(), pw.rozb.mc.threads.debugreport.DebugReporter.target());
	}

	/**
	 * {@code statsOnly} — режим «только статистика»: этапов, кэшей и исправлений нет вовсе (их миксины не ставились),
	 * поэтому вместо их строк — одна строка режима. {@code debugTarget} — куда идёт отладочная отправка
	 * ({@code DebugReporter.target()}), {@code null} — выключена; строка о ней есть в обоих режимах.
	 */
	static List<String> lines(ThreadsStatus s, boolean statsOnly, String debugTarget) {
		List<String> out = new ArrayList<>();
		out.add("rozb-threads " + s.version());
		if (statsOnly) {
			out.add("Режим: только статистика (\"statsOnly\": true) — мод в тик не вмешивается: этапы, кэши, ускорения, "
				+ "исправления VMP и автосохранение со сроком выключены, остальные ключи конфига не действуют");
			out.add(debugLine(debugTarget));
			// счётчик нарушений — как в обычном режиме: его читают сторожа стендов по RCON
			out.add("Нарушения: " + s.violations());
			if (s.configWarnings() > 0) {
				out.add("Конфиг: заменено умолчаниями значений — " + s.configWarnings() + " (подробности в логе при старте)");
			}
			return out;
		}
		var st = s.stages();
		out.add("Этапы: дешёвые правки — кэш createState " + onOff(st.cheap().createStateCache())
			+ ", кэш прав Axiom " + onOff(st.cheap().axiomPermCache())
			+ ", кэш InvRestore " + onOff(st.cheap().invRestoreCache())
			+ ", кэш Ledger " + onOff(st.cheap().ledgerFastLog())
			+ "; трекер " + onOff(st.tracker()) + "; сущности " + onOff(st.entities() && pw.rozb.mc.threads.area.AreaGate.blocked() == null) + "; блоки " + onOff(st.blocks()));
		String blocked = pw.rozb.mc.threads.area.AreaGate.blocked();
		if (blocked != null) out.add("Этап 2.2 (сущности по областям) не включён при старте: " + blocked);
		for (String n : ThreadsConflicts.notes()) out.add("Несовместимый мод: " + n);
		if (st.entities() && blocked == null) {
			String e = pw.rozb.mc.threads.area.AreaGate.entitiesLine(), c = pw.rozb.mc.threads.area.AreaGate.chunksLine();
			out.add("Фаза областей (этап 2.2): " + (e == null ? "итогов ещё нет (первые 1200 тиков миров)" : e));
			if (c != null) out.add("  " + c);
			String why = pw.rozb.mc.threads.area.AreaGate.mainReasonsLine();
			if (why != null) out.add("  " + why);
			String ep = pw.rozb.mc.threads.area.AreaGate.entityProfileLine();
			if (ep != null) out.add("  " + ep);
			String inv = pw.rozb.mc.threads.area.AreaCheck.line();
			if (inv != null) out.add("  " + inv);
			String shake = pw.rozb.mc.threads.area.AreaRuntime.shakeLine();
			if (shake != null) out.add("  Отладка стенда: " + shake);
			String serial = pw.rozb.mc.threads.area.AreaSerial.reason();
			if (serial != null) out.add("  Фаза областей идёт в один поток: " + serial);
			List<String> unread = pw.rozb.mc.threads.area.AreaSerial.unread();
			if (!unread.isEmpty()) out.add("  Счётчики Carpet без присмотра (признак не найден, другая версия мода?): "
				+ String.join(", ", unread));
		}
		out.add("Параметры: область " + s.areaSizeChunks() + " чанков, пул " + s.poolThreads()
			+ " потоков, нарушения — " + s.violationMode().id() + ", период кэша createState " + s.createStateCachePeriodTicks()
			+ " тиков");
		// Счётчик нарушений — в начале: ответ по RCON обрезается на 4096 символов, а сторожа стендов читают его оттуда.
		out.add("Нарушения: " + s.violations());
		out.add(cacheLine(st.cheap().createStateCache(), s.createState()));
		out.add(axiomLine(st.cheap().axiomPermCache(), s.axiomPerm()));
		String invRestore = invRestoreLine(st.cheap().invRestoreCache(), pw.rozb.mc.threads.save.InvRestoreCache.snapshot());
		if (invRestore != null) out.add(invRestore);
		String ledger = ledgerLine(st.cheap().ledgerFastLog(), pw.rozb.mc.threads.ledger.LedgerOptim.snapshot());
		if (ledger != null) out.add(ledger);
		String asyncSave = asyncSaveLine(pw.rozb.mc.threads.save.AsyncSave.snapshot());
		if (asyncSave != null) out.add(asyncSave);
		out.addAll(trackerLines(st.tracker(), s.trackerMode(), s.tracker()));
		out.add(ghostLine(s.fixes().vmpGhostViewers(), s.fixStats()));
		out.add(farSyncLine(s.fixes().vmpFarSync(), s.fixStats()));
		out.add(ticketLevelsLine(s.fixes().vmpTicketLevels(), s.fixStats()));
		String foreign = foreignMixinsLine(ForeignMixinGuards.diagnosticTouches());
		if (foreign != null) out.add(foreign);
		out.add(debugLine(debugTarget));
		if (s.configWarnings() > 0) {
			out.add("Конфиг: заменено умолчаниями значений — " + s.configWarnings() + " (подробности в логе при старте)");
		}
		String lost = notAppliedLine(MixinMarks.notApplied());
		if (lost != null) out.add(lost);
		if (s.phases().isEmpty()) {
			out.add("Время фаз за последнюю минуту: пока пусто");
		} else {
			out.add("Время фаз за последнюю минуту:");
			s.phases().entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(e -> out.add(
				"  " + e.getKey() + ": вызовов " + e.getValue().count() + ", среднее " + ms(e.getValue().avgMs())
					+ ", максимум " + ms(e.getValue().maxMs())));
		}
		if (st.entities() && blocked == null) out.add(pw.rozb.mc.threads.area.AreaHandlers.line());
		if (!s.recentViolations().isEmpty()) {
			out.add("Последние нарушения:");
			for (String p : s.recentViolations()) out.add("  " + p);
		}
		return out;
	}

	/** Строка об отладочной отправке (включена по умолчанию): куда и как выключить, или что выключена. */
	static String debugLine(String target) {
		if (target == null) return "Отладочная отправка (debugReport): выключена — статистика никуда не уходит";
		return "Отладочная отправка (debugReport): включена — сводки тика и сбои уходят на " + target
			+ "; выключить — \"debugReport\": {\"enabled\": false} в config/rozb_threads/config.json и перезапуск";
	}

	/** Строка о не вставших ускорениях ({@link MixinMarks}) или {@code null}, если таких нет. */
	static String notAppliedLine(List<String> lost) {
		if (lost.isEmpty()) return null;
		return "Не встали вставки (" + lost.size() + "; ускорения — без них работа идёт прежним путём): " + String.join("; ", lost);
	}

	public static String text(ThreadsStatus s) {
		return String.join("\n", lines(s));
	}

	/** Строка о кэше createState: применился ли миксин и сколько тиков пересчитано и взято из кэша с запуска. */
	static String cacheLine(boolean on, CreateStateStats.Snapshot c) {
		String head = "Кэш createState: миксин " + c.mark().ru();
		if (c.mark() == CreateStateStats.Mark.NOT_APPLIED) {
			return head + (on ? " — кэш не работает, спавн ванильный" : "");
		}
		if (!on) return head + ", кэш выключен — createState на каждом тике, как в ваниле";
		return head + "; с запуска пересчётов " + c.recomputes() + " (вне очереди " + c.unscheduled() + "), из кэша "
			+ c.reuses();
	}

	/**
	 * Строка о кэше прав Axiom: есть ли Axiom, применился ли миксин, сколько проверок с запуска шло по-настоящему и
	 * сколько взято из кэша, сколько было сбросов; при сверке на стенде — её итог.
	 */
	static String axiomLine(boolean on, AxiomPermStats.Snapshot a) {
		String head = "Кэш прав Axiom: " + a.mark().ru();
		return switch (a.mark()) {
			case ABSENT -> head + " — правки нет";
			case NOT_APPLIED -> head + (on ? " — кэш не работает, права проверяются как без мода" : "");
			case PENDING -> head;
			case APPLIED -> {
				if (!on) yield head + ", кэш выключен — права на каждом тике, как без мода; с запуска проверок " + a.checks();
				String s = head + ", срок " + AxiomPermStats.TTL_MILLIS + " мс, сброс по LuckPerms "
					+ (a.luckPerms() ? "есть" : "нет (LuckPerms не найден)") + "; с запуска настоящих проверок " + a.checks()
					+ ", из кэша " + a.hits() + ", сбросов игрока " + a.playerResets() + ", всех " + a.allResets();
				if (a.discarded() > 0) s += ", не положено после сброса " + a.discarded();
				if (a.verified() > 0) {
					s += "; сверка: " + a.verified() + ", расхождений " + a.mismatches()
						+ (a.mismatches() > 0 ? " (возраст записи до " + a.mismatchMaxAgeMs() + " мс)" : "");
				}
				yield s;
			}
		};
	}

	/** Строка о кэше InvRestore; {@code null}, если мода нет ({@code ABSENT}). */
	static String invRestoreLine(boolean on, pw.rozb.mc.threads.save.InvRestoreCache.Snapshot ir) {
		if (ir.mark() == pw.rozb.mc.threads.save.InvRestoreCache.Mark.ABSENT) return null;
		String head = "Кэш InvRestore: " + ir.mark().ru();
		return switch (ir.mark()) {
			case OFF -> on ? head : head + " в конфиге — сохранение как без мода";
			case ABSENT -> null;
			case PENDING -> head;
			case NOT_APPLIED -> head + (on ? " — кэш не работает, сохранение как без мода" : "");
			case APPLIED -> {
				if (!on) yield head + ", кэш выключен — сохранение как без мода";
				String s = head + "; загрузок " + ir.loads()
					+ ", пропущено без изменений " + ir.skippedClean()
					+ ", фоновых записей " + ir.savedAsync()
					+ " (тегов новых " + ir.encodedNew() + ", из кэша " + ir.reusedTags() + ")"
					+ ", в кэше " + formatBytes(ir.cachedBytes());
				if (ir.evictions() > 0) s += ", сбросов по лимиту " + ir.evictions();
				if (ir.ioErrors() > 0) s += ", ошибок записи " + ir.ioErrors();
				yield s;
			}
		};
	}

	/** Строка о кэше Ledger; {@code null}, если мода нет ({@code ABSENT}). */
	static String ledgerLine(boolean on, pw.rozb.mc.threads.ledger.LedgerOptim.Snapshot ld) {
		if (ld.mark() == pw.rozb.mc.threads.ledger.LedgerOptim.Mark.ABSENT) return null;
		String head = "Кэш Ledger: " + ld.mark().ru();
		return switch (ld.mark()) {
			case OFF -> on ? head : head + " в конфиге — Ledger без правок";
			case ABSENT -> null;
			case PENDING -> head;
			case NOT_APPLIED -> head + (on ? " — кэш не работает, Ledger без правок" : "");
			case APPLIED -> {
				if (!on) yield head + ", кэш выключен — Ledger без правок";
				yield head + "; BlockState: дефолт " + ld.blockStateDefaults() + ", кэш " + ld.blockStateHits()
					+ ", промах " + ld.blockStateMisses() + "; ранних пропусков " + ld.earlyBlacklistSkips()
					+ ", проверок очереди " + ld.queueBlacklistChecks()
					+ (ld.sqliteTuned() ? ", SQLite PRAGMA применены" : "");
			}
		};
	}

	/** Строка о фоновой записи файлов автосохранения ({@code autosave.asyncFiles}); {@code null}, если выключена. */
	static String asyncSaveLine(pw.rozb.mc.threads.save.AsyncSave.Snapshot as) {
		if (!as.configuredOn()) return null;
		String state = as.failed()
			? "отключена после ошибки записи (синхронный режим)"
			: as.active() ? "активна" : "миксин не применился";
		String s = "Фоновая запись автосохранения: " + state + "; игроков " + as.playerSaves()
			+ ", level.dat " + as.levelSaves() + ", барьеров " + as.drains();
		if (as.ioErrors() > 0) s += ", ошибок записи " + as.ioErrors();
		return s;
	}

	/**
	 * Строка об исправлении {@code fixes.vmpGhostViewers}: включено ли, применился ли миксин, сколько раз игроки уходили из
	 * мира и сколько пар «трекер — ушедший игрок» снято (столько призраков VMP оставил бы).
	 */
	static String ghostLine(boolean on, VmpFixes.Snapshot f) {
		String head = "Исправление vmpGhostViewers (вышедший игрок в seenBy): ";
		if (!on) return head + "выключено — вышедший игрок остаётся у трекеров, как у VMP";
		return switch (f.ghostViewers()) {
			case OFF, PENDING -> head + "включено, " + f.ghostViewers().ru();
			case ABSENT -> head + "VMP не найден — исправлять нечего";
			case NOT_APPLIED -> head + "миксин не применился — вышедший игрок остаётся у трекеров, как у VMP";
			case APPLIED -> head + "включено; с запуска уходов из мира " + f.departures() + ", снято пар " + f.ghostPairs()
				+ (f.ghostPairs() > 0 ? " (за один уход до " + f.maxPerDeparture() + ")" : "");
		};
	}

	/** Строка о непроверенных чужих миксинах в критических методах или {@code null}, если стек чистый. */
	static String foreignMixinsLine(List<String> touches) {
		if (touches.isEmpty()) return null;
		return "Непроверенные чужие миксины (" + touches.size() + "): " + String.join("; ", touches);
	}

	/** Строка об исправлении {@code fixes.vmpTicketLevels} (VMP + C2ME). */
	static String ticketLevelsLine(boolean on, VmpFixes.Snapshot f) {
		String head = "Исправление vmpTicketLevels (лишние тикеты VMP->C2ME): ";
		if (!on) return head + "выключено — все обновления тикетов идут в C2ME";
		return switch (f.ticketLevels()) {
			case OFF, PENDING -> head + "включено, " + f.ticketLevels().ru();
			case ABSENT -> head + "не нужно (нет VMP+C2ME или C2ME уже исправлен)";
			case NOT_APPLIED -> head + "миксин не применился — обновления тикетов идут как без правки";
			case APPLIED -> {
				long checked = f.ticketChecks();
				long skipped = f.ticketSkips();
				String pct = checked > 0 ? String.format(Locale.ROOT, " (%.1f%%)", skipped * 100.0 / checked) : "";
				yield head + "включено; проверено " + checked + ", пропущено неизменённых " + skipped + pct;
			}
		};
	}

	/**
	 * Строка об исправлении {@code fixes.vmpFarSync}: включено ли, на месте ли вызовы VMP и сколько раз трекер вне зоны
	 * симуляции дотикан (столько раз клиенты получили позицию, которую VMP не отправил бы).
	 */
	static String farSyncLine(boolean on, VmpFixes.Snapshot f) {
		String head = "Исправление vmpFarSync (позиция сущностей вне зоны симуляции): ";
		if (!on) return head + "выключено — вне зоны трекер не шлёт сдвиги, как у VMP";
		return switch (f.farSync()) {
			case OFF, PENDING -> head + "включено, " + f.farSync().ru() + "; дотикано трекеров вне зоны " + f.farTicks();
			case ABSENT -> head + "VMP не найден — исправлять нечего";
			case NOT_APPLIED -> head + "миксин VMP не применился (фаза трекера исправляет сама); дотикано трекеров вне зоны "
				+ f.farTicks();
			case APPLIED -> head + "включено; с запуска дотикано трекеров вне зоны " + f.farTicks();
		};
	}

	/**
	 * Строки о фазе трекера (этап 1): состояние и причина, режим и пул, за параллельный тик в среднем — игроков, пар,
	 * тиков трекеров, смен видимости, снятий и занятых потоков, реальные типы полей и итог проверки инвариантов.
	 */
	static List<String> trackerLines(boolean on, ThreadsConfig.TrackerMode mode, TrackerStats.Snapshot t) {
		List<String> out = new ArrayList<>();
		if (!on) {
			out.add("Фаза трекера (этап 1): выключена в конфиге — трекер VMP как без мода");
			return out;
		}
		// режим — тот, в котором фаза реально идёт (full без свойства стенда превращается в compute), а не из конфига
		ThreadsConfig.TrackerMode m = t.state() == TrackerStats.State.OFF ? mode : t.mode();
		String head = "Фаза трекера (этап 1): " + t.state().ru() + ", режим " + m.id()
			+ (m == ThreadsConfig.TrackerMode.SEQUENTIAL ? " (исходный путь VMP, только замер и проверка)" : ", пул " + t.pool());
		if (!t.reason().isEmpty()) head += " — " + t.reason();
		out.add(head);
		if (m != ThreadsConfig.TrackerMode.SEQUENTIAL) out.add("  " + poolingLine(t, m));
		if (t.ticks() > 0) {
			out.add("  тиков фазы " + t.ticks() + ", параллельно " + t.parallelTicks() + ", мало работы (путь VMP) "
				+ t.smallTicks() + (t.quarantine() > 0 ? "; в карантине трекеров " + t.quarantine() : ""));
		}
		if (t.parallelTicks() > 0) {
			out.add("  за параллельный тик в среднем: игроков " + num(t.perTick(t.players())) + ", пар " + num(t.perTick(t.pairs()))
				+ ", тиков трекеров " + num(t.perTick(t.ticked())) + ", смен видимости " + num(t.perTick(t.flips()))
				+ ", снятий " + num(t.perTick(t.removes())) + ", в staging " + num(t.perTick(t.staged()))
				+ ", занято потоков (с главным) " + num(t.avgBusy()));
		}
		if (t.dispatch() != null && t.dispatch().any()) out.add("  " + t.dispatch().line());
		if (!t.entityMapType().isEmpty()) {
			out.add("  типы: entityMap — " + shortName(t.entityMapType()) + ", seenBy — " + shortName(t.seenByType()));
		}
		if (t.checks() > 0) {
			out.add("  инварианты: проверок " + t.checks() + ", пар " + t.checkedPairs() + ", нарушений " + t.violations()
				+ ", отставание VMP (неподвижные пары) " + t.lag() + ", призраки VMP после выпуска из staging (пар × проверок) "
				+ t.vmpGhosts());
		}
		return out;
	}

	/** Что из фазы идёт в пуле сверх шага 1: тик трекеров зоны (только compute) и обход шага 0; откуда включено. */
	static String poolingLine(TrackerStats.Snapshot t, ThreadsConfig.TrackerMode m) {
		// тик трекеров в пуле — только compute: в full трекеры и так тикают в пуле, своим шагом
		boolean tick = t.poolTick() && m == ThreadsConfig.TrackerMode.COMPUTE;
		String src = t.trackerPool() ? " (\"trackerPool\": true)" : t.poolTick() || t.poolStep0() ? " (свойство JVM стенда)" : "";
		return "в пуле: тик трекеров — " + (tick ? "да" : "нет") + ", шаг 0 — " + (t.poolStep0() ? "да" : "нет") + src;
	}

	private static String shortName(String cls) {
		int i = cls.lastIndexOf('.');
		return i < 0 ? cls : cls.substring(i + 1);
	}

	private static String num(double v) {
		return String.format(RU, "%.1f", v);
	}

	private static String onOff(boolean b) {
		return b ? "вкл" : "выкл";
	}

	private static String ms(double v) {
		return String.format(RU, "%.2f мс", v);
	}

	private static String formatBytes(long bytes) {
		if (bytes <= 0L) return "0 КБ";
		if (bytes < 1024L * 1024L) {
			return Math.max(1L, (bytes + 512L) / 1024L) + " КБ";
		}
		return String.format(RU, "%.1f МиБ", bytes / (1024.0 * 1024.0));
	}
}
