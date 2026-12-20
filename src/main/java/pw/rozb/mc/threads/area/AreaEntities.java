package pw.rozb.mc.threads.area;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.enderdragon.EnderDragonPart;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.monster.Vex;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.vehicle.VehicleEntity;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.entity.vehicle.minecart.MinecartCommandBlock;
import net.minecraft.world.entity.vehicle.minecart.MinecartSpawner;
import net.minecraft.world.entity.vehicle.minecart.MinecartTNT;
import net.minecraft.world.phys.Vec3;
import net.minecraft.CrashReport;
import net.minecraft.ReportedException;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.entity.EntityTickList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pw.rozb.mc.threads.ThreadsState;
import pw.rozb.mc.threads.debugreport.DebugReporter;
import pw.rozb.mc.threads.debugreport.TickStats;
import pw.rozb.mc.threads.mixin.area.AreaPrimedTntAccess;
import pw.rozb.mc.threads.tracker.TrackerPool;
import pw.rozb.mc.threads.tracker.TrackerRuntime;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;

/**
 * Тик сущностей по областям (этап 2.2, шаг 1; , «Появление и исчезновение сущности»). Заменяет обход
 * списка тика в {@code ServerLevel.tick}: главный поток раскладывает сущности по областям их чанка, пул тикает области
 * под замком 3×3, после барьера главный поток тикает сущности главного потока. Работа одной сущности — ванильная:
 * тот же обработчик, что получал {@code EntityTickList.forEach} (проверка исчезновения, транспорт, {@code tick}).
 *
 * <p>Сущности главного потока: список {@link #mainThread} (игроки, снаряды, дракон и прочее по плану) и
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
	private static final long TIMEOUT_NANOS = Long.getLong("rozb.threads.area.timeoutMs", 20000L) * 1_000_000L;
	/** Разбивка сущностей главного потока по причинам: замер времени каждой (вторая строка отчёта). */
	private static final boolean REASONS_ON = !"false".equals(System.getProperty("rozb.threads.area.mainReasons"));
	/** Сколько самых дорогих причин идёт в строку отчёта поимённо. */
	private static final int REASONS_TOP = 24;
	/** Пишет и читает только главный поток. */
	private static final MainReasons REASONS = new MainReasons();

	private static boolean dead;
	/** Сколько дальних взрывов и соседских обновлений у края замка уже попало в журнал; пишет только главный поток. */
	private static long reportedFarExplosions, reportedChains;
	private static long ticks, areasSum, parallelSum, entitiesSum, mainSum, deferredSum, barrierSum, safepoints, phaseNanos, maxPhaseNanos, mainNanos;
	// замер фазы только по тикам, где области были (остальные миры пустые и среднее размывают)
	private static long workTicks, workNanosSum, maxAreaNanosSum;

	private AreaEntities() {
	}

	/** Типы из конфига ({@code mainThreadEntities}); задаёт мод при запуске. */
	private static volatile Set<String> configured = Set.of();
	/**
	 * Правило по классу сущности считается один раз на класс: {@code group} — чем класс подходит под список главного
	 * потока ({@code null} — не подходит), {@code name} — имя класса для отчёта.
	 */
	private static final class Rule {
		final String group, name;
		/**
		 * Класс идёт в область, кроме полосы у её границы ({@link AreaSpeed#nearBorder}): предметы, сферы опыта, вагонетки,
		 * лодки и динамит — пара через границу (слияние, воронка, толчок двух вагонеток, взрыв у соседа) идёт в прежнем
		 * порядке. У динамита полоса шире на коробку его взрыва ({@code 2 × сила + 1}).
		 */
		final boolean border;
		/** Вагонетка-спавнер: с абсолютными координатами в данных спавна ({@link AreaSpawnerData}) — главному потоку. */
		final boolean spawner;
		/** Досаждатель ({@link Vex}): с далёкой точкой привязки ({@code boundOrigin} за замком 3×3) — главному потоку. */
		final boolean vex;
		/** Ячейка отчёта «по классу» для сущности без пассажиров; заводит главный поток при первой встрече. */
		MainReasons.Slot plain;

		Rule(String group, String name, boolean border, boolean spawner, boolean vex) {
			this.group = group;
			this.name = name;
			this.border = border;
			this.spawner = spawner;
			this.vex = vex;
		}
	}

	private static final ClassValue<Rule> RULES = new ClassValue<>() {
		@Override
		protected Rule computeValue(Class<?> type) {
			String name = type.getSimpleName();
			boolean border = ItemEntity.class.isAssignableFrom(type) || ExperienceOrb.class.isAssignableFrom(type)
				|| AbstractMinecart.class.isAssignableFrom(type) || AbstractBoat.class.isAssignableFrom(type)
				|| PrimedTnt.class.isAssignableFrom(type);
			return new Rule(group(type), name.isEmpty() ? type.getName() : name, border,
				MinecartSpawner.class.isAssignableFrom(type), Vex.class.isAssignableFrom(type));
		}
	};

	static String group(Class<?> type) {
		if (ServerPlayer.class.isAssignableFrom(type)) return "игрок";
		if (Projectile.class.isAssignableFrom(type)) return "снаряд";
		// Вагонетки и лодки с 2026-11-29 идут в области (шаг 3), кроме двух вагонеток. Командная
		// исполняет любую команду. С динамитом: сила взрыва из NBT до 128 плюс скорость — взрыв дальше замка 3×3.
		if (MinecartCommandBlock.class.isAssignableFrom(type)) return "вагонетка";
		if (MinecartTNT.class.isAssignableFrom(type)) return "вагонетка";
		if (VehicleEntity.class.isAssignableFrom(type) && !AbstractMinecart.class.isAssignableFrom(type)
			&& !AbstractBoat.class.isAssignableFrom(type)) {
			return "транспорт";
		}
		// Шалкеры и сферы опыта с 2026-12-01 идут в области (шаг 2): сдвиг игрока открывшимся
		// шалкером — на барьере (AreaShulkerPushMixin), у сфер — полоса у границы, как у предметов (слияние через границу).
		if (EnderDragon.class.isAssignableFrom(type)) return "дракон";
		if (EnderDragonPart.class.isAssignableFrom(type)) return "часть дракона";
		// EndCrystal.tick() не зовёт super.tick() и вызывает applyEffectsFromBlocks() до handlePortal() в том же тике:
		// если кристалл попал в портал, portalProcess создаётся и тут же ведёт в другое измерение мимо раскладки по
		// e.portalProcess != null. Плюс в Энде кристалл может ставить огонь через setBlockAndUpdate.
		if (EndCrystal.class.isAssignableFrom(type)) return "кристалл Энда";
		if (FallingBlockEntity.class.isAssignableFrom(type)) return "падающий блок";
		// Динамит с 2026-11-29 идёт в области: взрыв дальше замка (сила из NBT) исполняет барьер (AreaExplosionMixin),
		// у границы области динамит держит главный поток — полоса шире на коробку взрыва.
		// На сервере Display.tick() почти пустой, но моды часто наследуют TextDisplay/Display для табличек и голограмм,
		// двигая их из tick() за игроком через границу замка 3×3 (например Nameplates).
		if (Display.class.isAssignableFrom(type)) return "дисплей";
		// Сторонние подклассы ванильных Entity с ванильным EntityType несут свой tick() — тоже на главный поток.
		if (!type.getName().startsWith("net.minecraft.")) return "не-ванильный класс";
		return null;
	}

	/** Правило по типу сущности: не-ванильный, из конфига или никакое ({@code kind == null}); {@code id} — для отчёта. */
	private record TypeRule(MainReasons.Kind kind, String id) {
	}

	private static final Reference2ObjectOpenHashMap<EntityType<?>, TypeRule> MAIN_BY_TYPE = new Reference2ObjectOpenHashMap<>();

	public static void configure(List<String> mainThreadEntities) {
		configured = Set.copyOf(mainThreadEntities);
		synchronized (MAIN_BY_TYPE) {
			MAIN_BY_TYPE.clear();
		}
	}

	private static TypeRule typeRule(EntityType<?> type) {
		synchronized (MAIN_BY_TYPE) {
			TypeRule r = MAIN_BY_TYPE.get(type);
			if (r == null) {
				Identifier id = BuiltInRegistries.ENTITY_TYPE.getKey(type);
				MainReasons.Kind kind = !"minecraft".equals(id.getNamespace()) ? MainReasons.Kind.FOREIGN
					: configured.contains(id.toString()) ? MainReasons.Kind.CONFIG : null;
				MAIN_BY_TYPE.put(type, r = new TypeRule(kind, id.toString()));
			}
			return r;
		}
	}

	/**
	 * Сущность главного потока (список — из {@code shouldTickSynchronously}
	 * Async 0.2.5): игроки, снаряды, командная вагонетка и вагонетка с динамитом, дракон, падающие блоки, дисплеи
	 * ({@code TextDisplay}/{@code ItemDisplay}/{@code BlockDisplay}), все не-ванильные сущности и подклассы, а также типы из конфига; пассажиры (их тикает транспорт), транспорт с игроком или с пассажиром
	 * главного потока и сущности в портале (переход между мирами — работа главного потока); вагонетка-спавнер с
	 * абсолютными координатами в данных спавна;
	 * сущность, перенесённая между своими тиками или посреди тика и ещё несущая старое место, и транспорт с таким пассажиром
	 * ({@link AreaMoved}); сущность быстрее запаса замка ({@link AreaSpeed}).
	 * Предметы ({@code ItemEntity}) с 2026-11-28 идут в области (шаг 4), вагонетки, лодки и
	 * динамит — с 2026-11-29 (шаг 3 и дальние взрывы), шалкеры и сферы опыта — с 2026-12-01 (шаг 2), кроме полосы у
	 * границы области (у шалкеров её нет); вернуть их главному потоку — {@code "minecraft:item"},
	 * {@code "minecraft:minecart"}, {@code "minecraft:oak_boat"}, {@code "minecraft:tnt"}, {@code "minecraft:shulker"},
	 * {@code "minecraft:experience_orb"} и так далее в {@code mainThreadEntities}.
	 * Зовётся главным потоком при раскладке.
	 */
	static boolean mainThread(Entity e) {
		int size = AreaRuntime.areaSize();
		return mainReason(e, AreaSpeed.limit(size), size) != null;
	}

	/**
	 * Причина, по которой сущность тикает главный поток (ячейка отчёта), или {@code null} — сущность идёт в область.
	 * Пассажир записывается пассажиром, какого бы класса он ни был: его тик сидит в тике транспорта, а на него самого
	 * приходится только проверка исчезновения. Транспорт главного потока с пассажиром — отдельной ячейкой, с классом
	 * первого пассажира: по ней видно, сколько стоит пассажир. Зовётся главным потоком при раскладке.
	 */
	static MainReasons.Slot mainReason(Entity e, double speedLimit, int areaSize) {
		Rule rule = RULES.get(e.getClass());
		MainReasons.Slot s = early(e, rule, speedLimit, areaSize);
		return s != null ? s : late(e, rule, fast(e, speedLimit), areaSize);
	}

	/**
	 * Первая часть {@link #mainReason} — всё до проверки скорости: {@code null} — причина ещё не найдена, решают
	 * скорость ({@link #fast}) и полоса у границы ({@link #late}). Скорость и атрибуты сущности здесь не читаются и не
	 * меняются, поэтому скорость можно проверить отдельным проходом после этой части ({@link SpeedPass}).
	 */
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
		TypeRule byType = typeRule(e.getType());
		if (byType.kind() != null) return REASONS.slot(byType.kind(), byType.id());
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
		if (e.isVehicle()) {
			for (Entity p : e.getIndirectPassengers()) if (p instanceof ServerPlayer) return REASONS.slot(MainReasons.Kind.PLAYER_VEHICLE, rule.name);
			// Пассажира тикает транспорт: пассажир, который сам по себе тикал бы главным потоком (не-ванильный, из
			// конфига), уводит туда и транспорт — иначе его тик попадёт в поток области. Шалкер-пассажир с 2026-12-01
			// главному потоку не нужен: транспорт с ним идёт в область.
			for (Entity p : e.getIndirectPassengers()) {
				Rule pr = RULES.get(p.getClass());
				if (pr.group != null || typeRule(p.getType()).kind() != null) {
					return REASONS.slot(MainReasons.Kind.CLASS, "транспорт", rule.name, pr.name);
				}
				// перенесённого пассажира (посадили сразу после /tp) тикает транспорт — значит, и транспорт главному
				if (AreaMovedEntities.check(p, speedLimit, areaSize)) return REASONS.slot(MainReasons.Kind.MOVED, rule.name, pr.name, null);
			}
		}
		return null;
	}

	/** Влезает ли вся область чтения {@code VexRandomMoveGoal} ({@code bound ± 7} блоков) в замок 3×3 области сущности. */
	static boolean vexBoundInsideLock(int entityCx, int entityCz, int boundX, int boundZ, int areaSize) {
		long area = AreaGrid.ofChunk(entityCx, entityCz, areaSize);
		return AreaGrid.owns(area, (boundX - 7) >> 4, (boundZ - 7) >> 4, areaSize)
			&& AreaGrid.owns(area, (boundX + 7) >> 4, (boundZ + 7) >> 4, areaSize);
	}

	/** Вторая часть {@link #mainReason}: {@code fast} — итог {@link #fast} для этой сущности. */
	private static MainReasons.Slot late(Entity e, Rule rule, boolean fast, int areaSize) {
		// быстрее запаса замка: за тик сущность ушла бы к краю замка 3×3 или за него (пушки, отдача большого уровня,
		// атрибут скорости из команды)
		if (fast) return REASONS.slot(MainReasons.Kind.FAST, rule.name);
		Vec3 v = e.getDeltaMovement();
		// предмет у границы области: пара через границу (слияние, воронка) идёт в прежнем порядке
		if (rule.border && AreaSpeed.nearBorder(e.getX(), e.getZ(), v.x, v.z, areaSize,
				e instanceof AreaPrimedTntAccess tnt ? 2.0 * tnt.rozbThreads$explosionPower() + 1 : 0)) {
			return REASONS.slot(MainReasons.Kind.BORDER, rule.name);
		}
		return null;
	}

	/**
	 * Скорость сущности больше запаса замка; у моба — с тем, что он наберёт и пройдёт в своём же тике
	 * ({@link AreaSpeed#fast(double, double, double, double, double)}: атрибут скорости из команды). Одна мера и для
	 * раскладки, и для проверки перед тиком.
	 */
	private static boolean fast(Entity e, double speedLimit) {
		Vec3 v = e.getDeltaMovement();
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
	static boolean pushedOut(Entity e, double speedLimit, int areaSize) {
		if (fast(e, speedLimit)) return true;
		Vec3 v = e.getDeltaMovement();
		Rule rule = RULES.get(e.getClass());
		return rule.border && AreaSpeed.nearBorder(e.getX(), e.getZ(), v.x, v.z, areaSize,
			e instanceof AreaPrimedTntAccess tnt ? 2.0 * tnt.rozbThreads$explosionPower() + 1 : 0);
	}

	/**
	 * Порядок раздачи областей по времени прошлого тика (ключ {@code "areaOrderByTime": true}, поле
	 * {@link pw.rozb.mc.threads.ThreadsConfig#areaOrderByTime}, или свойство JVM
	 * {@code -Drozb.threads.area.areaOrderByTime=true}; по умолчанию выключено — порядок по числу сущностей и весу спавна).
	 * Замена датчиков жителей в пуле (отменено): {@link AreaOrder#byTime}.
	 */
	static final boolean ORDER_BY_TIME = AreaChunks.configKey(pw.rozb.mc.threads.ThreadsConfig::areaOrderByTime)
		|| Boolean.getBoolean("rozb.threads.area.areaOrderByTime");
	/** Времена областей прошлой фазы для {@link #ORDER_BY_TIME}, свои у каждого мира. Главный поток. */
	private static final AreaOrder.ByLevel ORDER = new AreaOrder.ByLevel();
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
	private static Long2ObjectLinkedOpenHashMap<ArrayList<Entity>> byAreaBuf = new Long2ObjectLinkedOpenHashMap<>(256);
	private static ArrayList<ArrayList<Entity>> bucketPool = new ArrayList<>(256);
	private static int bucketsUsed;
	private static final ArrayList<Entity> mainBuf = new ArrayList<>(128);
	private static final ArrayList<MainReasons.Slot> whyBuf = new ArrayList<>(128);
	private static ConcurrentLinkedQueue<Entity> deferredBuf = new ConcurrentLinkedQueue<>();

	private static ArrayList<Entity> bucketFor(Long2ObjectLinkedOpenHashMap<ArrayList<Entity>> byArea, long area) {
		ArrayList<Entity> b = byArea.get(area);
		if (b != null) return b;
		if (bucketsUsed < bucketPool.size()) {
			b = bucketPool.get(bucketsUsed);
		} else {
			b = new ArrayList<>(32);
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
		Long2ObjectLinkedOpenHashMap<ArrayList<Entity>> byArea = byAreaBuf;
		ArrayList<Entity> main = mainBuf;
		ArrayList<MainReasons.Slot> why = whyBuf;
		ConcurrentLinkedQueue<Entity> deferred = deferredBuf;
		boolean timedOut = false;
		try {
		double speedLimit = AreaSpeed.limit(size);
		int[] count = {0};
		if (AreaChunks.FAST_LAYOUTS) {
			count[0] = SPEED.layout(list, speedLimit, size, byArea, main, why);
		} else {
			list.forEach(e -> {
				MainReasons.Slot reason = mainReason(e, speedLimit, size);
				if (reason != null) {
					main.add(e);
					why.add(reason);
					return;
				}
				ChunkPos p = e.chunkPosition();
				bucketFor(byArea, AreaGrid.ofChunk(p.x(), p.z(), size)).add(e);
				count[0]++;
			});
		}
		// strict: счёт тиков каждой сущности для проверки инвариантов в конце (AreaInvariants); в soft — исходный обработчик
		AreaCheck.Ticks<Entity> counted = AreaInvariants.on() ? new AreaCheck.Ticks<>() : null;
		Consumer<Entity> tick = counted == null ? consumer : counted.wrap(consumer);
		AreaPhase.Result r = null;
		boolean debug = DebugReporter.on();
		String dim = debug ? level.dimension().identifier().toString() : null;
		if (!byArea.isEmpty()) {
			AreaPhase phase = AreaRuntime.phase();
			long[] areas;
			if (ORDER_BY_TIME) {
				if (!orderLogged) {
					orderLogged = true;
					LOG.info("Порядок раздачи областей фазы сущностей — по времени прошлого тика (areaOrderByTime)");
				}
				// времена прошлой фазы читаются до record: та очищает карту мира под эту фазу
				areas = ORDER.order(level, byArea.keySet().toLongArray(), a -> {
					List<Entity> l = byArea.get(a);
					return l == null ? 0 : l.size();
				});
				phase.recordOrder(ORDER.record(level));
			} else {
				areas = AreaOrder.heavyFirst(byArea.keySet().toLongArray(), a -> byArea.get(a).size());
			}
			phase.serial(AreaSerial.now());
			double limit = AreaSpeed.limit(size);
			if (debug) DebugReporter.phaseDim(dim);
			try {
				r = phase.run(areas, a -> {
					List<Entity> mine = byArea.get(a);
					// тип тикаемой сущности — для отладочной отправки нарушения замка
					AreaPhase.Worker self = debug ? AreaPhase.currentWorker() : null;
					for (int i = 0; i < mine.size(); i++) {
						Entity e = mine.get(i);
						if (self != null) self.ticking = e.getType();
						ChunkPos p = e.chunkPosition();
						// к своей очереди сущность могли увести за замок или разогнать (взрыв соседа толкнул динамит к
						// границе в этом же тике): тогда её тик — главному потоку после барьера
						if (!AreaGrid.owns(a, p.x(), p.z(), size) || pushedOut(e, limit, size)) {
							deferred.add(e);
							continue;
						}
						tick.accept(e);
						AreaMovedEntities.ticked(e);
						// встряска (стенд): пауза между сущностями области
						if (AreaShake.GLOBAL != null) AreaShake.GLOBAL.pause();
					}
				}, AreaEntities::pump, TIMEOUT_NANOS);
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
		if (REASONS_ON) {
			// время сущности — от конца тика предыдущей до конца её тика: один замер времени на сущность
			long last = t;
			for (int i = 0; i < main.size(); i++) {
				Entity e = main.get(i);
				tick.accept(e);
				AreaMovedEntities.ticked(e);
				long now = System.nanoTime();
				why.get(i).add(now - last);
				last = now;
			}
			for (Entity e; (e = deferred.poll()) != null; def++) {
				tickDeferred(e, tick, speedLimit, size);
				long now = System.nanoTime();
				REASONS.slot(MainReasons.Kind.DEFERRED, RULES.get(e.getClass()).name).add(now - last);
				last = now;
			}
		} else {
			for (int i = 0; i < main.size(); i++) {
				Entity e = main.get(i);
				tick.accept(e);
				AreaMovedEntities.ticked(e);
			}
			for (Entity e; (e = deferred.poll()) != null; def++) tickDeferred(e, tick, speedLimit, size);
		}
		long mainTook = System.nanoTime() - t;
		mainNanos += mainTook;
		if (debug) {
			DebugReporter.phase(TickStats.Phase.MAIN, mainTook);
			// сущности и игроки — на конце тика сервера, тем же счётом, что в режиме «только статистика» (RozbThreads)
			DebugReporter.areas(r == null ? 0 : r.areas());
		}
		ticks++;
		entitiesSum += count[0];
		mainSum += main.size();
		deferredSum += def;
		if (r != null) {
			areasSum += r.areas();
			parallelSum += r.maxParallel();
			safepoints += r.safepoints();
			phaseNanos += r.nanos();
			maxPhaseNanos = Math.max(maxPhaseNanos, r.nanos());
			workTicks++;
			workNanosSum += r.workNanos();
			maxAreaNanosSum += r.maxAreaNanos();
		}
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

	/** Раскладка сущностей с проверкой скорости в пуле ({@code fastLayouts}). Только главный поток. */
	private static final SpeedPass SPEED = new SpeedPass();

	/**
	 * Раскладка сущностей по областям с проверкой скорости ({@link #fast}) в пуле — ключ {@code fastLayouts}
	 * ({@link AreaChunks#FAST_LAYOUTS}). Итог тот же, что у обхода {@link #mainReason} подряд:
	 * <ol>
	 * <li>главный поток проходит список по порядку и делает первую часть ({@link #early}) — снимки переноса, пассажиры,
	 * правила по классу и типу; сущности без найденной причины — в очередь на проверку скорости;</li>
	 * <li>потоки общего пула ({@link TrackerRuntime#sharedPool}, как у счёта мобов) считают {@link #fast} для очереди —
	 * дорогое в ней чтение атрибутов скорости (карта атрибутов, два поиска, пересчёт значения), то есть промахи кэша
	 * процессора; главный поток в это время стоит на барьере пула, мир никто не меняет;</li>
	 * <li>главный поток проходит список ещё раз по порядку: причина из первой части, иначе {@link #late} с готовой
	 * скоростью, и раскладывает в том же порядке, что и обход подряд.</li>
	 * </ol>
	 * Между первой частью и проверкой скорости сущности ничего не меняется: первая часть скорости и атрибутов не трогает
	 * (детектор переноса {@link AreaMovedEntities#check} читает места, путь, памяти мозга и поля целей и поведений, а
	 * пишет только своё состояние переноса в сущности), а {@code fast} читает их как и раньше — у тех же сущностей, в
	 * том же состоянии. Детектор переноса — только здесь, в первой части на главном потоке, до раздачи пулу. Нет пула, мало сущностей или сбой шага — скорость считается на месте, как раньше. Самопроверка —
	 * {@code -Drozb.threads.area.speedCheck=true}: каждую скорость из пула пересчитать на месте, расхождение — ERROR.
	 */
	static final class SpeedPass {
		/** Меньше — пул не окупает своей раздачи. */
		static final int MIN_POOL = 512;
		private static final int CHUNK = 256;
		private static final long TIMEOUT_NANOS = 5_000_000_000L;
		private static final boolean CHECK = Boolean.getBoolean("rozb.threads.area.speedCheck");

		private Entity[] all = new Entity[4096];
		private Rule[] rules = new Rule[4096];
		private MainReasons.Slot[] reasons = new MainReasons.Slot[4096];
		private int[] pending = new int[4096];
		private boolean[] fast = new boolean[4096];
		private int n;
		long pooled;
		private long mismatches;
		private boolean logged;

		/** Разложить; возвращает число сущностей в областях. */
		int layout(EntityTickList list, double speedLimit, int size, Long2ObjectLinkedOpenHashMap<ArrayList<Entity>> byArea,
				ArrayList<Entity> main, ArrayList<MainReasons.Slot> why) {
			n = 0;
			list.forEach(this::add);
			Entity[] es = all;
			Rule[] rls = rules;
			MainReasons.Slot[] rs = reasons;
			if (pending.length < es.length) pending = new int[es.length];
			int[] idx = pending;
			int np = 0;
			for (int i = 0; i < n; i++) {
				Entity e = es[i];
				Rule rule = RULES.get(e.getClass());
				rls[i] = rule;
				MainReasons.Slot s = early(e, rule, speedLimit, size);
				rs[i] = s;
				if (s == null) idx[np++] = i;
			}
			if (fast.length < np) fast = new boolean[es.length];
			boolean[] f = fast;
			if (np >= MIN_POOL && pool(np, speedLimit)) {
				pooled += np;
				if (!logged) {
					logged = true;
					LOG.info("Раскладка сущностей: проверка скорости идёт в общем пуле (fastLayouts){}", CHECK ? "; самопроверка включена" : "");
				}
				if (CHECK) check(np, speedLimit);
			} else {
				for (int k = 0; k < np; k++) f[k] = fast(es[idx[k]], speedLimit);
			}
			int count = 0;
			for (int i = 0, k = 0; i < n; i++) {
				Entity e = es[i];
				MainReasons.Slot reason = rs[i];
				if (reason == null) reason = late(e, rls[i], f[k++], size);
				if (reason != null) {
					main.add(e);
					why.add(reason);
					continue;
				}
				ChunkPos p = e.chunkPosition();
				bucketFor(byArea, AreaGrid.ofChunk(p.x(), p.z(), size)).add(e);
				count++;
			}
			// сущности и ячейки не держать до следующего тика
			java.util.Arrays.fill(es, 0, n, null);
			java.util.Arrays.fill(rls, 0, n, null);
			java.util.Arrays.fill(rs, 0, n, null);
			return count;
		}

		private void add(Entity e) {
			if (n == all.length) {
				all = java.util.Arrays.copyOf(all, n * 2);
				rules = java.util.Arrays.copyOf(rules, n * 2);
				reasons = java.util.Arrays.copyOf(reasons, n * 2);
			}
			all[n++] = e;
		}

		/** Скорость очереди в общем пуле; {@code false} — не вышло, считать на месте. */
		private boolean pool(int np, double speedLimit) {
			TrackerPool pool = TrackerRuntime.sharedPool();
			if (pool == null) return false;
			final Entity[] es = all;
			final int[] idx = pending;
			final boolean[] out = fast;
			int chunks = (np + CHUNK - 1) / CHUNK;
			TrackerPool.StepResult r;
			try {
				r = pool.run("скорость сущностей", chunks, 1, c -> {
					for (int k = c * CHUNK, end = Math.min(np, k + CHUNK); k < end; k++) out[k] = fast(es[idx[k]], speedLimit);
				}, TIMEOUT_NANOS);
			} catch (RuntimeException e) {
				return false;
			}
			if (r.outcome() != TrackerPool.Outcome.DONE) {
				// пул после сбоя мёртв — с ним выключается и параллельная фаза трекера: ERROR и отказ этапа в сводке
				TrackerRuntime.sharedStepFailed("скорость сущностей", pool, r);
				return false;
			}
			return true;
		}

		/** Самопроверка: скорость из пула против проверки на месте; при расхождении в дело идёт проверка на месте. */
		private void check(int np, double speedLimit) {
			for (int k = 0; k < np; k++) {
				Entity e = all[pending[k]];
				boolean here = fast(e, speedLimit);
				if (here != fast[k]) {
					fast[k] = here;
					if (mismatches++ < 20) {
						LOG.error("Раскладка сущностей: скорость из пула ({}) не совпала с проверкой на месте ({}) у {}", !here, here, e);
					}
				}
			}
		}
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

	/** Точка безопасности: загрузка чанков, которых попросили потоки областей. Главный поток, все области стоят. */
	static void pump(List<AreaPhase.Request> reqs) {
		AreaRuntime.pump(reqs);
	}

	/** Поток области попросил чанк, которого нет. */
	public static Object load(ServerChunkCache cache, int x, int z, net.minecraft.world.level.chunk.status.ChunkStatus status) {
		AreaPhase p = AreaRuntime.existing();
		return AreaRuntime.loadChunk(cache, x, z, status);
	}

	private static void report() {
		String line = org.slf4j.helpers.MessageFormatter.arrayFormat("Тик сущностей по областям за {} тиков миров: сущностей в областях на тик {}, на главном {}, отложено {}, записей барьера {}; "
				+ "областей {}, одновременно до {}; фаза {} мс в среднем, худшая {} мс; главный поток {} мс в среднем; точек "
				+ "безопасности {}; в тиках с областями ({}): фаза {} мс, работа потоков {} мс, самая долгая область {} мс",
			new Object[] {ticks, avg(entitiesSum), avg(mainSum), avg(deferredSum), avg(barrierSum), avg(areasSum), avg(parallelSum),
			String.format("%.2f", phaseNanos / 1e6 / ticks), String.format("%.2f", maxPhaseNanos / 1e6),
			String.format("%.2f", mainNanos / 1e6 / ticks), safepoints, workTicks, perWork(phaseNanos), perWork(workNanosSum), perWork(maxAreaNanosSum)}).getMessage();
		if (AreaChunks.FAST_LAYOUTS) {
			line += String.format("; скорость сущностей в пуле: %.1f на тик", (double) SPEED.pooled / Math.max(1, ticks));
			SPEED.pooled = 0;
		}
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
		ticks = areasSum = parallelSum = entitiesSum = mainSum = deferredSum = barrierSum = safepoints = phaseNanos = maxPhaseNanos = mainNanos = 0;
		workTicks = workNanosSum = maxAreaNanosSum = 0;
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

	private static String perWork(long nanos) {
		return String.format("%.2f", nanos / 1e6 / Math.max(1, workTicks));
	}

	private static String avg(long sum) {
		return String.format("%.1f", (double) sum / Math.max(1, ticks));
	}
}
