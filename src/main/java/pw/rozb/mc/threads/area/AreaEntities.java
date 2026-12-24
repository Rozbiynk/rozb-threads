package pw.rozb.mc.threads.area;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.CrashReport;
import net.minecraft.ReportedException;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Vex;
import net.minecraft.world.entity.vehicle.minecart.MinecartSpawner;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.entity.EntityTickList;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pw.rozb.mc.threads.ThreadsProps;
import pw.rozb.mc.threads.ThreadsState;
import pw.rozb.mc.threads.area.EntityClassRules.Rule;
import pw.rozb.mc.threads.debugreport.DebugReporter;
import pw.rozb.mc.threads.debugreport.TickStats;
import pw.rozb.mc.threads.mixin.area.AreaPrimedTntAccess;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;

import static pw.rozb.mc.threads.area.EntityClassRules.RULES;

/**
 * Тик сущностей по областям (этап 2.2). Заменяет обход
 * списка тика в {@code ServerLevel.tick}: главный поток раскладывает сущности по областям их чанка, пул тикает области
 * под замком 3×3, после барьера главный поток тикает сущности главного потока. Работа одной сущности — ванильная:
 * тот же обработчик, что получал {@code EntityTickList.forEach} (проверка исчезновения, транспорт, {@code tick}).
 *
 * <p>Сущности главного потока: правила {@link #classify} (игроки, снаряды, дракон и прочее по плану) и
 * те, кого к началу своей очереди увёл за пределы замка 3×3 чужой поток (страховка перед тиком из списка).
 * Состав списков в фазе не меняется: раскладка сделана главным потоком до фазы.
 *
 * <p>Сколько сущностей и времени главного потока приходится на каждую причину, считает {@link MainReasons} — вторая
 * строка отчёта. Замер — {@code System.nanoTime} после тика каждой сущности главного потока (около 25 нс на
 * сущность); выключается свойством {@code -Drozb.threads.area.mainReasons=false}.
 */
public final class AreaEntities {
	private static final Logger LOG = LoggerFactory.getLogger("rozb-threads");
	private static final int REPORT_PERIOD = 1200;
	private static final long TIMEOUT_NANOS = ThreadsProps.longVal(ThreadsProps.AREA_TIMEOUT_MS, 20000L) * 1_000_000L;
	/** Разбивка сущностей главного потока по причинам: замер времени каждой (вторая строка отчёта). */
	private static final boolean REASONS_ON = ThreadsProps.flagDefaultTrue(ThreadsProps.AREA_MAIN_REASONS);
	/** Сколько самых дорогих причин идёт в строку отчёта поимённо. */
	private static final int REASONS_TOP = 24;
	/** Пишет и читает только главный поток. */
	private static final MainReasons REASONS = new MainReasons();

	private static boolean dead;
	/** Сколько дальних взрывов и соседских обновлений у края замка уже попало в журнал; пишет только главный поток. */
	private static long reportedFarExplosions, reportedChains;
	private static long ticks, entitiesSum, mainSum, deferredSum, barrierSum, mainNanos;
	private static final AreaWorkStats WORK = new AreaWorkStats();

	private AreaEntities() {
	}

	// Карту поколения заполняет только главный поток. configure публикует новую вместе с набором типов.
	private static volatile EntityTypeRules<EntityType<?>> types = new EntityTypeRules<>(List.of(), REASONS,
		t -> BuiltInRegistries.ENTITY_TYPE.getKey(t));

	public static void configure(List<String> mainThreadEntities) {
		types = new EntityTypeRules<>(mainThreadEntities, REASONS, t -> BuiltInRegistries.ENTITY_TYPE.getKey(t));
	}

	/** Класс и состояние до раздачи областям. На работнике проверяем скорость заново. */
	private static MainReasons.Slot classify(Entity e, Rule rule, double speedLimit, int areaSize) {
		MainReasons.Slot s = early(e, rule, speedLimit, areaSize);
		if (s != null) return s;
		Vec3 v = e.getDeltaMovement();
		if (fast(e, v, speedLimit)) return REASONS.slot(MainReasons.Kind.FAST, rule.name);
		if (rule.border && nearBorder(e, v, areaSize)) return REASONS.slot(MainReasons.Kind.BORDER, rule.name);
		return null;
	}

