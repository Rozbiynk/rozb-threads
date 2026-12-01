package pw.rozb.mc.threads.dryrun;

/**
 * Точки внедрения сухого прогона. {@link Kind#FRAME} — вызов, время которого привязывается к чанку (своё время без
 * вложенных точек); {@link Kind#WORLD} и {@link Kind#SERVER} — фазы тика мира и сервера (время по часам главного
 * потока, вместе со всем вложенным) для сверки и для работы, которая в области не уходит. Чистая Java.
 */
public enum DryRunPoint {
	ENTITY(Kind.FRAME, "entity", "ServerLevel.tickNonPassenger"),
	BLOCK_ENTITY(Kind.FRAME, "blockEntity", "LevelChunk$BoundTickingBlockEntity.tick"),
	CHUNK(Kind.FRAME, "chunk", "ServerLevel.tickChunk"),
	SPAWN(Kind.FRAME, "spawn", "ServerChunkCache.tickSpawningChunk"),
	BLOCK_TICK(Kind.FRAME, "blockTick", "BlockState.tick в ServerLevel.tickBlock"),
	FLUID_TICK(Kind.FRAME, "fluidTick", "FluidState.tick в ServerLevel.tickFluid"),
	BLOCK_EVENT(Kind.FRAME, "blockEvent", "ServerLevel.doBlockEvent"),

	WORLD_TICK(Kind.WORLD, "worldTick", "ServerLevel.tick — тик мира целиком"),
	BLOCK_TICKS(Kind.WORLD, "blockTicks", "LevelTicks.tick блоков в ServerLevel.tick"),
	FLUID_TICKS(Kind.WORLD, "fluidTicks", "LevelTicks.tick флюидов в ServerLevel.tick"),
	CHUNK_SOURCE(Kind.WORLD, "chunkSource", "ServerChunkCache.tick целиком"),
	TICK_CHUNKS(Kind.WORLD, "tickChunks", "ServerChunkCache.tickChunks — спавн, тик чанков, createState"),
	TRACKER(Kind.WORLD, "tracker", "ChunkMap.tick() — трекер сущностей"),
	BLOCK_EVENTS(Kind.WORLD, "blockEvents", "ServerLevel.runBlockEvents"),
	ENTITIES(Kind.WORLD, "entities", "фаза сущностей ServerLevel.tick (от «entities» до tickBlockEntities)"),
	BLOCK_ENTITIES(Kind.WORLD, "blockEntities", "Level.tickBlockEntities"),

	SERVER_TICK(Kind.SERVER, "serverTick", "MinecraftServer.tickServer — тик сервера целиком"),
	CONNECTION(Kind.SERVER, "connection", "tickConnection — сеть и тик игроков"),
	SEND_CHUNKS(Kind.SERVER, "sendChunks", "PlayerChunkSender.sendNextChunks — отправка чанков");

	public enum Kind {
		FRAME, WORLD, SERVER
	}

	public static final int COUNT = values().length;
	public static final int WORLD_COUNT = count(Kind.WORLD);
	public static final int SERVER_COUNT = count(Kind.SERVER);

	private final Kind kind;
	private final String id;
	private final String where;
	private int slot;

	static {
		int[] next = new int[Kind.values().length];
		for (DryRunPoint p : values()) p.slot = next[p.kind.ordinal()]++;
	}

	DryRunPoint(Kind kind, String id, String where) {
		this.kind = kind;
		this.id = id;
		this.where = where;
	}

	private static int count(Kind k) {
		int n = 0;
		for (DryRunPoint p : values()) if (p.kind == k) n++;
		return n;
	}

	public Kind kind() {
		return kind;
	}

	public String id() {
		return id;
	}

	/** Где стоит точка (класс и метод) — для сводки. */
	public String where() {
		return where;
	}

	/** Номер среди точек своего вида: индекс в массиве фаз мира или сервера. */
	public int slot() {
		return slot;
	}

	/** Точка вида {@code kind} с номером {@code slot}. */
	public static DryRunPoint of(Kind kind, int slot) {
		for (DryRunPoint p : values()) if (p.kind == kind && p.slot == slot) return p;
		throw new IllegalArgumentException(kind + " " + slot);
	}
}
