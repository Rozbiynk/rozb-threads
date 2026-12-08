package pw.rozb.mc.threads.ledger;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.resources.Identifier;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import pw.rozb.mc.threads.RozbThreads;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Точечная оптимизация мода {@code ledger} ({@code stages.cheap.ledgerFastLog}, по умолчанию {@code true}):
 * <ol>
 *     <li>Кэш {@code BlockState → CompoundTag} для {@code NbtUtils.blockStateToProperties}: дефолтные состояния
 *     (включая воздух) сразу возвращают {@code null} до вызова {@code NbtUtils.writeBlockState}, а недефолтные
 *     кэшируются в памяти.</li>
 *     <li>Кэшированный {@code O(1)} {@link Blacklist} и ранняя отсечка в слушателях Ledger ДО {@code ActionFactory} —
 *     запрещённые в {@code ledger.toml} события не тратят главный поток на сериализацию NBT сущностей, сундуков и
 *     шалкеров.</li>
 *     <li>Тюнинг {@code SQLiteDataSource} в {@code DatabaseManager.getDefaultDatasource}: {@code synchronous=NORMAL},
 *     {@code cache_size=-32768} (32 МиБ), {@code temp_store=MEMORY}, {@code busy_timeout=5000}.</li>
 * </ol>
 *
 * <p>Compile-time зависимости от {@code ledger}, {@code konf} и {@code sqlite-jdbc} нет.
 */
public final class LedgerOptim {
	private LedgerOptim() {
	}

	/** Состояние оптимизации для сводки. */
	public enum Mark {
		OFF,
		ABSENT,
		PENDING,
		APPLIED,
		NOT_APPLIED;

		public String id() {
			return name().toLowerCase(Locale.ROOT);
		}

		public String ru() {
			return switch (this) {
				case OFF -> "выключен";
				case ABSENT -> "Ledger не найден, правки нет";
				case PENDING -> "миксины ещё не проверены";
				case APPLIED -> "миксины применились";
				case NOT_APPLIED -> "миксины не применились";
			};
		}
	}

	/** Неизменяемый снимок счётчиков оптимизации Ledger с запуска. */
	public record Snapshot(Mark mark, long blockStateDefaults, long blockStateHits, long blockStateMisses,
			long earlyBlacklistSkips, long queueBlacklistChecks, boolean sqliteTuned) {
		public static final Snapshot NONE = new Snapshot(Mark.OFF, 0, 0, 0, 0, 0, false);
	}

	/** Неизменяемый снимок чёрных списков {@code ledger.toml}. */
	public record Blacklist(boolean empty, Set<String> types, Set<Identifier> objects, Set<String> sources,
			Set<String> playerSources, Set<Identifier> worlds) {
		public static final Blacklist EMPTY = new Blacklist(true, Set.of(), Set.of(), Set.of(), Set.of(), Set.of());

		public static Blacklist of(List<String> types, List<Identifier> objects, List<String> sources,
				List<Identifier> worlds) {
			boolean isEmpty = (types == null || types.isEmpty())
				&& (objects == null || objects.isEmpty())
				&& (sources == null || sources.isEmpty())
				&& (worlds == null || worlds.isEmpty());
			if (isEmpty) return EMPTY;
			Set<String> tSet = types == null || types.isEmpty() ? Set.of() : Set.copyOf(types);
			Set<Identifier> oSet = objects == null || objects.isEmpty() ? Set.of() : Set.copyOf(objects);
			Set<Identifier> wSet = worlds == null || worlds.isEmpty() ? Set.of() : Set.copyOf(worlds);
			Set<String> sSet = sources == null || sources.isEmpty() ? Set.of() : Set.copyOf(sources);
			Set<String> pSet = Set.of();
			if (sources != null && !sources.isEmpty()) {
				Set<String> players = null;
				for (String s : sources) {
					if (s != null && s.length() > 1 && s.charAt(0) == '@') {
						if (players == null) players = new HashSet<>();
						players.add(s.substring(1));
					}
				}
				if (players != null) pSet = Set.copyOf(players);
			}
			return new Blacklist(false, tSet, oSet, sSet, pSet, wSet);
		}
	}

	interface ConfigSource {
		Blacklist read() throws Throwable;
	}

	interface ActionReader {
		String identifier(Object action) throws Throwable;
		Identifier world(Object action) throws Throwable;
		Identifier objectId(Object action) throws Throwable;
		Identifier oldObjectId(Object action) throws Throwable;
		String sourceName(Object action) throws Throwable;
		String playerName(Object action) throws Throwable;
	}

