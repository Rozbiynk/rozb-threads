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
import pw.rozb.mc.threads.tracker.TrackerGate;
import pw.rozb.mc.threads.area.AreaGate;
import pw.rozb.mc.threads.vmpfix.VmpFixes;
import pw.rozb.mc.threads.vmpfix.VmpTicketLevels;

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
	static final String GHOST_MIXIN = "pw.rozb.mc.threads.mixin.vmpfix.VmpGhostViewersMixin";
	static final String REMOVE_ENTITY = "removeEntity";
	static final String REMOVE_ENTITY_DESC = "(Lnet/minecraft/world/entity/Entity;)V";
	static final String GHOST_HANDLER = "rozbThreads$dropGhostViewers";
	static final String FAR_SYNC_MIXIN = "pw.rozb.mc.threads.mixin.vmpfix.VmpFarSyncMixin";
	static final String TICKET_LEVELS_MIXIN = "pw.rozb.mc.threads.mixin.vmpfix.VmpTicketLevelsMixin";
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
	static final String INV_RESTORE_MIXIN = "pw.rozb.mc.threads.mixin.InvRestoreStorageMixin";
	static final String INV_RESTORE_JOIN_MIXIN = "pw.rozb.mc.threads.mixin.InvRestoreJoinMixin";
	static final String INV_RESTORE_PLAYER_LIST_MIXIN = "pw.rozb.mc.threads.mixin.InvRestorePlayerListMixin";
	static final String INV_RESTORE_SERVER_MIXIN = "pw.rozb.mc.threads.mixin.InvRestoreServerMixin";
	static final String INV_RESTORE_SAVE_DESC = "(Lnet/minecraft/server/MinecraftServer;Ljava/util/UUID;Ljava/lang/Object;)Z";
	static final String INV_RESTORE_LOAD_DESC = "(Lnet/minecraft/server/MinecraftServer;Ljava/util/UUID;)Ljava/lang/Object;";
	static final String INV_RESTORE_SAVE_HANDLER = "rozbThreads$invRestoreSave";
	static final String INV_RESTORE_LOAD_HANDLER = "rozbThreads$invRestoreLoad";
	static final String LEDGER_NBT_MIXIN = "pw.rozb.mc.threads.mixin.ledger.LedgerNbtUtilsMixin";
	static final String LEDGER_NBT_DESC = "(Lnet/minecraft/world/level/block/state/BlockState;)Lnet/minecraft/nbt/CompoundTag;";
	static final String LEDGER_NBT_HANDLER = "rozbThreads$fastBlockStateProperties";
	static final String PER_PLAYER_MOB_COUNT_MIXIN = "pw.rozb.mc.threads.mixin.perplayer.PerPlayerMobCountMapMixin";
	static final String PER_PLAYER_DISTANCE_MIXIN = "pw.rozb.mc.threads.mixin.perplayer.PerPlayerDistanceMapMixin";
	static final String COLLECTIVE_DROPS_MIXIN = "pw.rozb.mc.threads.mixin.area.AreaCollectiveDropsMixin";
	static final String COLLECTIVE_START_DESC = "(Lnet/minecraft/world/entity/LivingEntity;)V";
	static final String COLLECTIVE_STOP_DESC = "(Lnet/minecraft/world/entity/LivingEntity;)Ljava/util/List;";
	static final String COLLECTIVE_ADD_DESC = "(Lnet/minecraft/world/entity/Entity;)V";

	/** Есть ли в классе метод {@code name}/{@code desc}. */
	static boolean has(ClassNode cls, String name, String desc) {
		for (MethodNode m : cls.methods) if (m.name.equals(name) && m.desc.equals(desc)) return true;
		return false;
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
			if (n > 0) ThreadsLog.detail(LOG, "Медный голем и Ledger: {} обращений к карте целей голема идут под её монитором", n);
			else if (ledger) LOG.warn("Медный голем и Ledger: в TransportItemsBetweenContainers не нашлось обращений Ledger к карте "
				+ "целей (другая версия Ledger?); голема держать на главном потоке (mainThreadEntities)");
			if (!rw.missed().isEmpty()) LOG.warn("Медный голем и Ledger: в методах с картой целей голема {} вызовов карты не "
				+ "заменено и идут без монитора (другая версия Ledger?): {}; если они к карте целей — голема держать на главном "
				+ "потоке (mainThreadEntities)", rw.missed().size(), String.join(", ", rw.missed()));
			return;
		}
		if (AXIOM_MIXIN.equals(mixinClassName)) {
			boolean ok = callsContaining(targetClass, AXIOM_CALC, AXIOM_CALC_DESC, targetClass.name, AXIOM_HANDLER);
			ThreadsState.axiomPerm().mark(ok ? AxiomPermStats.Mark.APPLIED : AxiomPermStats.Mark.NOT_APPLIED);
			if (!ok) LOG.warn("Кэш прав Axiom: миксин не применился — в AxiomServer.calculatePermissions нет вызова "
				+ "обработчика (другая версия Axiom?); кэш выключен, права проверяются как без мода");
			return;
		}
		if (INV_RESTORE_MIXIN.equals(mixinClassName)) {
			boolean ok = callsContaining(targetClass, "save", INV_RESTORE_SAVE_DESC, targetClass.name, INV_RESTORE_SAVE_HANDLER)
				&& callsContaining(targetClass, "load", INV_RESTORE_LOAD_DESC, targetClass.name, INV_RESTORE_LOAD_HANDLER);
			pw.rozb.mc.threads.save.InvRestoreCache.mixinApplied(ok);
			if (!ok) LOG.warn("Кэш InvRestore: миксин не применился — в NbtCodecDataStorage.save/load нет вызовов "
				+ "обработчика (другая версия player-data-api?); сохранение идёт прежним путём");
			return;
		}
		if (LEDGER_NBT_MIXIN.equals(mixinClassName)) {
			boolean ok = callsContaining(targetClass, "blockStateToProperties", LEDGER_NBT_DESC, targetClass.name, LEDGER_NBT_HANDLER);
			pw.rozb.mc.threads.ledger.LedgerOptim.mixinApplied(ok);
			if (!ok) LOG.warn("Кэш Ledger: миксин не применился — в NbtUtils.blockStateToProperties нет вызова "
				+ "обработчика (другая версия Ledger?); оптимизация Ledger выключена");
			return;
		}
		if (PER_PLAYER_MOB_COUNT_MIXIN.equals(mixinClassName)) {
			boolean ok = has(targetClass, "getPlayerMobCount", "(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/entity/MobCategory;)I")
				&& has(targetClass, "incrementPlayerMobCount", "(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/entity/MobCategory;)V");
			if (ok) {
				pw.rozb.mc.threads.area.PerPlayerSpawnsBridge.activate();
				ThreadsLog.detail(LOG, "Совместимость с fabric-per-player-spawns: потокобезопасные счётчики и кэш createState включены");
			} else {
				LOG.warn("Совместимость с fabric-per-player-spawns: миксин в PlayerMobCountMap не применился (другая версия мода?)");
			}
			return;
		}
		if (PER_PLAYER_DISTANCE_MIXIN.equals(mixinClassName)) {
			if (!has(targetClass, "getPlayersInRange", "(J)Ldev/lambdacraft/perplayerspawns/util/PooledHashSets$PooledObjectLinkedOpenHashSet;")) {
				LOG.warn("Совместимость с fabric-per-player-spawns: миксин в PlayerDistanceMap не применился (другая версия мода?)");
			}
			return;
		}
		if (COLLECTIVE_DROPS_MIXIN.equals(mixinClassName)) {
			boolean ok = callsContaining(targetClass, "onLivingEntityStartsDroppingLoot", COLLECTIVE_START_DESC,
					targetClass.name, "rozbThreads$startDroppingLoot")
				&& callsContaining(targetClass, "onLivingEntityStopsDroppingLoot", COLLECTIVE_STOP_DESC,
					targetClass.name, "rozbThreads$stopDroppingLoot")
				&& callsContaining(targetClass, "onEntityAddedToLevel", COLLECTIVE_ADD_DESC,
					targetClass.name, "rozbThreads$entityAddedToLevel");
			if (ok) ThreadsLog.detail(LOG, "Совместимость с Collective: перехват дропа при смерти переведён на ThreadLocal");
			else LOG.warn("Совместимость с Collective: миксин в CollectiveFabricEvents не применился (другая версия мода?)");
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
		if (TICKET_LEVELS_MIXIN.equals(mixinClassName)) {
			VmpTicketLevels.RewriteResult rw = VmpTicketLevels.rewrite(targetClass);
			if (rw.status() == VmpTicketLevels.Status.APPLIED) {
				VmpFixes.ticketLevelsApplied(VmpFixes.Mark.APPLIED, rw.detail());
				ThreadsLog.detail(LOG, "Исправление vmpTicketLevels: {}", rw.detail());
			} else if (rw.status() == VmpTicketLevels.Status.ALREADY_FIXED) {
				VmpFixes.ticketLevelsApplied(VmpFixes.Mark.ABSENT, rw.detail());
				ThreadsLog.detail(LOG, "Исправление vmpTicketLevels не нужно: {}", rw.detail());
			}
			// при NOT_FOUND оставляем PENDING: MixinSquared мог отложить редирект C2ME до IExtension.postApply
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
		ThreadsConfig cfg = effective();
		ThreadsLog.configure(cfg.verboseLogs());
		if (blockedByStatsOnly(cfg)) {
			ThreadsLog.detail(LOG, "rozb-threads в режиме «только статистика» (statsOnly): миксины мода не ставятся, в тик мод не вмешивается");
		} else {
			ForeignMixinObserver.install();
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
			c = ThreadsConflicts.apply(EarlyConfig.load(configFile()), FabricLoader.getInstance()::isModLoaded).config();
			EarlyConfig.conflictsApplied(c);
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
			if (!unsafe) ThreadsLog.detail(LOG, "lazy-ai: кэш столкновений блоков уже потокобезопасный (lazy-ai 1.7.2 и новее), обёртка не ставится");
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
		ThreadsConfig config = effective();
		if (blockedByStatsOnly(config)) return false;
		if (AXIOM_MIXIN.equals(mixinClassName)) {
			return FabricLoader.getInstance().isModLoaded("axiom");
		}
		if (INV_RESTORE_MIXIN.equals(mixinClassName) || INV_RESTORE_PLAYER_LIST_MIXIN.equals(mixinClassName)
				|| INV_RESTORE_JOIN_MIXIN.equals(mixinClassName) || INV_RESTORE_SERVER_MIXIN.equals(mixinClassName)) {
			return config.stages().cheap().invRestoreCache() && FabricLoader.getInstance().isModLoaded("invrestore");
		}
		if (mixinClassName.contains(".mixin.ledger.")) {
			return config.stages().cheap().ledgerFastLog() && FabricLoader.getInstance().isModLoaded("ledger");
		}
		if (mixinClassName.contains(".mixin.perplayer.")) {
			return FabricLoader.getInstance().isModLoaded(ThreadsConflicts.PER_PLAYER_SPAWNS)
				&& (config.stages().cheap().createStateCache() || AreaAsyncGuard.entities(config.stages().entities()));
		}
		// исправления VMP: каждое — своим выключателем fixes.*, без VMP не ставится
		if (mixinClassName.contains(".mixin.vmpfix.")) {
			FabricLoader fl = FabricLoader.getInstance();
			boolean c2meChunkSystem = fl.isModLoaded("c2me-rewrites-chunk-system") || fl.isModLoaded("c2me");
			return VmpFixes.apply(config.fixes(), mixinClassName, fl.isModLoaded(VmpFixes.VMP_MOD_ID), c2meChunkSystem);
		}
		if (mixinClassName.contains(".mixin.area.")) {
			// при загруженном Async этап 2 не включается — с ним и все миксины пакета, кэш чанков тоже
			boolean entities = AreaAsyncGuard.entities(config.stages().entities());
			AreaGate.entities(entities);
			// кэш чанков потоков на входе Level.getChunk — только с ключом areaChunkCache
			if (mixinClassName.endsWith("AreaLevelChunkMixin")) return entities && config.areaChunkCache();
			if (notForThisVersion(mixinClassName)) return false;
			// миксины в чужие моды — только если соответствующий мод загружен
			if (mixinClassName.contains("AreaLithium")) return entities && FabricLoader.getInstance().isModLoaded("lithium");
			if (mixinClassName.contains("AreaAlternateCurrent")) return entities && FabricLoader.getInstance().isModLoaded("alternate-current");
			if (mixinClassName.contains("AreaCarpet")) return entities && FabricLoader.getInstance().isModLoaded("carpet");
			if (mixinClassName.contains("AreaCollective")) return entities && FabricLoader.getInstance().isModLoaded("collective");
			if (mixinClassName.contains("AreaLazyAi")) return entities && FabricLoader.getInstance().isModLoaded("lazy_ai_pixelindiedev")
				&& lazyAiCacheNeedsWrap();
			if (mixinClassName.endsWith("AreaBrainMixin")) return entities && !FabricLoader.getInstance().isModLoaded("lithium");
			return entities;
		}
		// автосохранение со сроком и фоновая запись файлов: миксины ставятся только при нужных флагах
		if (mixinClassName.contains(".mixin.autosave.")) {
			if (mixinClassName.endsWith("AutosaveServerMixin")) {
				return config.autosave().spread() || config.autosave().asyncFiles();
			}
			if (mixinClassName.endsWith("AutosavePlayerDataMixin") || mixinClassName.endsWith("AutosaveLevelStorageMixin")) {
				return config.autosave().asyncFiles();
			}
			if (!config.autosave().spread()) return false;
			if (mixinClassName.endsWith("AutosaveEntityManagerMixin")) return config.autosave().spreadEntities();
			if (mixinClassName.endsWith("AutosavePlayerListMixin")) return config.autosave().spreadPlayers();
			return true;
		}
		// этап 1: без stages.tracker — ни одного миксина фазы трекера (откат этапа = мода в трекере нет)
		if (mixinClassName.contains(".mixin.tracker.")) {
			return TrackerGate.apply(config, mixinClassName, FabricLoader.getInstance().isModLoaded(VmpFixes.VMP_MOD_ID));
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
