package pw.rozb.mc.threads.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.LocalMobCapCalculator;
import net.minecraft.world.level.NaturalSpawner;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import pw.rozb.mc.threads.CreateStateCache;
import pw.rozb.mc.threads.McTargets;
import pw.rozb.mc.threads.CreateStateStats;
import pw.rozb.mc.threads.PhaseTimer;
import pw.rozb.mc.threads.RozbThreads;
import pw.rozb.mc.threads.ThreadsLog;
import pw.rozb.mc.threads.ThreadsState;
import pw.rozb.mc.threads.area.AreaChunks;
import pw.rozb.mc.threads.area.PerPlayerSpawnsBridge;

/**
 * Кэш {@code NaturalSpawner.createState} (этап 0, п. 0.7). Ванильный {@code tickChunks} каждый тик заново обходит
 * все сущности мира, чтобы собрать состояние спавна; здесь вызов обёрнут, и между пересчётами (раз в
 * {@code createStateCachePeriodTicks}) тик получает прошлое состояние — оно же остаётся в {@code lastSpawnState}.
 * Счётчики переиспользуемого состояния растут от спавна прошлых тиков (как и в ваниле — через {@code afterSpawn}),
 * но не видят мобов, умерших или появившихся иначе: лимит учитывается с опозданием до периода, возможен небольшой
 * перебор.
 *
 * <p>Кэш — поле {@code ServerChunkCache}, то есть свой у каждого мира и уходит вместе с ним при выгрузке.
 * Выключатель {@code stages.cheap.createStateCache} выключен — вызов идёт как в ваниле (только замер времени).
 * {@code require = 0}: если другой мод переписал {@code tickChunks}, сервер стартует, а в сводке и в логе — «не
 * применился» ({@code ThreadsMixinPlugin} или проверка первых тиков в {@code RozbThreads}); «применился» отмечает
 * первый вызов обработчика.
 *
 * <p>Async ({@code enableAsyncSpawn}) уносит спавн чанков пачкой в свой пул, не дожидаясь конца тика, поэтому
 * его поток может ещё звать {@code afterSpawn}/{@code canSpawn} у состояния, которое следующий тик берёт из кэша. Эти
 * методы Async сам оборачивает в {@code synchronized (state)} ({@code SpawnStateMixin}), карты
 * {@code LocalMobCapCalculator} у него потокобезопасные — главный поток при переиспользовании состояние только
 * читает теми же методами, поэтому новых гонок кэш не добавляет.
 */
@Mixin(ServerChunkCache.class)
public abstract class ServerChunkCacheMixin {
	@Unique
	private CreateStateCache<NaturalSpawner.SpawnState> rozbThreads$cache;
	/** Имена фаз {@code PhaseTimer} этого мира (пересчёт, из кэша) — собираются один раз. */
	@Unique
	private String[] rozbThreads$phases;

	@WrapOperation(method = McTargets.TICK_CHUNKS, require = 0, at = @At(value = "INVOKE", target = McTargets.CREATE_STATE))
	//#if MC>=26.3
	private NaturalSpawner.SpawnState rozbThreads$cachedCreateState(int spawnableChunkCount, ServerLevel createLevel,
			NaturalSpawner.ChunkGetter chunkGetter, LocalMobCapCalculator mobCaps, Operation<NaturalSpawner.SpawnState> original) {
		CreateStateStats stats = ThreadsState.createState();
		// 26.3: createState сам берёт createLevel.getAllEntities(); исходный вызов получает мир, а не список
		Iterable<Entity> entities = createLevel.getAllEntities();
		AreaChunks.Create call = (list, getter, caps) -> original.call(spawnableChunkCount, createLevel, getter, caps);
	//#else
	//$ private NaturalSpawner.SpawnState rozbThreads$cachedCreateState(int spawnableChunkCount, Iterable<Entity> entities,
	//$ 		NaturalSpawner.ChunkGetter chunkGetter, LocalMobCapCalculator mobCaps, Operation<NaturalSpawner.SpawnState> original) {
	//$ 	CreateStateStats stats = ThreadsState.createState();
	//$ 	// 26.2: список сущностей приходит параметром (C2ME notickvd подменяет его фильтром) — ваниль обходит переданный
	//$ 	AreaChunks.Create call = (list, getter, caps) -> original.call(spawnableChunkCount, list, getter, caps);
	//#endif
		if (stats.seen()) ThreadsLog.detail(RozbThreads.LOG, "Кэш createState: миксин в ServerChunkCache.tickChunks применился, кэш {}",
			stats.enabled() ? "включён, период " + stats.period() + " тиков" : "выключен (выключатель в конфиге)");
		PhaseTimer timer = ThreadsState.timer();
		ServerLevel level = (ServerLevel) ((ServerChunkCache) (Object) this).getLevel();
		String[] phases = rozbThreads$phases;
		if (phases == null) {
			String dim = level.dimension().identifier().getPath();
			phases = rozbThreads$phases = new String[] {CreateStateStats.PHASE_RECOMPUTE + " " + dim,
				CreateStateStats.PHASE_REUSE + " " + dim};
		}
		if (!stats.enabled()) {
			long t = timer.now();
			NaturalSpawner.SpawnState s = AreaChunks.create(level, spawnableChunkCount, entities, chunkGetter, mobCaps, call);
			timer.record(phases[0], timer.now() - t);
			return s;
		}
		long t = timer.now();
		CreateStateCache<NaturalSpawner.SpawnState> cache = rozbThreads$cache;
		if (cache == null || cache.period() != stats.period()) {
			cache = rozbThreads$cache = new CreateStateCache<>(stats.period());
		}
		CreateStateCache.Decision d = cache.decide(level.getServer().getTickCount(), level.getGameTime());
		stats.count(d);
		if (!d.recompute()) {
			NaturalSpawner.SpawnState s = cache.state();
			PerPlayerSpawnsBridge.beforeReuse(s);
			timer.record(phases[1], timer.now() - t);
			return s;
		}
		NaturalSpawner.SpawnState s = AreaChunks.create(level, spawnableChunkCount, entities, chunkGetter, mobCaps, call);
		cache.put(s);
		timer.record(phases[0], timer.now() - t);
		return s;
	}
}