	private static final long BLACKLIST_TTL_NANOS = 2_000_000_000L;
	private static final int STATE_CACHE_LIMIT = 65_536;
	//#if MC>=26.3
	private static final String PROPERTIES_KEY = "properties";
	//#else
	//$ private static final String PROPERTIES_KEY = "Properties";
	//#endif
	private static final CompoundTag EMPTY_TAG = new CompoundTag();
	private static final Identifier AIR_ID = Identifier.withDefaultNamespace("air");

	private static final ConcurrentHashMap<BlockState, CompoundTag> STATE_CACHE = new ConcurrentHashMap<>();
	private static final Object BLACKLIST_LOCK = new Object();

	private static volatile boolean configuredOn;
	private static volatile Mark mark = Mark.ABSENT;
	private static volatile ConfigSource configSource;
	private static volatile ActionReader actionReader;
	private static volatile Blacklist cachedBlacklist;
	private static volatile long blacklistExpiresAtNanos;
	private static volatile boolean configReadWarned;
	private static volatile boolean sqliteTuned;

	private static final AtomicLong BLOCK_STATE_DEFAULTS = new AtomicLong();
	private static final AtomicLong BLOCK_STATE_HITS = new AtomicLong();
	private static final AtomicLong BLOCK_STATE_MISSES = new AtomicLong();
	private static final AtomicLong EARLY_BLACKLIST_SKIPS = new AtomicLong();
	private static final AtomicLong QUEUE_BLACKLIST_CHECKS = new AtomicLong();

	public static void configure(boolean enabled, boolean modLoaded) {
		configuredOn = enabled;
		if (!modLoaded) {
			mark = Mark.ABSENT;
		} else if (!enabled) {
			mark = Mark.OFF;
		} else if (mark == Mark.OFF || mark == Mark.ABSENT) {
			mark = Mark.PENDING;
		}
	}

	public static void mixinApplied(boolean ok) {
		mark = ok ? Mark.APPLIED : Mark.NOT_APPLIED;
	}

	public static Mark mark() {
		return mark;
	}

	public static boolean active() {
		return configuredOn && mark == Mark.APPLIED;
	}

	public static boolean initRuntime() {
		if (!configuredOn || mark != Mark.APPLIED) return false;
		if (configSource != null && actionReader != null) return true;
		try {
			configSource = RuntimeBridge.resolveConfigSource();
			actionReader = RuntimeBridge.resolveActionReader();
			cachedBlacklist = null;
			blacklistExpiresAtNanos = 0L;
			return true;
		} catch (Throwable t) {
			RozbThreads.LOG.warn("Кэш Ledger: не удалось привязаться к классам конфига/действий Ledger ({}); "
				+ "работает только кэш BlockState", t.toString());
			configSource = null;
			actionReader = null;
			return false;
		}
	}

	public static Snapshot snapshot() {
		return new Snapshot(mark, BLOCK_STATE_DEFAULTS.get(), BLOCK_STATE_HITS.get(), BLOCK_STATE_MISSES.get(),
			EARLY_BLACKLIST_SKIPS.get(), QUEUE_BLACKLIST_CHECKS.get(), sqliteTuned);
	}

	/** Быстрая замена {@code NbtUtils.blockStateToProperties(BlockState)}. */
	public static CompoundTag blockStateProperties(BlockState state) {
		if (state == null || state == state.getBlock().defaultBlockState()) {
			BLOCK_STATE_DEFAULTS.incrementAndGet();
			return null;
		}
		CompoundTag cached = STATE_CACHE.get(state);
		if (cached != null) {
			BLOCK_STATE_HITS.incrementAndGet();
			return cached == EMPTY_TAG ? null : cached.copy();
		}
		BLOCK_STATE_MISSES.incrementAndGet();
		CompoundTag props = NbtUtils.writeBlockState(state).getCompound(PROPERTIES_KEY).orElse(null);
		CompoundTag stored = props == null ? EMPTY_TAG : props;
		if (STATE_CACHE.size() < STATE_CACHE_LIMIT) {
			STATE_CACHE.putIfAbsent(state, stored);
		}
		return props == null ? null : props.copy();
	}

	/** Вызов из {@code ActionQueueService.addToQueue}: {@code null} означает «отдать оригиналу». */
	public static Boolean checkActionBlacklisted(Object action) {
		if (!active() || action == null) return null;
		Blacklist bl = currentBlacklist();
		ActionReader reader = actionReader;
		if (bl == null || reader == null) return null;
		QUEUE_BLACKLIST_CHECKS.incrementAndGet();
		if (bl.empty()) return Boolean.FALSE;
		try {
			return isBlacklisted(bl, reader.identifier(action), reader.world(action), reader.objectId(action),
				reader.oldObjectId(action), reader.sourceName(action), reader.playerName(action));
		} catch (Throwable t) {
			return null;
		}
	}

