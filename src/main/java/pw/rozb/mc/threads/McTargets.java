package pw.rozb.mc.threads;

/**
 * Цели миксинов и ранних проверок, у которых дескриптор зависит от версии Minecraft. Исходник мода — под 26.3 (проект
 * {@code :threads}); вариант под 26.2 ({@code :mc-26.2}) собирается из него же через препроцессор
 * ({@code mods/threads/mc.gradle}), и строки ниже — одно из немногих мест, где версии расходятся. Константы времени
 * компиляции: подставляются прямо в аннотации миксинов, класс в рантайме не грузится.
 *
 * <p>26.2 → 26.3: {@code ServerChunkCache.tickChunks} и {@code tickSpawningChunk} потеряли прошедшее время
 * ({@code long}: время обитания чанка теперь +1 за тик), {@code NaturalSpawner.createState} вместо списка сущностей
 * получает мир и берёт {@code level.getAllEntities} сам; {@code NaturalSpawner.mobsAt} потерял параметр биома
 * ({@code Holder<Biome>}): список мобов точки берётся из атрибутов окружения мира в этой точке
 * ({@code ChunkGenerator.getMobsAt(Level, …)}).
 */
public final class McTargets {
	private McTargets() {
	}

	//#if MC>=26.3
	/** {@code ServerChunkCache.tickChunks}. */
	public static final String TICK_CHUNKS_DESC = "(Lnet/minecraft/util/profiling/ProfilerFiller;)V";
	/** {@code ServerChunkCache.tickSpawningChunk}. */
	public static final String TICK_SPAWNING_CHUNK_DESC = "(Lnet/minecraft/world/level/chunk/LevelChunk;Ljava/util/List;"
		+ "Lnet/minecraft/world/level/NaturalSpawner$SpawnState;)V";
	/** Второй параметр {@code NaturalSpawner.createState}. */
	private static final String CREATE_STATE_SOURCE = "Lnet/minecraft/server/level/ServerLevel;";
	/** Хвост параметров {@code NaturalSpawner.mobsAt} после точки: в 26.3 биома нет. */
	private static final String MOBS_AT_BIOME = "";
	//#else
	//$ public static final String TICK_CHUNKS_DESC = "(Lnet/minecraft/util/profiling/ProfilerFiller;J)V";
	//$ public static final String TICK_SPAWNING_CHUNK_DESC = "(Lnet/minecraft/world/level/chunk/LevelChunk;JLjava/util/List;"
	//$ 	+ "Lnet/minecraft/world/level/NaturalSpawner$SpawnState;)V";
	//$ private static final String CREATE_STATE_SOURCE = "Ljava/lang/Iterable;";
	//$ private static final String MOBS_AT_BIOME = "Lnet/minecraft/core/Holder;";
	//#endif

	/** Селектор {@code tickChunks} для {@code method = …}. */
	public static final String TICK_CHUNKS = "tickChunks" + TICK_CHUNKS_DESC;
	/** Селектор {@code tickSpawningChunk} для {@code method = …}. */
	public static final String TICK_SPAWNING_CHUNK = "tickSpawningChunk" + TICK_SPAWNING_CHUNK_DESC;
	/** Цель {@code @At(INVOKE)}: вызов {@code NaturalSpawner.createState} в {@code tickChunks}. */
	public static final String CREATE_STATE = "Lnet/minecraft/world/level/NaturalSpawner;createState(I" + CREATE_STATE_SOURCE
		+ "Lnet/minecraft/world/level/NaturalSpawner$ChunkGetter;Lnet/minecraft/world/level/LocalMobCapCalculator;)"
		+ "Lnet/minecraft/world/level/NaturalSpawner$SpawnState;";
	/** Цель {@code @At(INVOKE)}: вызов {@code NaturalSpawner.mobsAt} (список мобов точки). */
	public static final String MOBS_AT = "Lnet/minecraft/world/level/NaturalSpawner;mobsAt(Lnet/minecraft/server/level/ServerLevel;"
		+ "Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/world/level/chunk/ChunkGenerator;"
		+ "Lnet/minecraft/world/entity/MobCategory;Lnet/minecraft/core/BlockPos;" + MOBS_AT_BIOME
		+ ")Lnet/minecraft/util/random/WeightedList;";
}