	private static MainReasons.Slot early(Entity e, Rule rule, double speedLimit, int areaSize) {
		// перенос проверяется у каждой сущности, какой бы ни была причина: снимок старого места заводится в первую же
		// раскладку после переноса, даже если в этот тик сущность и так на главном потоке (у границы, пассажир)
		boolean moved = AreaMovedEntities.check(e, speedLimit, areaSize);
		Entity vehicle = e.getVehicle();
		if (vehicle != null) return REASONS.slot(MainReasons.Kind.PASSENGER, rule.name, RULES.get(vehicle.getClass()).name, null);
		if (rule.group != null) {
			Entity rider = e.getFirstPassenger();
			if (rider != null) return REASONS.slot(MainReasons.Kind.CLASS, rule.group, rule.name, RULES.get(rider.getClass()).name);
			if (rule.plain == null) rule.plain = REASONS.slot(MainReasons.Kind.CLASS, rule.group, rule.name, null);
			return rule.plain;
		}
		if (e.portalProcess != null) return REASONS.slot(MainReasons.Kind.PORTAL, rule.name);
		MainReasons.Slot byType = types.reason(e.getType());
		if (byType != null) return byType;
		// вагонетка-спавнер ставит моба в Pos из данных спавна — где угодно в мире, мимо предела SpawnRange (AreaRanges)
		if (rule.spawner && ((MinecartSpawner) e).getSpawner() instanceof AreaSpawnerData d && d.rozbThreads$absolutePos()) {
			return REASONS.slot(MainReasons.Kind.CLASS, "спавнер с Pos", rule.name, null);
		}
		// VexRandomMoveGoal читает блоки в радиусе 7 от boundOrigin — при далёкой привязке (улетел/портал) это вне замка 3×3
		if (rule.vex) {
			BlockPos bound = ((Vex) e).getBoundOrigin();
			if (bound != null) {
				ChunkPos cp = e.chunkPosition();
				if (!vexBoundInsideLock(cp.x(), cp.z(), bound.getX(), bound.getZ(), areaSize)) {
					return REASONS.slot(MainReasons.Kind.CLASS, "привязка Vex", rule.name, null);
				}
			}
		}
		// перенесена и несёт старое место (путь, опорный блок, поля целей за замком) — AreaMoved
		if (moved) return REASONS.slot(MainReasons.Kind.MOVED, rule.name);
		if (!e.isVehicle()) return null;
		if (PASSENGERS.collect(e.getIndirectPassengers(), ServerPlayer.class))
			return REASONS.slot(MainReasons.Kind.PLAYER_VEHICLE, rule.name);
		try {
			// Только после исключения игрока можно менять состояние переноса пассажиров.
			for (int i = 0; i < PASSENGERS.size(); i++) {
				Entity p = PASSENGERS.get(i);
				Rule pr = RULES.get(p.getClass());
				if (pr.group != null || types.reason(p.getType()) != null)
					return REASONS.slot(MainReasons.Kind.CLASS, "транспорт", rule.name, pr.name);
				if (AreaMovedEntities.check(p, speedLimit, areaSize))
					return REASONS.slot(MainReasons.Kind.MOVED, rule.name, pr.name, null);
			}
			return null;
		} finally {
			PASSENGERS.clear();
		}
	}

	private static final PassengerScan<Entity> PASSENGERS = new PassengerScan<>();

	/** Влезает ли вся область чтения {@code VexRandomMoveGoal} ({@code bound ± 7} блоков) в замок 3×3 области сущности. */
	static boolean vexBoundInsideLock(int entityCx, int entityCz, int boundX, int boundZ, int areaSize) {
		long area = AreaGrid.ofChunk(entityCx, entityCz, areaSize);
		return AreaGrid.owns(area, (boundX - 7) >> 4, (boundZ - 7) >> 4, areaSize)
			&& AreaGrid.owns(area, (boundX + 7) >> 4, (boundZ + 7) >> 4, areaSize);
	}