	public static boolean skipBlockPlace(Level world, BlockState state, String source, Player player) {
		return skipBlock("block-place", world, state, Blocks.AIR.defaultBlockState(), source, player);
	}

	public static boolean skipBlockBreak(Level world, BlockState state, String source, Player player) {
		return skipBlock("block-break", world, Blocks.AIR.defaultBlockState(), state, source, player);
	}

	public static boolean skipBlockChange(Level world, BlockState oldState, BlockState newState, String source,
			Player player) {
		return skipBlock("block-change", world, newState, oldState, source, player);
	}

	public static boolean skipBlock(String type, Level world, BlockState objState, BlockState oldState, String source,
			Player player) {
		if (!active()) return false;
		Blacklist bl = currentBlacklist();
		if (bl == null || bl.empty()) return false;
		Identifier worldId = bl.worlds().isEmpty() || world == null ? null : world.dimension().identifier();
		Identifier obj = bl.objects().isEmpty() ? null
			: BuiltInRegistries.BLOCK.getKey(objState == null ? Blocks.AIR : objState.getBlock());
		Identifier oldObj = bl.objects().isEmpty() ? null
			: BuiltInRegistries.BLOCK.getKey(oldState == null ? Blocks.AIR : oldState.getBlock());
		String playerName = bl.playerSources().isEmpty() || player == null ? null : player.getScoreboardName();
		if (isBlacklisted(bl, type, worldId, obj, oldObj, source, playerName)) {
			EARLY_BLACKLIST_SKIPS.incrementAndGet();
			return true;
		}
		return false;
	}

	public static boolean skipEntityKill(Level world, Entity entity, DamageSource cause) {
		if (!active() || entity == null || cause == null) return false;
		Blacklist bl = currentBlacklist();
		if (bl == null || bl.empty()) return false;
		String source = null;
		String playerName = null;
		if (!bl.sources().isEmpty() || !bl.playerSources().isEmpty()) {
			Entity killer = cause.getEntity();
			if (killer instanceof Player p) {
				source = "player";
				playerName = p.getScoreboardName();
			} else if (killer != null) {
				source = BuiltInRegistries.ENTITY_TYPE.getKey(killer.getType()).getPath();
			} else {
				source = cause.getMsgId();
			}
		}
		Identifier worldId = bl.worlds().isEmpty() || world == null ? null : world.dimension().identifier();
		Identifier obj = bl.objects().isEmpty() ? null : BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
		Identifier oldObj = bl.objects().isEmpty() ? null : AIR_ID;
		if (isBlacklisted(bl, "entity-kill", worldId, obj, oldObj, source, playerName)) {
			EARLY_BLACKLIST_SKIPS.incrementAndGet();
			return true;
		}
		return false;
	}

	public static boolean skipEntityKill(Level world, Entity entity, String source) {
		if (!active() || entity == null) return false;
		Blacklist bl = currentBlacklist();
		if (bl == null || bl.empty()) return false;
		Identifier worldId = bl.worlds().isEmpty() || world == null ? null : world.dimension().identifier();
		Identifier obj = bl.objects().isEmpty() ? null : BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
		Identifier oldObj = bl.objects().isEmpty() ? null : AIR_ID;
		if (isBlacklisted(bl, "entity-kill", worldId, obj, oldObj, source, null)) {
			EARLY_BLACKLIST_SKIPS.incrementAndGet();
			return true;
		}
		return false;
	}

	public static boolean skipEntity(String type, Level world, Entity entity, String source, Entity actor) {
		if (!active() || entity == null) return false;
		Blacklist bl = currentBlacklist();
		if (bl == null || bl.empty()) return false;
		Identifier worldId = bl.worlds().isEmpty() || world == null ? null : world.dimension().identifier();
		Identifier obj = bl.objects().isEmpty() ? null : BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
		String playerName = bl.playerSources().isEmpty() || !(actor instanceof Player p) ? null : p.getScoreboardName();
		if (isBlacklisted(bl, type, worldId, obj, obj, source, playerName)) {
			EARLY_BLACKLIST_SKIPS.incrementAndGet();
			return true;
		}
		return false;
	}

