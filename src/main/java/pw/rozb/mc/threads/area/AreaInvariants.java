package pw.rozb.mc.threads.area;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.shorts.Short2ObjectMap;
import net.minecraft.CrashReport;
import net.minecraft.ReportedException;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.village.poi.PoiRecord;
import net.minecraft.world.entity.ai.village.poi.PoiSection;
import net.minecraft.world.entity.boss.enderdragon.EnderDragonPart;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.LevelTicks;
import net.minecraft.world.ticks.ScheduledTick;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pw.rozb.mc.threads.ThreadsState;

import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Проверка инвариантов фазы областей на барьере — только в {@code strict}
 * (стенд), в {@code soft} не стоит ничего: одна проверка флага на барьер. Главный поток, после барьера фазы чанков
 * ({@link AreaChunks}) и в конце тика сущностей по областям ({@link AreaEntities}), когда все потоки областей стоят.
 * Нарушение — как нарушение замка в {@code strict} ({@link AreaViolations}): запись в счётчик нарушений, предупреждение
 * в журнал с примерами, затем исключение — сервер останавливается с отчётом о падении и сохранением миров.
 *
 * <p>Что сверяется (план писался под список тика на область; у нас список тика один на мир, а по областям сущности
 * раскладывает главный поток перед каждой фазой — поэтому «ровно в одном списке, и он — её области» стало «список тика
 * совпадает с ванильным правилом, а раскладка тикнула каждую сущность ровно один раз»):
 * <ol>
 *   <li><b>Тики сущностей</b> (только в тике сущностей): каждая разложенная сущность тикнула ровно один раз — ни двойного
 *       тика, ни пропуска ({@link AreaCheck.Ticks}).</li>
 *   <li><b>Список тика</b>: в нём только живые сущности реестра под своим номером; сущность реестра в нём тогда и только
 *       тогда, когда её секция тикает или она тикает всегда (игрок) — ванильное правило {@code getEffectiveStatus}.</li>
 *   <li><b>Секции</b>: сущность лежит ровно в одной секции, это секция её колбэка, ключ колбэка совпадает с секцией её
 *       позиции и с ключом в хранилище секций; снятых сущностей в секциях нет; каждая сущность реестра лежит в секции,
 *       и секция доступна (не скрыта).</li>
 *   <li><b>Реестр</b>: {@code byId} и {@code byUuid} — одни и те же сущности, номер ключа совпадает с номером сущности;
 *       каждый UUID реестра есть в {@code knownUuids}.</li>
 *   <li><b>Трекер</b>: каждая сущность реестра, которую ваниль отслеживает (не часть дракона, дальность типа не 0), есть
 *       в {@code entityMap}; каждая запись {@code entityMap} — живая сущность реестра под тем же номером.</li>
 *   <li><b>Отложенные тики</b> блоков и жидкостей: тик лежит в контейнере своего чанка и есть в наборе позиций
 *       контейнера; голова очереди — наименьший тик (куча цела); у непустого контейнера есть запись «ближайший тик» не
 *       позже головы.</li>
 *   <li><b>POI</b>: {@code 0 ≤ freeTickets ≤ предел типа}; запись лежит в секции своей позиции.</li>
 *   <li><b>Счётчики лимита мобов</b> сходятся с пересчётом — при каждом пересчёте состояния спавна, не на барьере
 *       ({@link AreaChunks}: счёт по областям против второго обхода, параллельный счёт против ванильного, обе сверки в
 *       {@code strict} каждый раз, расхождение — сюда, {@link #mobCounts}).</li>
 * </ol>
 * Ошибка самой проверки (чужой мод заменил структуру) — не нарушение: эта часть выключается до перезапуска, ERROR в
 * журнал.
 */
public final class AreaInvariants {
	private static final Logger LOG = LoggerFactory.getLogger("rozb-threads");
	private static volatile boolean on;
	/** Части проверки, которые упали сами (чужая структура), — выключены до перезапуска. Главный поток. */
	private static boolean entitiesBroken, ticksBroken, poiBroken;

	private AreaInvariants() {
	}

	/** Включить проверки ({@code violationMode: strict}); задаёт мод при запуске. */
	public static void strict(boolean v) {
		on = v;
	}

	public static boolean on() {
		return on;
	}

	/**
	 * POI сверяются раз во столько проверок (свойство {@code rozb.threads.area.invariants.poiEvery}): на копии живого
	 * мира в загруженных чанках около миллиона POI, полный обход на каждом барьере опускал стенд до тика в секунды.
	 * Порча счётчика мест остаётся навсегда — раз в 20 проверок (на «базах» около раза в секунду) её не пропустить.
	 */
	private static final int POI_EVERY = Math.max(1, Integer.getInteger("rozb.threads.area.invariants.poiEvery", 20));
	private static long poiTurn;

	/** После барьера фазы чанков мира; {@code areas} — области фазы. */
	static void afterChunks(ServerLevel level, long[] areas) {
		if (!on) return;
		run(level, "тик чанков", null, null, areas);
	}

	/** Конец тика сущностей по областям: сущности главного потока тоже отработали. */
	static void afterEntities(ServerLevel level, AreaCheck.Ticks<Entity> ticks, Collection<? extends Collection<Entity>> laidOut,
			long[] areas) {
		if (!on) return;
		run(level, "тик сущностей", ticks, laidOut, areas);
	}

	/**
	 * Области фазы и их соседи по замку 3×3: писать отложенные тики и POI потоки областей могут только здесь, остальное
	 * в фазе трогал лишь главный поток.
	 */
	static it.unimi.dsi.fastutil.longs.LongOpenHashSet near(long[] areas) {
		it.unimi.dsi.fastutil.longs.LongOpenHashSet out = new it.unimi.dsi.fastutil.longs.LongOpenHashSet(areas.length * 9);
		for (long a : areas) {
			int x = AreaGrid.x(a), z = AreaGrid.z(a);
			for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) out.add(AreaGrid.key(x + dx, z + dz));
		}
		return out;
	}

	/**
	 * Отрицательный контроль (стенд): {@code -Drozb.threads.debug.invariantFault=N} — перед N-й проверкой тика сущностей
	 * убрать из списка тика одну тикающую сущность (настоящая порча); проверка обязана её поймать и остановить сервер.
	 */
	private static final long FAULT_AT = Long.getLong("rozb.threads.debug.invariantFault", 0L);
	private static long entityChecks;

	private static void fault(ServerLevel level, String where) {
		if (FAULT_AT <= 0 || !where.equals("тик сущностей") || ++entityChecks != FAULT_AT) return;
		for (Entity e : level.entityTickList.active.values()) {
			if (e.isAlwaysTicking()) continue;
			LOG.warn("Инварианты фазы областей: отрицательный контроль — убираю из списка тика {}", name(e));
			level.entityTickList.remove(e);
			return;
		}
		entityChecks--;
	}

	private static void run(ServerLevel level, String where, AreaCheck.Ticks<Entity> ticks, Collection<? extends Collection<Entity>> laidOut,
			long[] areas) {
		if (FAULT_AT > 0) fault(level, where);
		it.unimi.dsi.fastutil.longs.LongOpenHashSet near = near(areas);
		int size = AreaRuntime.areaSize();
		AreaCheck c = new AreaCheck(level.dimension().identifier().getPath() + ", " + where);
		if (ticks != null) ticks.check(laidOut, c, AreaInvariants::name);
		if (!entitiesBroken) {
			try {
				entities(level, c);
			} catch (RuntimeException e) {
				entitiesBroken = true;
				LOG.error("Инварианты фазы областей: проверка сущностей упала и выключена до перезапуска", e);
			}
		}
		if (!ticksBroken) {
			try {
				scheduled(level.getBlockTicks(), c, near, size);
				scheduled(level.getFluidTicks(), c, near, size);
			} catch (RuntimeException e) {
				ticksBroken = true;
				LOG.error("Инварианты фазы областей: проверка отложенных тиков упала и выключена до перезапуска", e);
			}
		}
		if (!poiBroken && poiTurn++ % POI_EVERY == 0) {
			try {
				poi(level, c, near, size);
			} catch (RuntimeException e) {
				poiBroken = true;
				LOG.error("Инварианты фазы областей: проверка POI упала и выключена до перезапуска", e);
			}
		}
		AreaCheck.account(c);
		if (c.violations() > 0) report(c);
	}

	/** Счёт мобов не сошёлся с пересчётом ({@link AreaChunks}); {@code what} — что с чем и в чём разница. */
	static void mobCounts(ServerLevel level, String kind, String what) {
		if (!on) return;
		AreaCheck c = new AreaCheck(level.dimension().identifier().getPath() + ", пересчёт мобов");
		c.add(kind, what);
		AreaCheck.account(c);
		report(c);
	}

	@SuppressWarnings("rawtypes")
	private static void entities(ServerLevel level, AreaCheck c) {
		PersistentEntitySectionManager<Entity> m = level.entityManager;
		Int2ObjectMap<Entity> byId = m.visibleEntityStorage.byId;
		Map<UUID, Entity> byUuid = m.visibleEntityStorage.byUuid;
		Set<UUID> known = m.knownUuids;
		Long2ObjectMap<EntitySection<Entity>> sections = m.sectionStorage.sections;
		Int2ObjectMap<Entity> active = level.entityTickList.active;
		Int2ObjectMap<ChunkMap.TrackedEntity> tracked = level.getChunkSource().chunkMap.entityMap;

		// секции: где лежит каждая сущность
		IdentityHashMap<Entity, EntitySection<Entity>> sectionOf = new IdentityHashMap<>();
		long n = 0;
		for (long key : sections.keySet().toLongArray()) {
			EntitySection<Entity> s = sections.get(key);
			if (s == null) continue;
			for (Entity e : s.storage.getAllInstances()) {
				n++;
				if (sectionOf.put(e, s) != null) c.add("сущность в двух секциях", name(e));
				if (e.isRemoved()) {
					c.add("в секции снятая сущность", name(e));
					continue;
				}
				if (e.levelCallback instanceof PersistentEntitySectionManager.Callback cb) {
					if (cb.currentSection != s) c.add("секция сущности не та, что в её колбэке", name(e));
					else if (cb.currentSectionKey != key) c.add("ключ секции в колбэке не тот, под которым секция лежит", name(e));
					else if (cb.currentSectionKey != SectionPos.asLong(e.blockPosition())) c.add("секция сущности не совпадает с её позицией", name(e));
				} else {
					c.add("у сущности в секции колбэк не секционный", name(e));
				}
			}
		}

		// реестр, список тика и трекер — по реестру
		synchronized (byId) {
			for (Int2ObjectMap.Entry<Entity> en : byId.int2ObjectEntrySet()) {
				n++;
				int id = en.getIntKey();
				Entity e = en.getValue();
				if (e.getId() != id) c.add("номер в byId не совпадает с номером сущности", name(e) + " под " + id);
				if (e.isRemoved()) c.add("в реестре снятая сущность", name(e));
				if (byUuid.get(e.getUUID()) != e) c.add("byUuid не указывает на сущность из byId", name(e));
				if (!known.contains(e.getUUID())) c.add("UUID сущности реестра нет в knownUuids", name(e));
				EntitySection<Entity> s = sectionOf.get(e);
				boolean ticking;
				if (s == null) {
					c.add("сущность реестра не лежит ни в одной секции", name(e));
					ticking = e.isAlwaysTicking();
				} else {
					if (!e.isAlwaysTicking() && !s.getStatus().isAccessible()) c.add("в реестре сущность скрытой секции", name(e));
					ticking = e.isAlwaysTicking() || s.getStatus().isTicking();
				}
				boolean inList = active.get(id) == e;
				if (ticking && !inList) c.add("тикающая сущность не в списке тика", name(e));
				else if (!ticking && inList) c.add("в списке тика сущность нетикающей секции", name(e));
				if (!(e instanceof EnderDragonPart) && e.getType().clientTrackingRange() != 0) {
					ChunkMap.TrackedEntity t = tracked.get(id);
					if (t == null || t.entity != e) c.add("отслеживаемая сущность не в entityMap", name(e));
				}
			}
			if (byId.size() != byUuid.size()) c.add("размеры byId и byUuid разные", byId.size() + " и " + byUuid.size());
			for (Entity e : byUuid.values()) {
				if (byId.get(e.getId()) != e) c.add("в byUuid сущность не из byId", name(e));
			}
			for (Int2ObjectMap.Entry<Entity> en : active.int2ObjectEntrySet()) {
				n++;
				Entity e = en.getValue();
				if (e.isRemoved()) c.add("в списке тика снятая сущность", name(e));
				else if (byId.get(en.getIntKey()) != e) c.add("в списке тика сущность не из реестра", name(e));
			}
			for (Int2ObjectMap.Entry<ChunkMap.TrackedEntity> en : tracked.int2ObjectEntrySet()) {
				n++;
				Entity e = en.getValue().entity;
				if (e.isRemoved()) c.add("в entityMap снятая сущность", name(e));
				else if (byId.get(en.getIntKey()) != e) c.add("запись entityMap — не сущность реестра", name(e));
			}
		}
		c.counted("сущностей и записей реестров", n);
	}

	/**
	 * Отложенные тики — только через открытые методы контейнера: Lithium ({@code world.tick_scheduler}) заменяет его
	 * очередь своей и обнуляет ванильное поле.
	 */
	private static <T> void scheduled(LevelTicks<T> lt, AreaCheck c, it.unimi.dsi.fastutil.longs.LongSet near, int size) {
		Long2ObjectMap<LevelChunkTicks<T>> all = lt.allContainers;
		Long2LongMap next = lt.nextTickForContainer;
		long[] n = {0};
		for (Long2ObjectMap.Entry<LevelChunkTicks<T>> en : all.long2ObjectEntrySet()) {
			long key = en.getLongKey();
			if (!near.contains(AreaGrid.ofChunk(ChunkPos.getX(key), ChunkPos.getZ(key), size))) continue;
			LevelChunkTicks<T> ct = en.getValue();
			ScheduledTick<T> head = ct.peek();
			List<ScheduledTick<T>> ticks = ct.getAll().toList();
			for (ScheduledTick<T> t : ticks) {
				n[0]++;
				if (ChunkPos.pack(t.pos()) != key) c.add("отложенный тик не в контейнере своего чанка", pos(t.pos()) + " в " + chunk(key));
				else if (!ct.hasScheduledTick(t.pos(), t.type())) c.add("отложенного тика нет в наборе позиций контейнера", pos(t.pos()));
			}
			if (head == null) {
				if (!ticks.isEmpty()) c.add("у контейнера с тиками пустая голова очереди", chunk(key));
				continue;
			}
			if (!AreaCheck.headIsLeast(head, ticks, ScheduledTick.DRAIN_ORDER)) c.add("голова очереди отложенных тиков не наименьшая", chunk(key));
			if (!next.containsKey(key) || next.get(key) > head.triggerTick()) {
				c.add("у контейнера с тиками нет верной записи «ближайший тик»", chunk(key));
			}
		}
		c.counted("отложенных тиков", n[0]);
	}

	@SuppressWarnings("unchecked")
	private static void poi(ServerLevel level, AreaCheck c, it.unimi.dsi.fastutil.longs.LongSet near, int size) {
		Long2ObjectMap<Optional<?>> storage = (Long2ObjectMap<Optional<?>>) (Object) level.getPoiManager().storage;
		long n = 0;
		for (Long2ObjectMap.Entry<Optional<?>> en : storage.long2ObjectEntrySet()) {
			Optional<?> o = en.getValue();
			if (o == null || o.isEmpty()) continue;
			long key = en.getLongKey();
			if (!near.contains(AreaGrid.ofChunk(SectionPos.x(key), SectionPos.z(key), size))) continue;
			Short2ObjectMap<PoiRecord> records = ((PoiSection) o.get()).records;
			for (PoiRecord r : records.values()) {
				n++;
				String k = AreaCheck.tickets(r.getFreeTickets(), r.getPoiType().value().maxTickets());
				if (k != null) c.add(k, pos(r.getPos()) + ": " + r.getFreeTickets());
				if (SectionPos.asLong(r.getPos()) != key) c.add("POI не в секции своей позиции", pos(r.getPos()));
			}
		}
		c.counted("POI", n);
	}

	/**
	 * Нарушения — в счётчик и журнал, затем исключение: проверки идут только в {@code strict}, а там нарушение
	 * останавливает сервер (отчёт о падении, миры сохраняются), как нарушение замка.
	 */
	private static void report(AreaCheck c) {
		for (var e : c.kinds().entrySet()) ThreadsState.violations().record("инвариант " + c.where + ": " + e.getKey(), e.getValue());
		LOG.warn("Инварианты фазы областей ({}): нарушений {} — {}; примеры: {}", c.where, c.violations(), c.kinds(), c.examples());
		IllegalStateException e = new IllegalStateException("rozb-threads, нарушение инвариантов фазы областей (" + c.where
			+ "): " + c.violations() + ", " + c.kinds() + "; примеры: " + c.examples());
		CrashReport report = CrashReport.forThrowable(e, "rozb-threads: инварианты фазы областей");
		report.addCategory("rozb-threads: инварианты").setDetail("Примеры", String.join("\n", c.examples()));
		throw new ReportedException(report);
	}

	static String name(Entity e) {
		return EntityType.getKey(e.getType()).getPath() + "#" + e.getId() + " " + pos(e.blockPosition());
	}

	private static String pos(BlockPos p) {
		return p.getX() + "," + p.getY() + "," + p.getZ();
	}

	private static String chunk(long key) {
		return "чанк " + ChunkPos.getX(key) + "," + ChunkPos.getZ(key);
	}

	/** Части раскладки для {@link AreaCheck.Ticks#check}: области и список главного потока. */
	static List<Collection<Entity>> parts(Collection<? extends Collection<Entity>> areas, Collection<Entity> main) {
		List<Collection<Entity>> out = new ArrayList<>(areas);
		out.add(main);
		return out;
	}
}