	private static boolean nearBorder(Entity e, Vec3 v, int areaSize) {
		return AreaSpeed.nearBorder(e.getX(), e.getZ(), v.x, v.z, areaSize,
			e instanceof AreaPrimedTntAccess tnt ? 2.0 * tnt.rozbThreads$explosionPower() + 1 : 0);
	}

	/**
	 * Скорость сущности больше запаса замка; у моба — с тем, что он наберёт и пройдёт в своём же тике
	 * ({@link AreaSpeed#fast(double, double, double, double, double)}: атрибут скорости из команды). Одна мера и для
	 * раскладки, и для проверки перед тиком.
	 */
	private static boolean fast(Entity e, Vec3 v, double speedLimit) {
		if (e instanceof LivingEntity le) {
			double attr = ((AreaSpeedCache) le.getAttributes()).rozbThreads$maxSpeedAttr();
			return AreaSpeed.fast(v.x, v.z, le.getSpeed(), attr, speedLimit);
		}
		return AreaSpeed.fast(v.x, v.z, speedLimit);
	}

	/**
	 * Проверка перед самым тиком сущности в потоке области: скорость, набранная в этом тике до её очереди (толчок
	 * взрыва, удар, поршень), больше запаса замка, или сущность с полосой у границы ({@link Rule#border}) с этой
	 * скоростью уже в полосе. Раскладка видела скорость до тика; пушка из сотни динамитов разгоняет снаряд за один тик.
	 * Мера скорости — та же, что у раскладки ({@link #fast}), с добавкой моба за собственный тик.
	 */
	private static boolean pushedOut(Entity e, boolean border, double speedLimit, int areaSize) {
		Vec3 v = e.getDeltaMovement();
		return fast(e, v, speedLimit) || (border && nearBorder(e, v, areaSize));
	}

	/**
	 * Порядок раздачи областей по времени прошлого тика (ключ {@code "areaOrderByTime": true}, поле
	 * {@link pw.rozb.mc.threads.ThreadsConfig#areaOrderByTime}, или свойство JVM
	 * {@code -Drozb.threads.area.areaOrderByTime=true}; по умолчанию выключено — порядок по числу сущностей и весу спавна).
	 * Вес учитывает соседние области, см. {@link AreaOrder#byTime}.
	 */
	static final boolean ORDER_BY_TIME = AreaChunks.configKey(pw.rozb.mc.threads.ThreadsConfig::areaOrderByTime)
		|| ThreadsProps.flag(ThreadsProps.AREA_ORDER_BY_TIME);
	/** Времена областей прошлой фазы для {@link #ORDER_BY_TIME}, свои у каждого мира. Главный поток. */
	private static final AreaOrder.ByLevel ORDER = new AreaOrder.ByLevel();
	// Фаза копирует порядок в pending. При неизменном числе областей буфер годится и для следующего мира.
	private static long[] areaIds = new long[0];
	private static boolean orderLogged;

	/** Освободить буферы раскладки при остановке сервера (явный lifecycle). */
	static void reset() {
		releaseBuckets(false);
		dead = false;
	}

	/** Выключен ли этап до перезапуска (фаза сломалась). */
	public static boolean dead() {
		return dead;
	}

	// переиспользуемые буферы раскладки главного потока (миры тикают по очереди; очищаются в конце тика, чтобы не держать сущности)
	private static Long2ObjectLinkedOpenHashMap<Bucket> byAreaBuf = new Long2ObjectLinkedOpenHashMap<>(256);
	private static ArrayList<Bucket> bucketPool = new ArrayList<>(256);
	private static int bucketsUsed;
	private static final ArrayList<Entity> mainBuf = new ArrayList<>(128);
	private static final ArrayList<MainReasons.Slot> whyBuf = new ArrayList<>(128);
	private static ConcurrentLinkedQueue<Entity> deferredBuf = new ConcurrentLinkedQueue<>();

	/** Сохраняем неизменный признак класса. Скорость и координаты работник проверяет заново. */
	static final class Bucket extends ArrayList<Entity> {
		private final java.util.BitSet borders = new java.util.BitSet();