	public static boolean skipItemContainer(String type, Level world, ItemStack stack, String source,
			LivingEntity entity) {
		if (!active() || stack == null) return false;
		Blacklist bl = currentBlacklist();
		if (bl == null || bl.empty()) return false;
		String resolvedSource = source;
		String playerName = null;
		if (entity != null && (!bl.sources().isEmpty() || !bl.playerSources().isEmpty())) {
			if (entity instanceof Player p) {
				resolvedSource = "player";
				playerName = p.getScoreboardName();
			} else if (isCopperGolem(entity)) {
				resolvedSource = "copper_golem";
			} else {
				resolvedSource = "unknown";
			}
		}
		Identifier worldId = bl.worlds().isEmpty() || world == null ? null : world.dimension().identifier();
		Identifier obj = bl.objects().isEmpty() ? null : BuiltInRegistries.ITEM.getKey(stack.getItem());
		Identifier oldObj = bl.objects().isEmpty() ? null : AIR_ID;
		if (isBlacklisted(bl, type, worldId, obj, oldObj, resolvedSource, playerName)) {
			EARLY_BLACKLIST_SKIPS.incrementAndGet();
			return true;
		}
		return false;
	}

	public static boolean skipItemDrop(Level world, ItemStack stack, LivingEntity entity) {
		if (!active() || stack == null) return false;
		Blacklist bl = currentBlacklist();
		if (bl == null || bl.empty()) return false;
		String source = "player";
		String playerName = null;
		if (entity != null && (!bl.sources().isEmpty() || !bl.playerSources().isEmpty())) {
			if (entity instanceof Player p) {
				playerName = p.getScoreboardName();
			} else if (isCopperGolem(entity)) {
				source = "copper_golem";
			}
		}
		Identifier worldId = bl.worlds().isEmpty() || world == null ? null : world.dimension().identifier();
		Identifier obj = bl.objects().isEmpty() ? null : BuiltInRegistries.ITEM.getKey(stack.getItem());
		Identifier oldObj = bl.objects().isEmpty() ? null : AIR_ID;
		if (isBlacklisted(bl, "item-drop", worldId, obj, oldObj, source, playerName)) {
			EARLY_BLACKLIST_SKIPS.incrementAndGet();
			return true;
		}
		return false;
	}

