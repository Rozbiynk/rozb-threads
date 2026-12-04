package pw.rozb.mc.threads;

import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import net.fabricmc.loader.api.FabricLoader;
import pw.rozb.mc.threads.dryrun.DryRun;
import pw.rozb.mc.threads.dryrun.DryRunGate;
import pw.rozb.mc.threads.dryrun.DryRunPoint;
import pw.rozb.mc.threads.tracker.TrackerGate;
import pw.rozb.mc.threads.area.AreaGate;
import pw.rozb.mc.threads.vmpfix.VmpFixes;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Ранняя проверка миксинов rozb-threads. {@code @WrapOperation} MixinExtras применяется поздно — уже после
 * {@link #postApply}, поэтому здесь видно только, на месте ли точка внедрения: нет в {@code tickChunks} вызова
 * {@code NaturalSpawner.createState} — миксин заведомо не применится, отметка «не применился» сразу. Иначе отметку
 * «применился» ставит первый вызов обработчика ({@link CreateStateStats#seen}), а если его нет за первые тики
 * сервера — {@code RozbThreads}. Классов Minecraft не трогает.
 *
 * <p>Кэш прав Axiom ({@code AxiomServerMixin}) — обычный {@code @Inject}, он уже вставлен к {@link #postApply}: есть в
 * {@code calculatePermissions} вызов нашего обработчика — «применился», нет — «не применился». Нет мода Axiom —
 * {@code postApply} не зовётся вовсе, отметку «Axiom не найден» ставит {@code RozbThreads}.
 *
 * <p>Режим «только статистика» ({@code "statsOnly": true}, {@link #blockedByStatsOnly}): не ставится ни один миксин
 * мода — ни этапов, ни сухого прогона, ни опытов стенда, ни замеров. Решение — по тому же конфигу, что у мода
 * ({@code TrackerGate.load}: тот же {@link ThreadsConfig#parse}, файл создаётся в {@link #onLoad} до первого решения).
 */
public final class ThreadsMixinPlugin implements IMixinConfigPlugin {
	/** Свой логгер: класс мода с командами здесь не трогаем. */
	private static final Logger LOG = LoggerFactory.getLogger("rozb-threads");
	static final String CHUNK_CACHE_MIXIN = "pw.rozb.mc.threads.mixin.ServerChunkCacheMixin";
	static final String TICK_CHUNKS = "tickChunks";
	static final String TICK_CHUNKS_DESC = McTargets.TICK_CHUNKS_DESC;
	static final String NATURAL_SPAWNER = "net/minecraft/world/level/NaturalSpawner";
	static final String CREATE_STATE = "createState";
	/** Полная цель вызова {@code createState} — та же, что у {@code ServerChunkCacheMixin} (между версиями разная). */
	static final String CREATE_STATE_CALL = McTargets.CREATE_STATE;
	static final String AXIOM_MIXIN = "pw.rozb.mc.threads.mixin.AxiomServerMixin";
	static final String AXIOM_CALC = "calculatePermissions";
	static final String AXIOM_CALC_DESC =
		"(Lnet/minecraft/server/level/ServerPlayer;)Lcom/moulberry/axiom/restrictions/AxiomPermissionSet;";
	static final String TRACKER_MIXIN = "pw.rozb.mc.threads.mixin.tracker.TrackerNearbyMixin";
	static final String TRACKER_TICK = "tick";
	static final String TRACKER_TICK_DESC = "(Lnet/minecraft/server/level/ChunkMap$DistanceManager;)V";
	static final String FLUSH_MIXIN = "pw.rozb.mc.threads.mixin.tracker.TrackerFlushMixin";
	static final String SEND = "send";
	static final String SEND_DESC = "(Lnet/minecraft/network/protocol/Packet;Lio/netty/channel/ChannelFutureListener;)V";
	static final String IS_SAME_THREAD = "Lnet/minecraft/server/MinecraftServer;isSameThread()Z";
	static final String PAIRING_MIXIN = "pw.rozb.mc.threads.mixin.tracker.TrackerPairingMixin";
	static final String ADD_PAIRING = "addPairing";
	static final String REMOVE_PAIRING = "removePairing";
	static final String PAIRING_DESC = "(Lnet/minecraft/server/level/ServerPlayer;)V";
	static final String GHOST_MIXIN = "pw.rozb.mc.threads.mixin.vmpfix.VmpGhostViewersMixin";
	static final String REMOVE_ENTITY = "removeEntity";
	static final String REMOVE_ENTITY_DESC = "(Lnet/minecraft/world/entity/Entity;)V";
	static final String GHOST_HANDLER = "rozbThreads$dropGhostViewers";
	static final String FAR_SYNC_MIXIN = "pw.rozb.mc.threads.mixin.vmpfix.VmpFarSyncMixin";
	static final String IN_TICKING_RANGE = "Lnet/minecraft/server/level/ChunkMap$DistanceManager;inEntityTickingRange(J)Z";
	static final String HANDLE_TRACKER = "handleTracker";
	static final String HANDLE_TRACKER_DESC = "(Lnet/minecraft/server/level/ServerPlayer;ZLnet/minecraft/server/level/ChunkMap$TrackedEntity;)V";
	static final String TICK_STAGING = "tickStaging";
	static final String SET_TRACKED_SECTION =
		"Lcom/ishland/vmp/mixins/access/IThreadedAnvilChunkStorageEntityTracker;setTrackedSection(Lnet/minecraft/core/SectionPos;)V";
	static final String SPAWN_MIXIN = "pw.rozb.mc.threads.mixin.area.AreaSpawnMixin";
	static final String SPAWN_POSITION = "spawnCategoryForPosition";
	static final String SPAWN_POSITION_DESC = "(Lnet/minecraft/world/entity/MobCategory;Lnet/minecraft/server/level/ServerLevel;"
		+ "Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/NaturalSpawner$SpawnPredicate;"
		+ "Lnet/minecraft/world/level/NaturalSpawner$AfterSpawnCallback;)V";
	static final String RANDOM_MOB_AT = "getRandomSpawnMobAt";
	static final String RANDOM_MOB_AT_DESC = "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/StructureManager;"
		+ "Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/world/entity/MobCategory;Lnet/minecraft/util/RandomSource;"
		+ "Lnet/minecraft/core/BlockPos;)Ljava/util/Optional;";
	static final String CAN_SPAWN_MOB_AT = "canSpawnMobAt";
	static final String CAN_SPAWN_MOB_AT_DESC = "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/StructureManager;"
		+ "Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/world/entity/MobCategory;"
		+ "Lnet/minecraft/world/level/biome/MobSpawnSettings$SpawnerData;Lnet/minecraft/core/BlockPos;)Z";
	static final String GET_NEAREST_PLAYER = "Lnet/minecraft/server/level/ServerLevel;getNearestPlayer(DDDDZ)"
		+ "Lnet/minecraft/world/entity/player/Player;";
	static final String MOB_CAP_MIXIN = "pw.rozb.mc.threads.mixin.area.AreaCarpetMobCapMixin";
	static final String MOB_COUNTS_CAN_SPAWN = "canSpawn";
	static final String MOB_COUNTS_CAN_SPAWN_DESC = "(Lnet/minecraft/world/entity/MobCategory;)Z";
	static final String MAX_INSTANCES = "Lnet/minecraft/world/entity/MobCategory;getMaxInstancesPerChunk()I";
	/** Часть имени обработчика начала проверки: Mixin переименовывает его в цели, но исходное имя оставляет в конце. */
	static final String AXIOM_HANDLER = "rozbThreads$axiomPermHead";

	static final String LEVEL_TICKS_TICK = "Lnet/minecraft/world/ticks/LevelTicks;tick(JILjava/util/function/BiConsumer;)V";

	/**
	 * Цели точек сухого прогона: миксин → (точка, метод, дескриптор[, полная цель вызова внутри — как в
	 * {@code @At}]).
	 * {@code @WrapMethod}/{@code @WrapOperation} применяются позже {@link #postApply}, поэтому здесь видно только, есть
	 * ли метод (и вызов внутри — его мог забрать чужой {@code @Redirect}); нет — точка «не применилась» в сводке.
	 * Применилась ли на деле, видно по числу её вызовов за прогон.
	 */
	static final Map<String, List<String[]>> DRY_RUN = Map.of(
		"pw.rozb.mc.threads.mixin.DryRunServerLevelMixin", List.of(
			new String[]{"ENTITY", "tickNonPassenger", "(Lnet/minecraft/world/entity/Entity;)V"},
			new String[]{"CHUNK", "tickChunk", "(Lnet/minecraft/world/level/chunk/LevelChunk;I)V"},
			new String[]{"BLOCK_TICK", "tickBlock", "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;)V",
				"Lnet/minecraft/world/level/block/state/BlockState;tick(Lnet/minecraft/server/level/ServerLevel;"
					+ "Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)V"},
			new String[]{"FLUID_TICK", "tickFluid", "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/material/Fluid;)V",
				"Lnet/minecraft/world/level/material/FluidState;tick(Lnet/minecraft/server/level/ServerLevel;"
					+ "Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)V"},
			new String[]{"BLOCK_EVENT", "doBlockEvent", "(Lnet/minecraft/world/level/BlockEventData;)Z"},
			new String[]{"WORLD_TICK", "tick", "(Ljava/util/function/BooleanSupplier;)V"},
			new String[]{"BLOCK_TICKS", "tick", "(Ljava/util/function/BooleanSupplier;)V", LEVEL_TICKS_TICK},
			new String[]{"FLUID_TICKS", "tick", "(Ljava/util/function/BooleanSupplier;)V", LEVEL_TICKS_TICK},
			new String[]{"BLOCK_EVENTS", "runBlockEvents", "()V"}),
		"pw.rozb.mc.threads.mixin.DryRunLevelMixin", List.<String[]>of(
			new String[]{"BLOCK_ENTITIES", "tickBlockEntities", "()V"}),
		"pw.rozb.mc.threads.mixin.DryRunBlockEntityMixin", List.<String[]>of(
			new String[]{"BLOCK_ENTITY", "tick", "()V"}),
		"pw.rozb.mc.threads.mixin.DryRunServerChunkCacheMixin", List.of(
			new String[]{"SPAWN", "tickSpawningChunk", McTargets.TICK_SPAWNING_CHUNK_DESC},
			new String[]{"TICK_CHUNKS", "tickChunks", McTargets.TICK_CHUNKS_DESC},
			new String[]{"CHUNK_SOURCE", "tick", "(Ljava/util/function/BooleanSupplier;Z)V"}),
		"pw.rozb.mc.threads.mixin.DryRunChunkMapMixin", List.<String[]>of(
			new String[]{"TRACKER", "tick", "()V"}),
		"pw.rozb.mc.threads.mixin.DryRunMinecraftServerMixin", List.of(
			new String[]{"SERVER_TICK", "tickServer", "(Ljava/util/function/BooleanSupplier;)V"},
			new String[]{"CONNECTION", "tickChildren", "(Ljava/util/function/BooleanSupplier;)V",
				"Lnet/minecraft/server/MinecraftServer;tickConnection()V"},
			new String[]{"SEND_CHUNKS", "tickChildren", "(Ljava/util/function/BooleanSupplier;)V",
				"Lnet/minecraft/server/network/PlayerChunkSender;sendNextChunks(Lnet/minecraft/server/level/ServerPlayer;)V"}));

	/** Есть ли в классе метод {@code name}/{@code desc}. */
	static boolean has(ClassNode cls, String name, String desc) {
		for (MethodNode m : cls.methods) if (m.name.equals(name) && m.desc.equals(desc)) return true;
		return false;
	}

	private static void checkDryRun(ClassNode target, List<String[]> points) {
		for (String[] p : points) {
			boolean ok = p.length == 3 ? has(target, p[1], p[2]) : calls(target, p[1], p[2], p[3]);
			if (ok) continue;
			DryRunPoint point = DryRunPoint.valueOf(p[0]);
			DryRun.notApplied(point);
			LOG.warn("Сухой прогон: точка {} не применится — в {} нет {} (метод переписан другим модом?); её работа не "
				+ "попадёт в замер", point.id(), target.name.replace('/', '.'), p.length == 3 ? p[1] + p[2] : "вызова " + p[3]);
		}
	}

	static final String LEDGER_GOLEM_MIXIN = "pw.rozb.mc.threads.mixin.area.AreaLedgerGolemMixin";
	/** Операции {@code WeakHashMap}, которые Ledger делает с картой целей голема, и их дескрипторы. */
	static final Map<String, String> LEDGER_MAP_OPS = Map.of(
		"put(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", "put",
		"remove(Ljava/lang/Object;)Ljava/lang/Object;", "remove",
		"get(Ljava/lang/Object;)Ljava/lang/Object;", "get",
		"getOrDefault(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", "getOrDefault",
		"containsKey(Ljava/lang/Object;)Z", "containsKey");

	/**
	 * Итог замены: {@code replaced} — заменено вызовов; {@code missed} — оставшиеся в тех же методах вызовы
	 * {@code WeakHashMap} и {@code Map}, которые не заменяются (другие методы карты, вызов через интерфейс), в виде
	 * «метод: Класс.вызов».
	 */
	record LedgerRewrite(int replaced, List<String> missed) {
	}

	/**
	 * Карта целей медного голема у Ledger ({@link pw.rozb.mc.threads.area.LedgerGolemMap}): в методах, которые читают
	 * статическое поле {@code WeakHashMap} с {@code entityTargetMap} в имени (влитые обработчики Ledger), вызовы
	 * {@code WeakHashMap.put/remove/get/getOrDefault/containsKey} заменяются статическими вызовами с тем же стеком —
	 * карта первым аргументом. Остальные вызовы {@code WeakHashMap} и {@code java/util/Map} в этих методах (новая версия
	 * Ledger могла начать звать {@code computeIfAbsent} или работать через {@code Map}) не заменяются, а попадают в
	 * {@code missed}: грубо — по владельцу вызова, без разбора, к какой карте он относится.
	 */
	static LedgerRewrite rewriteLedgerGolemMap(ClassNode cls) {
		int n = 0;
		List<String> missed = new java.util.ArrayList<>();
		for (MethodNode m : cls.methods) {
			boolean reads = false;
			for (AbstractInsnNode i : m.instructions) {
				if (i instanceof org.objectweb.asm.tree.FieldInsnNode f && f.getOpcode() == org.objectweb.asm.Opcodes.GETSTATIC
					&& f.desc.equals("Ljava/util/WeakHashMap;") && f.name.contains("entityTargetMap")) {
					reads = true;
					break;
				}
			}
			if (!reads) continue;
			for (AbstractInsnNode i : m.instructions) {
				if (!(i instanceof MethodInsnNode c)
					|| !c.owner.equals("java/util/WeakHashMap") && !c.owner.equals("java/util/Map")) continue;
				String op = c.getOpcode() == org.objectweb.asm.Opcodes.INVOKEVIRTUAL && c.owner.equals("java/util/WeakHashMap")
					? LEDGER_MAP_OPS.get(c.name + c.desc) : null;
				if (op == null) {
					// конструктор карты (инициализатор поля) — не обращение к ней
					if (!c.name.equals("<init>")) missed.add(m.name + ": " + c.owner.substring(c.owner.lastIndexOf('/') + 1) + "." + c.name);
					continue;
				}
				c.setOpcode(org.objectweb.asm.Opcodes.INVOKESTATIC);
				c.owner = "pw/rozb/mc/threads/area/LedgerGolemMap";
				c.name = op;
				c.desc = "(Ljava/util/WeakHashMap;" + c.desc.substring(1);
				c.itf = false;
				n++;
			}
		}
		return new LedgerRewrite(n, missed);
	}

	@Override
	public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
		if (LEDGER_GOLEM_MIXIN.equals(mixinClassName)) {
			LedgerRewrite rw = rewriteLedgerGolemMap(targetClass);
			int n = rw.replaced();
			boolean ledger = FabricLoader.getInstance().isModLoaded("ledger");
			if (n > 0) LOG.info("Медный голем и Ledger: {} обращений к карте целей голема идут под её монитором", n);
			else if (ledger) LOG.warn("Медный голем и Ledger: в TransportItemsBetweenContainers не нашлось обращений Ledger к карте "
				+ "целей (другая версия Ledger?); голема держать на главном потоке (mainThreadEntities)");
			if (!rw.missed().isEmpty()) LOG.warn("Медный голем и Ledger: в методах с картой целей голема {} вызовов карты не "
				+ "заменено и идут без монитора (другая версия Ledger?): {}; если они к карте целей — голема держать на главном "
				+ "потоке (mainThreadEntities)", rw.missed().size(), String.join(", ", rw.missed()));
			return;
		}
		List<String[]> dry = DRY_RUN.get(mixinClassName);
		if (dry != null) {
			checkDryRun(targetClass, dry);
			return;
		}
		if (AXIOM_MIXIN.equals(mixinClassName)) {
			boolean ok = callsContaining(targetClass, AXIOM_CALC, AXIOM_CALC_DESC, targetClass.name, AXIOM_HANDLER);
			ThreadsState.axiomPerm().mark(ok ? AxiomPermStats.Mark.APPLIED : AxiomPermStats.Mark.NOT_APPLIED);
			if (!ok) LOG.warn("Кэш прав Axiom: миксин не применился — в AxiomServer.calculatePermissions нет вызова "
				+ "обработчика (другая версия Axiom?); кэш выключен, права проверяются как без мода");
			return;
		}
		if (GHOST_MIXIN.equals(mixinClassName)) {
			// @Inject уже вставлен к postApply: есть в removeEntity вызов нашего обработчика — применился
			boolean ok = callsContaining(targetClass, REMOVE_ENTITY, REMOVE_ENTITY_DESC, targetClass.name, GHOST_HANDLER);
			VmpFixes.ghostViewersApplied(ok);
			if (!ok) LOG.warn("Исправление vmpGhostViewers: миксин не применился — в ChunkMap.removeEntity нет вызова "
				+ "обработчика (метод переписан другим модом?); вышедшие игроки остаются в seenBy, как без исправления");
			return;
		}
		if (FAR_SYNC_MIXIN.equals(mixinClassName)) {
			// @WrapOperation встаёт позже postApply: здесь — на месте ли в VMP вызовы, которые он оборачивает
			boolean ok = calls(targetClass, HANDLE_TRACKER, HANDLE_TRACKER_DESC, IN_TICKING_RANGE)
				&& calls(targetClass, TICK_STAGING, "()V", IN_TICKING_RANGE)
				&& calls(targetClass, TICK_STAGING, "()V", SET_TRACKED_SECTION);
			VmpFixes.farSyncApplied(ok);
			if (!ok) LOG.warn("Исправление vmpFarSync: миксин не применится — в NearbyEntityTracking VMP нет вызовов "
				+ "inEntityTickingRange в handleTracker/tickStaging (другая версия VMP?); путь VMP без исправления, фаза "
				+ "трекера — с ним");
			return;
		}
		if (TRACKER_MIXIN.equals(mixinClassName)) {
			// @WrapMethod встаёт позже postApply: здесь видно только, есть ли у VMP сам метод tick(DistanceManager)
			if (!has(targetClass, TRACKER_TICK, TRACKER_TICK_DESC)) {
				TrackerGate.mixinProblem("в NearbyEntityTracking нет tick(DistanceManager)");
				LOG.warn("Фаза трекера: миксин не применится — в NearbyEntityTracking VMP нет метода tick(DistanceManager) "
					+ "(другая версия VMP?); этап 1 не включается");
			}
			return;
		}
		if (FLUSH_MIXIN.equals(mixinClassName)) {
			// @WrapOperation встаёт позже: здесь — есть ли send(Packet, ChannelFutureListener) и вызов isSameThread в нём
			boolean ok = calls(targetClass, SEND, SEND_DESC, IS_SAME_THREAD);
			TrackerGate.flushMixinOk(ok);
			if (!ok) LOG.warn("Фаза трекера: миксин flush не применится — в ServerCommonPacketListenerImpl.send нет вызова "
				+ "isSameThread; режим full не пускается");
			return;
		}
		if (PAIRING_MIXIN.equals(mixinClassName)) {
			boolean ok = has(targetClass, ADD_PAIRING, PAIRING_DESC) && has(targetClass, REMOVE_PAIRING, PAIRING_DESC);
			TrackerGate.pairingMixinOk(ok);
			if (!ok) LOG.warn("Фаза трекера: миксин замка пар не применится — в ServerEntity нет addPairing/removePairing; "
				+ "режим full не пускается");
			return;
		}
		if (SPAWN_MIXIN.equals(mixinClassName)) {
			// @WrapOperation встаёт позже postApply: здесь — на месте ли вызовы, которые он оборачивает, с полным
			// дескриптором (точка с тем же именем, но другой сигнатурой молча не встаёт: так было с mobsAt в 26.3). Всё это
			// ускорения: без них спавн в потоках областей идёт ванильным путём
			if (!calls(targetClass, SPAWN_POSITION, SPAWN_POSITION_DESC, GET_NEAREST_PLAYER)) {
				notApplied(SPAWN_NEAREST, "в NaturalSpawner.spawnCategoryForPosition нет вызова " + GET_NEAREST_PLAYER,
					"ближайший игрок ищется перебором, как без вставки");
			}
			if (!calls(targetClass, RANDOM_MOB_AT, RANDOM_MOB_AT_DESC, McTargets.MOBS_AT)
					|| !calls(targetClass, CAN_SPAWN_MOB_AT, CAN_SPAWN_MOB_AT_DESC, McTargets.MOBS_AT)) {
				notApplied(SPAWN_MOBS_MEMO, "в NaturalSpawner.getRandomSpawnMobAt и canSpawnMobAt нет вызова " + McTargets.MOBS_AT,
					"список мобов точки считается дважды, как без вставки");
			}
			return;
		}
		if (MOB_CAP_MIXIN.equals(mixinClassName)) {
			if (!calls(targetClass, MOB_COUNTS_CAN_SPAWN, MOB_COUNTS_CAN_SPAWN_DESC, MAX_INSTANCES)) {
				notApplied(MOB_CAP, "в LocalMobCapCalculator.MobCounts.canSpawn нет вызова " + MAX_INSTANCES,
					"предел категории считается на каждый вызов, как без вставки");
			}
			return;
		}
		if (!CHUNK_CACHE_MIXIN.equals(mixinClassName)) return;
		if (calls(targetClass, TICK_CHUNKS, TICK_CHUNKS_DESC, CREATE_STATE_CALL)) return;
		ThreadsState.createState().mark(CreateStateStats.Mark.NOT_APPLIED);
		LOG.warn("Кэш createState: миксин не применился — в ServerChunkCache.tickChunks нет вызова "
			+ "NaturalSpawner.createState (метод переписан другим модом?); кэш выключен, спавн ванильный");
	}

	/**
	 * Есть ли в методе {@code method}/{@code desc} цели вызов {@code call} — полная цель в записи {@code @At(INVOKE)}:
	 * {@code Lвладелец;имя(параметры)результат}. Сверяются владелец, имя и дескриптор: {@code @WrapOperation} и
	 * {@code @Redirect} с {@code require = 0} на вызов с другой сигнатурой молча не встают, проверка по одному имени это
	 * пропустила бы.
	 */
	static boolean calls(ClassNode cls, String method, String desc, String call) {
		int semi = call.indexOf(';'), paren = call.indexOf('(');
		if (!call.startsWith("L") || semi < 0 || paren < semi) throw new IllegalArgumentException("цель вызова: " + call);
		String owner = call.substring(1, semi), name = call.substring(semi + 1, paren), callDesc = call.substring(paren);
		for (MethodNode m : cls.methods) {
			if (!m.name.equals(method) || !m.desc.equals(desc)) continue;
			for (AbstractInsnNode insn : m.instructions) {
				if (insn instanceof MethodInsnNode c && c.owner.equals(owner) && c.name.equals(name) && c.desc.equals(callDesc)) return true;
			}
		}
		return false;
	}

	/** Ускорения спавна в потоках областей ({@code AreaSpawnMixin}, {@code AreaCarpetMobCapMixin}) — для отметок. */
	static final String SPAWN_NEAREST = "спавн: ближайший игрок по раскладке (AreaSpawnMixin)";
	static final String SPAWN_MOBS_MEMO = "спавн: список мобов точки из памятки (AreaSpawnMixin)";
	static final String MOB_CAP = "спавн: предел категории из снимка, Carpet (AreaCarpetMobCapMixin)";

	/** Вставка-ускорение не встанет: отметка для {@code /threads} и одна строка в лог. */
	private static void notApplied(String what, String why, String effect) {
		if (MixinMarks.notApplied(what, why)) LOG.warn("Вставка не встала — {}: {} (другая версия игры или метод переписан "
			+ "другим модом?); {}", what, why, effect);
	}

	/** Есть ли в методе {@code method}/{@code desc} цели вызов метода {@code owner}, в имени которого есть {@code part}. */
	static boolean callsContaining(ClassNode cls, String method, String desc, String owner, String part) {
		for (MethodNode m : cls.methods) {
			if (!m.name.equals(method) || !m.desc.equals(desc)) continue;
			for (AbstractInsnNode insn : m.instructions) {
				if (insn instanceof MethodInsnNode call && call.owner.equals(owner) && call.name.contains(part)) return true;
			}
		}
		return false;
	}

	@Override
	public void onLoad(String mixinPackage) {
		// первый запуск: файл с умолчаниями пишется до первого решения о миксинах — загрузчик миксинов и мод читают
		// один и тот же файл. Не создался — оба берут ThreadsConfig.defaults() (TrackerGate, VmpFixes: «файла нет»)
		try {
			ThreadsConfig.load(configFile());
		} catch (RuntimeException e) {
			LOG.warn("Конфиг rozb-threads не создан до загрузки миксинов ({}); миксины этапов не ставятся", e.toString());
		}
		// снять конфликтующее с модами сразу: TrackerGate.loaded() тогда тот же, что у мода, даже если цели миксинов
		// трекера (классы VMP) так и не загрузятся
		if (blockedByStatsOnly(effective())) {
			LOG.info("rozb-threads в режиме «только статистика» (statsOnly): миксины мода не ставятся, в тик мод не вмешивается");
		}
	}

	/**
	 * Режим «только статистика»: ни один миксин мода не ставится. Замер тика и счётчики отладочной отправки идут без
	 * вставок в код игры — через события Fabric API и поля, открытые виденером ({@code RozbThreads}).
	 */
	static boolean blockedByStatsOnly(ThreadsConfig c) {
		return c.statsOnly();
	}

	private static java.nio.file.Path configFile() {
		return FabricLoader.getInstance().getConfigDir().resolve("rozb_threads").resolve("config.json");
	}

	private static volatile ThreadsConfig effective;

	/** Конфиг для решений о миксинах — тот же, что у мода: без частей, конфликтующих с загруженными модами. */
	private static ThreadsConfig effective() {
		ThreadsConfig c = effective;
		if (c == null) {
			c = ThreadsConflicts.apply(TrackerGate.load(configFile()), FabricLoader.getInstance()::isModLoaded).config();
			TrackerGate.conflictsApplied(c);
			effective = c;
		}
		return c;
	}

	@Override
	public String getRefMapperConfig() {
		return null;
	}

	static final String LAZY_AI_CHECKER = "com/pixelindiedev/lazy_ai_pixelindiedev/LazyAI$BlockChecker.class";
	static final String LAZY_AI_CACHE = "blockSolidCollisionCheckCache";
	static final String LAZY_AI_UNSAFE_DESC = "Lit/unimi/dsi/fastutil/objects/Reference2BooleanMap;";

	/**
	 * Нужна ли обёртка кэша lazy-ai ({@code AreaLazyAiCacheMixin}). До 1.7.2 кэш — карта fastutil без защиты, её и
	 * оборачиваем; с 1.7.2 автор сам перешёл на {@code ConcurrentHashMap} — обёртка лишняя, а её {@code @Shadow} не
	 * сошёлся бы по типу и дал бы предупреждение при старте. Класс не загружается, читается только описание поля.
	 */
	static boolean lazyAiCacheUnsafe(byte[] checkerClass) {
		boolean[] unsafe = {false};
		new org.objectweb.asm.ClassReader(checkerClass).accept(new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
			@Override
			public org.objectweb.asm.FieldVisitor visitField(int access, String name, String desc, String signature, Object value) {
				if (LAZY_AI_CACHE.equals(name) && LAZY_AI_UNSAFE_DESC.equals(desc)) unsafe[0] = true;
				return null;
			}
		}, org.objectweb.asm.ClassReader.SKIP_CODE | org.objectweb.asm.ClassReader.SKIP_DEBUG | org.objectweb.asm.ClassReader.SKIP_FRAMES);
		return unsafe[0];
	}

	private static boolean lazyAiCacheNeedsWrap() {
		try (java.io.InputStream in = ThreadsMixinPlugin.class.getClassLoader().getResourceAsStream(LAZY_AI_CHECKER)) {
			if (in == null) return true;   // класса не видно — пусть миксин скажет сам
			boolean unsafe = lazyAiCacheUnsafe(in.readAllBytes());
			if (!unsafe) LOG.info("lazy-ai: кэш столкновений блоков уже потокобезопасный (lazy-ai 1.7.2 и новее), обёртка не ставится");
			return unsafe;
		} catch (java.io.IOException | RuntimeException e) {
			return true;
		}
	}

	/** Миксин не для этой версии игры: его цели в ней нет (сверку целей с байткодом игры делает {@code MixinTargetsTest}). */
	static boolean notForThisVersion(String mixinClassName) {
		//#if MC<26.3
		//$ // 26.2: createState получает список сущностей параметром — вызова getAllEntities в нём нет, список видит
		//$ // обёртка createState (ServerChunkCacheMixin)
		//$ if (mixinClassName.endsWith("AreaCreateStateEntitiesMixin")) return true;
		//#endif
		return false;
	}

	@Override
	public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
		// "statsOnly": true — ни одного миксина, раньше всех остальных решений
		if (blockedByStatsOnly(effective())) return false;
		// миксины сухого прогона стоят в самых горячих методах тика: без "dryRun": true в конфиге их нет вовсе
		if (mixinClassName.contains(".mixin.DryRun")) {
			boolean dry = DryRunGate.load(FabricLoader.getInstance().getConfigDir().resolve("rozb_threads").resolve("config.json"));
			// счётчик загрузок из тика (getChunk) — ещё и только со свойством JVM rozb.threads.dryrun.syncLoads=true
			if (mixinClassName.contains(".mixin.DryRunSyncLoad")) return dry && DryRunGate.syncLoads();
			return dry;
		}
		// исправления VMP: каждое — своим выключателем fixes.*, без VMP не ставится
		if (mixinClassName.contains(".mixin.vmpfix.")) {
			return VmpFixes.apply(VmpFixes.load(FabricLoader.getInstance().getConfigDir().resolve("rozb_threads")
				.resolve("config.json")), mixinClassName, FabricLoader.getInstance().isModLoaded(VmpFixes.VMP_MOD_ID));
		}
		// проба фазы областей (этап 2.1): только со свойством JVM
		if (mixinClassName.contains(".mixin.area.")) {
			ThreadsConfig config = TrackerGate.load(FabricLoader.getInstance().getConfigDir().resolve("rozb_threads")
				.resolve("config.json"));
			// при загруженном Async этап 2 не включается — с ним и все миксины пакета, кэш чанков тоже
			boolean entities = AreaAsyncGuard.entities(config.stages().entities());
			AreaGate.entities(entities);
			// кэш чанков потоков на входе Level.getChunk — только с опытным ключом areaChunkCache
			if (mixinClassName.endsWith("AreaLevelChunkMixin")) return entities && config.areaChunkCache();
			if (notForThisVersion(mixinClassName)) return false;
			// пути чтения потока области нужны и пробе, и этапу; всё остальное — только с этапом
			if (mixinClassName.endsWith("AreaChunkCacheMixin") || mixinClassName.endsWith("AreaLevelMixin")) return entities || AreaGate.probe();
			// миксины в классы Lithium — только при самом Lithium
			if (mixinClassName.contains("AreaLithium")) return entities && FabricLoader.getInstance().isModLoaded("lithium");
			if (mixinClassName.contains("AreaAlternateCurrent")) return entities && FabricLoader.getInstance().isModLoaded("alternate-current");
			if (mixinClassName.contains("AreaCarpet")) return entities && FabricLoader.getInstance().isModLoaded("carpet");
			if (mixinClassName.contains("AreaLazyAi")) return entities && FabricLoader.getInstance().isModLoaded("lazy_ai_pixelindiedev")
				&& lazyAiCacheNeedsWrap();
			return entities;
		}
		// опыты для тестов: только со своим свойством JVM, на рабочем сервере их нет
		if (mixinClassName.contains(".mixin.experiment.")) {
			boolean on = Boolean.getBoolean("rozb.threads.experiment.noGlobalMobCap");
			if (on) LOG.warn("ОПЫТ СТЕНДА: общий лимит мобов мира выключен (rozb.threads.experiment.noGlobalMobCap) — не для живого сервера");
			return on;
		}
		// автосохранение со сроком: без autosave.spread — ни одного миксина, сохранение ванильное
		if (mixinClassName.contains(".mixin.autosave.")) {
			return effective().autosave().spread();
		}
		// этап 1: без stages.tracker — ни одного миксина фазы трекера (откат этапа = мода в трекере нет)
		if (mixinClassName.contains(".mixin.tracker.")) {
			return TrackerGate.apply(effective(), mixinClassName);
		}
		return true;
	}

	@Override
	public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
	}

	@Override
	public List<String> getMixins() {
		return null;
	}

	@Override
	public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
	}
}