		boolean border(int index) {
			return borders.get(index);
		}

		void append(Entity entity, boolean border) {
			if (border) borders.set(size());
			add(entity);
		}

		@Override
		public void clear() {
			borders.clear();
			super.clear();
		}
	}

	private static Bucket bucketFor(Long2ObjectLinkedOpenHashMap<Bucket> byArea, long area) {
		Bucket b = byArea.get(area);
		if (b != null) return b;
		if (bucketsUsed < bucketPool.size()) {
			b = bucketPool.get(bucketsUsed);
		} else {
			b = new Bucket();
			bucketPool.add(b);
		}
		bucketsUsed++;
		byArea.put(area, b);
		return b;
	}

	private static void releaseBuckets(boolean keep) {
		if (!keep) {
			// таймаут фазы: зависший поток мог остаться со старыми списками — отдаём их GC и заводим чистые
			byAreaBuf = new Long2ObjectLinkedOpenHashMap<>(256);
			bucketPool = new ArrayList<>(256);
			deferredBuf = new ConcurrentLinkedQueue<>();
			bucketsUsed = 0;
			mainBuf.clear();
			whyBuf.clear();
			return;
		}
		for (int i = 0; i < bucketsUsed; i++) {
			ArrayList<Entity> b = bucketPool.get(i);
			b.clear();
		}
		bucketsUsed = 0;
		byAreaBuf.clear();
		mainBuf.clear();
		whyBuf.clear();
		deferredBuf.clear();
	}