	private static boolean isCopperGolem(LivingEntity entity) {
		return "copper_golem".equals(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).getPath());
	}

	static boolean isBlacklisted(Blacklist bl, String type, Identifier world, Identifier obj, Identifier oldObj,
			String source, String playerName) {
		if (bl == null || bl.empty()) return false;
		if (type != null && bl.types().contains(type)) return true;
		if (obj != null && bl.objects().contains(obj)) return true;
		if (oldObj != null && bl.objects().contains(oldObj)) return true;
		if (source != null && bl.sources().contains(source)) return true;
		if (playerName != null && bl.playerSources().contains(playerName)) return true;
		if (world != null && bl.worlds().contains(world)) return true;
		return false;
	}

	/** Добавить безопасные для WAL настройки SQLite на источник данных Ledger. */
	public static void tuneSqliteDataSource(Object ds) {
		if (!configuredOn || ds == null) return;
		if (!"org.sqlite.SQLiteDataSource".equals(ds.getClass().getName())) return;
		if (tuneSqliteReflective(ds)) {
			sqliteTuned = true;
			RozbThreads.LOG.info("Кэш Ledger: для SQLite включены synchronous=NORMAL, cache_size=32 MiB, "
				+ "temp_store=MEMORY, busy_timeout=5000");
		}
	}

	static boolean tuneSqliteReflective(Object ds) {
		try {
			Class<?> cls = ds.getClass();
			cls.getMethod("setSynchronous", String.class).invoke(ds, "NORMAL");
			cls.getMethod("setCacheSize", int.class).invoke(ds, -32768);
			cls.getMethod("setTempStore", String.class).invoke(ds, "MEMORY");
			cls.getMethod("setBusyTimeout", int.class).invoke(ds, 5000);
			return true;
		} catch (Throwable t) {
			RozbThreads.LOG.warn("Кэш Ledger: не удалось применить PRAGMA для SQLite ({}); используются настройки по умолчанию",
				t.toString());
			return false;
		}
	}

	private static Blacklist currentBlacklist() {
		long now = System.nanoTime();
		Blacklist b = cachedBlacklist;
		if (b != null && now - blacklistExpiresAtNanos < 0L) return b;
		ConfigSource src = configSource;
		if (src == null) return null;
		synchronized (BLACKLIST_LOCK) {
			b = cachedBlacklist;
			now = System.nanoTime();
			if (b != null && now - blacklistExpiresAtNanos < 0L) return b;
			try {
				b = src.read();
				cachedBlacklist = b;
				blacklistExpiresAtNanos = now + BLACKLIST_TTL_NANOS;
				return b;
			} catch (Throwable t) {
				if (!configReadWarned) {
					configReadWarned = true;
					RozbThreads.LOG.warn("Кэш Ledger: не удалось прочитать чёрные списки ({}); проверка передаётся оригиналу",
						t.toString());
				}
				return null;
			}
		}
	}

	static void configureForTest(ConfigSource testConfigSource, ActionReader testActionReader, boolean enabled) {
		resetForTest();
		configSource = testConfigSource;
		actionReader = testActionReader;
		configuredOn = enabled;
		mark = enabled ? Mark.APPLIED : Mark.OFF;
	}

	static void resetForTest() {
		STATE_CACHE.clear();
		configuredOn = false;
		mark = Mark.ABSENT;
		configSource = null;
		actionReader = null;
		cachedBlacklist = null;
		blacklistExpiresAtNanos = 0L;
		configReadWarned = false;
		sqliteTuned = false;
		BLOCK_STATE_DEFAULTS.set(0);
		BLOCK_STATE_HITS.set(0);
		BLOCK_STATE_MISSES.set(0);
		EARLY_BLACKLIST_SKIPS.set(0);
		QUEUE_BLACKLIST_CHECKS.set(0);
	}

	private static final class RuntimeBridge {
		@SuppressWarnings("unchecked")
		static ConfigSource resolveConfigSource() throws Throwable {
			Class<?> cfgKt = Class.forName("com.github.quiltservertools.ledger.config.LedgerConfigKt");
			Object cfg = cfgKt.getMethod("getConfig").invoke(null);
			if (cfg == null) throw new IllegalStateException("LedgerConfigKt.getConfig() is null");

			Class<?> specCls = Class.forName("com.github.quiltservertools.ledger.config.ActionsSpec");
			Object spec = specCls.getField("INSTANCE").get(null);
			Object typeItem = specCls.getMethod("getTypeBlacklist").invoke(spec);
			Object objItem = specCls.getMethod("getObjectBlacklist").invoke(spec);
			Object srcItem = specCls.getMethod("getSourceBlacklist").invoke(spec);
			Object worldItem = specCls.getMethod("getWorldBlacklist").invoke(spec);

			Class<?> itemCls = Class.forName("com.uchuhimo.konf.Item");
			Method getMethod = cfg.getClass().getMethod("get", itemCls);
			MethodHandle getter = MethodHandles.publicLookup().unreflect(getMethod);

			return () -> {
				List<String> types = (List<String>) getter.invoke(cfg, typeItem);
				List<Identifier> objects = (List<Identifier>) getter.invoke(cfg, objItem);
				List<String> sources = (List<String>) getter.invoke(cfg, srcItem);
				List<Identifier> worlds = (List<Identifier>) getter.invoke(cfg, worldItem);
				return Blacklist.of(types, objects, sources, worlds);
			};
		}

		static ActionReader resolveActionReader() throws Throwable {
			Class<?> actionCls = Class.forName("com.github.quiltservertools.ledger.actions.ActionType");
			MethodHandles.Lookup lookup = MethodHandles.publicLookup();
			MethodHandle getId = lookup.unreflect(actionCls.getMethod("getIdentifier"));
			MethodHandle getWorld = lookup.unreflect(actionCls.getMethod("getWorld"));
			MethodHandle getObj = lookup.unreflect(actionCls.getMethod("getObjectIdentifier"));
			MethodHandle getOldObj = lookup.unreflect(actionCls.getMethod("getOldObjectIdentifier"));
			MethodHandle getSource = lookup.unreflect(actionCls.getMethod("getSourceName"));
			MethodHandle getProfile = lookup.unreflect(actionCls.getMethod("getSourceProfile"));

			return new ActionReader() {
				@Override
				public String identifier(Object action) throws Throwable {
					return (String) getId.invoke(action);
				}

				@Override
				public Identifier world(Object action) throws Throwable {
					return (Identifier) getWorld.invoke(action);
				}

				@Override
				public Identifier objectId(Object action) throws Throwable {
					return (Identifier) getObj.invoke(action);
				}

				@Override
				public Identifier oldObjectId(Object action) throws Throwable {
					return (Identifier) getOldObj.invoke(action);
				}

				@Override
				public String sourceName(Object action) throws Throwable {
					return (String) getSource.invoke(action);
				}

				@Override
				public String playerName(Object action) throws Throwable {
					Object profile = getProfile.invoke(action);
					return profile instanceof NameAndId n ? n.name() : null;
				}
			};
		}
	}
}