	/** Обход списка тика сущностей мира. {@code original} — ванильный обход (с тем, что в нём стоит от других модов). */
	public static void tick(ServerLevel level, EntityTickList list, Consumer<Entity> consumer, Runnable original) {
		if (dead) {
			original.run();
			return;
		}
		int size = AreaRuntime.areaSize();
		Long2ObjectLinkedOpenHashMap<Bucket> byArea = byAreaBuf;
		ArrayList<Entity> main = mainBuf;
		ArrayList<MainReasons.Slot> why = whyBuf;
		ConcurrentLinkedQueue<Entity> deferred = deferredBuf;
		boolean timedOut = false;
		try {
			double speedLimit = AreaSpeed.limit(size);
			int count = layoutDirect(list, speedLimit, size, byArea, main, why);
			// strict: счёт тиков каждой сущности для проверки инвариантов в конце (AreaInvariants); в soft — исходный обработчик
			AreaCheck.Ticks<Entity> counted = AreaInvariants.on() ? new AreaCheck.Ticks<>() : null;
			Consumer<Entity> tick = counted == null ? consumer : counted.wrap(consumer);
			AreaPhase.Result r = null;
			boolean debug = DebugReporter.on();
			String dim = debug ? level.dimension().identifier().toString() : null;
			if (!byArea.isEmpty()) {
				AreaPhase phase = AreaRuntime.phase();
				long[] areas;
				if (areaIds.length != byArea.size()) areaIds = new long[byArea.size()];
				byArea.keySet().toArray(areaIds);
				if (ORDER_BY_TIME) {
					if (!orderLogged) {
						orderLogged = true;
						LOG.info("Порядок раздачи областей фазы сущностей — по времени прошлого тика (areaOrderByTime)");
					}
					// времена прошлой фазы читаются до record: та очищает карту мира под эту фазу
					areas = ORDER.order(level, areaIds, a -> {
						List<Entity> l = byArea.get(a);
						return l == null ? 0 : l.size();
					});
					phase.recordOrder(ORDER.record(level));
				} else {
					areas = AreaOrder.heavyFirst(areaIds, a -> byArea.get(a).size());
				}
				phase.serial(AreaSerial.now());
				if (debug) DebugReporter.phaseDim(dim);
				try {
					r = phase.run(areas, a -> {
						Bucket mine = byArea.get(a);
						// тип тикаемой сущности — для отладочной отправки нарушения замка
						AreaPhase.Worker self = debug ? AreaPhase.currentWorker() : null;
						for (int i = 0; i < mine.size(); i++) {
							Entity e = mine.get(i);
							if (self != null) self.ticking = e.getType();
							ChunkPos p = e.chunkPosition();
							// к своей очереди сущность могли увести за замок или разогнать (взрыв соседа толкнул динамит к
							// границе в этом же тике): тогда её тик — главному потоку после барьера
							if (!AreaGrid.owns(a, p.x(), p.z(), size) || pushedOut(e, mine.border(i), speedLimit, size)) {
								deferred.add(e);
								continue;
							}
							tick.accept(e);
							AreaMovedEntities.ticked(e);
							// встряска (стенд): пауза между сущностями области
							if (AreaShake.GLOBAL != null) AreaShake.GLOBAL.pause();
						}
					}, AreaRuntime::pump, TIMEOUT_NANOS);
				} finally {
					// после снятия карты под монитором фазы зависший поток в неё уже не пишет
					if (ORDER_BY_TIME) phase.recordOrder(null);
				}
				if (debug) {
					DebugReporter.phase(TickStats.Phase.ENTITIES, r.nanos());
					DebugReporter.hot(dim, r.maxArea(), r.maxAreaNanos());
				}
				if (r.outcome() == AreaPhase.Outcome.TIMEOUT) timedOut = true;
				barrierSum += barrier(r, "тик сущностей по областям");
				if (r.outcome() != AreaPhase.Outcome.DONE) failed("тик сущностей по областям", r);
			} else {
				// пустая фаза мира: прошлых времён у него нет
				if (ORDER_BY_TIME) ORDER.idle(level);
			}
			long t = System.nanoTime();
			int def = 0;
			long last = t;
			for (int i = 0; i < main.size(); i++) {
				Entity e = main.get(i);
				tick.accept(e);
				AreaMovedEntities.ticked(e);
				if (REASONS_ON) {
					long now = System.nanoTime();
					why.get(i).add(now - last);
					last = now;
				}
			}
			for (Entity e; (e = deferred.poll()) != null; def++) {
				tickDeferred(e, tick, speedLimit, size);
				if (REASONS_ON) {
					long now = System.nanoTime();
					REASONS.slot(MainReasons.Kind.DEFERRED, RULES.get(e.getClass()).name).add(now - last);
					last = now;
				}
			}
			long mainTook = System.nanoTime() - t;
			mainNanos += mainTook;
			if (debug) {
				DebugReporter.phase(TickStats.Phase.MAIN, mainTook);
				// сущности и игроки — на конце тика сервера, тем же счётом, что в режиме «только статистика» (RozbThreads)
				DebugReporter.areas(r == null ? 0 : r.areas());
			}
			ticks++;
			entitiesSum += count;
			mainSum += main.size();
			deferredSum += def;
			if (r != null) WORK.record(r);
			// strict: инварианты на барьере — после сущностей главного потока, вне замеров фазы и главного потока
			if (counted != null && r != null) AreaInvariants.afterEntities(level, counted, AreaInvariants.parts(byArea.values(), main),
				byArea.keySet().toLongArray());
			if (level.getPathTypeCache() instanceof AreaPathTypes types) types.tick();
			if (ticks >= REPORT_PERIOD) report();
		} finally {
			releaseBuckets(!timedOut);
		}
	}

	/**
	 * Тик сущности, которую к её очереди увели за замок: главный поток после барьера. Увести могла и команда из точки
	 * безопасности посреди фазы — тогда снимок старого места заводится здесь, раскладка переноса ещё не видела.
	 */
	private static void tickDeferred(Entity e, Consumer<Entity> consumer, double speedLimit, int size) {
		AreaMovedEntities.check(e, speedLimit, size);
		consumer.accept(e);
		AreaMovedEntities.ticked(e);
	}

	/** Один проход по списку мира, без промежуточного снимка и барьера пула. */
	private static int layoutDirect(EntityTickList list, double speedLimit, int size, Long2ObjectLinkedOpenHashMap<Bucket> byArea,
			ArrayList<Entity> main, ArrayList<MainReasons.Slot> why) {
		int[] count = {0};
		list.forEach(e -> {
			Rule rule = RULES.get(e.getClass());
			MainReasons.Slot reason = classify(e, rule, speedLimit, size);
			if (reason != null) {
				main.add(e);
				if (REASONS_ON) why.add(reason);
				return;
			}
			ChunkPos p = e.chunkPosition();
			bucketFor(byArea, AreaGrid.ofChunk(p.x(), p.z(), size)).append(e, rule.border);
			count[0]++;
		});
		return count[0];
	}

	/**
	 * Барьер после фазы — и при сбое: иначе отложенное потоками областей не попадёт в сохранение. При ошибке в фазе
	 * все потоки уже стоят. После таймаута зависший поток ещё может писать мир: применяется только то, что мир не пишет
	 * ({@link AreaBarrier#applyAfterTimeout}), отброшенное — числом в журнал. Главный поток; возвращает число применённых.
	 */
	static int barrier(AreaPhase.Result r, String what) {
		if (r.outcome() != AreaPhase.Outcome.TIMEOUT) return AreaBarrier.apply();
		AreaBarrier.Partial p = AreaBarrier.applyAfterTimeout();
		if (p.dropped() > 0) {
			LOG.error("rozb-threads, {}: таймаут фазы — отброшено записей барьера, которые пишут мир (блоки, взрывы, далёкие "
				+ "POI): {}; применено без мира: {}", what, p.dropped(), p.applied());
		}
		return p.applied();
	}

	/**
	 * Фаза областей не закончилась (исключение в работе области или таймаут): области могли не дотикать своё, а зависший
	 * поток — остаться в мире, продолжать тик нельзя. Этап выключается, сервер останавливается с отчётом и сохранением.
	 */
	static void failed(String what, AreaPhase.Result r) {
		dead = true;
		String why = r.outcome() == AreaPhase.Outcome.TIMEOUT ? "таймаут фазы" : "ошибка в фазе: " + r.error();
		ThreadsState.violations().recordLocal(what + ": " + why);
		// отладочная отправка: событие и сразу пачка сбоя — до остановки сервера
		if (r.outcome() == AreaPhase.Outcome.TIMEOUT) {
			DebugReporter.failure("timeout", what + ": таймаут фазы областей, сервер останавливается", null, r.report(), null);
		} else {
			DebugReporter.failure("poolException", what + ": исключение в потоке области, сервер останавливается", r.error(), null, null);
		}
		LOG.error("rozb-threads, {}: {}.{}", what, why, r.report() == null ? "" : "\n" + r.report(), r.error());
		Throwable cause = r.error() != null ? r.error() : new IllegalStateException("rozb-threads: поток области не "
			+ "закончил работу за " + TIMEOUT_NANOS / 1_000_000 + " мс");
		CrashReport report = CrashReport.forThrowable(cause, "rozb-threads: " + what);
		if (r.report() != null) report.addCategory("rozb-threads: потоки областей").setDetail("Стеки", r.report());
		throw new ReportedException(report);
	}

	static long timeoutNanos() {
		return TIMEOUT_NANOS;
	}

	/** Поток области попросил чанк, которого нет. */
	public static Object load(ServerChunkCache cache, int x, int z, net.minecraft.world.level.chunk.status.ChunkStatus status) {
		return AreaRuntime.loadChunk(cache, x, z, status);
	}

	private static void report() {
		String line = org.slf4j.helpers.MessageFormatter.arrayFormat("Тик сущностей по областям за {} тиков миров: сущностей в областях на тик {}, на главном {}, отложено {}, записей барьера {}; "
				+ "областей {}, одновременно до {}; фаза {} мс в среднем, худшая {} мс; главный поток {} мс в среднем; точек "
				+ "безопасности {}; в тиках с областями ({}): фаза {} мс, работа потоков {} мс, самая долгая область {} мс",
			new Object[] {ticks, avg(entitiesSum), avg(mainSum), avg(deferredSum), avg(barrierSum), avg(WORK.areas), avg(WORK.parallel),
			String.format("%.2f", WORK.nanos / 1e6 / ticks), String.format("%.2f", WORK.peakNanos / 1e6),
			String.format("%.2f", mainNanos / 1e6 / ticks), WORK.safepoints, WORK.runs, WORK.perRun(WORK.nanos), WORK.perRun(WORK.workerNanos), WORK.perRun(WORK.longestNanos)}).getMessage();
		LOG.info(line);
		AreaGate.entitiesLine(line);
		// разбивка главного потока по причинам — отдельной строкой: поля первой читают панель и скрипты
		String reasons = REASONS.line(ticks, REASONS_TOP);
		if (reasons != null) LOG.info(reasons);
		AreaGate.mainReasonsLine(reasons);
		// кэш чанков потоков (опытный ключ areaChunkCache) — тоже отдельной строкой, за обе фазы областей
		String cache = AreaRuntime.chunkCacheLine();
		if (cache != null) LOG.info(cache);
		// strict: счёт проверок инвариантов и встряска — тоже отдельными строками (стенд)
		String inv = AreaCheck.line();
		if (inv != null) LOG.info(inv);
		String shake = AreaRuntime.shakeLine();
		if (shake != null) LOG.info("Фаза областей, отладка стенда: {}", shake);
		long far = AreaExplosions.deferredCount(), chains = AreaNeighborChains.deferredCount();
		if (far != reportedFarExplosions || chains != reportedChains) {
			LOG.info("У края замка 3×3 исполнено на барьере с запуска: взрывов {}, соседских обновлений {}", far, chains);
			reportedFarExplosions = far;
			reportedChains = chains;
		}
		if (DebugReporter.on()) debugFallbacks();
		REASONS.reset();
		ticks = entitiesSum = mainSum = deferredSum = barrierSum = mainNanos = 0;
		WORK.reset();
	}

	/** Виды отказа на главный поток, которые идут в отладочную отправку: сущность могла бы тикать в области. */
	private static final java.util.EnumSet<MainReasons.Kind> FALLBACKS = java.util.EnumSet.of(MainReasons.Kind.MOVED,
		MainReasons.Kind.DEFERRED, MainReasons.Kind.FAST, MainReasons.Kind.PORTAL);
	/** Порог шума для отладочной отправки: вид отказа дешевле 0,2 мс/тик не забивает ленту событий. */
	static final long DEBUG_FALLBACK_MIN_NANOS_PER_TICK = 200_000L;

	/**
	 * Отказы на главный поток за отчётный период — по событию на вид, стоящий не меньше
	 * {@link #DEBUG_FALLBACK_MIN_NANOS_PER_TICK}: средние мс/тик, сколько сущность-тиков и до трёх самых дорогих
	 * причин (классы сущностей). Главный поток, перед {@code REASONS.reset()}.
	 */
	private static void debugFallbacks() {
		collectDebugFallbacks(REASONS, ticks, DebugReporter::mainFallback);
	}

	static void collectDebugFallbacks(MainReasons reasons, long periodTicks, java.util.function.BiConsumer<String, Long> sink) {
		java.util.Map<MainReasons.Kind, long[]> byKind = new java.util.EnumMap<>(MainReasons.Kind.class);
		java.util.Map<MainReasons.Kind, List<String>> top = new java.util.EnumMap<>(MainReasons.Kind.class);
		for (MainReasons.Slot s : reasons.sorted()) {
			if (!FALLBACKS.contains(s.kind)) continue;
			byKind.computeIfAbsent(s.kind, k -> new long[2])[0] += s.count();
			byKind.get(s.kind)[1] += s.nanos();
			List<String> l = top.computeIfAbsent(s.kind, k -> new ArrayList<>());
			if (l.size() < 3) l.add(s.label());
		}
		long denom = Math.max(1L, periodTicks);
		for (var e : byKind.entrySet()) {
			long nanosPerTick = e.getValue()[1] / denom;
			if (nanosPerTick < DEBUG_FALLBACK_MIN_NANOS_PER_TICK) continue;
			String ms = String.format(java.util.Locale.ROOT, "%.1f мс/тик", nanosPerTick / 1e6);
			sink.accept(e.getKey().title + " (" + ms + "): " + String.join("; ", top.get(e.getKey())), e.getValue()[0]);
		}
	}

	private static String avg(long sum) {
		return String.format("%.1f", (double) sum / Math.max(1, ticks));
	}
}
