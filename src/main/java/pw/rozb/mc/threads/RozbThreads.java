package pw.rozb.mc.threads;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.permissions.Permissions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pw.rozb.mc.threads.tracker.TrackerDump;
import pw.rozb.mc.threads.tracker.TrackerGate;
import pw.rozb.mc.threads.tracker.TrackerRuntime;
import pw.rozb.mc.threads.area.AreaEntities;
import pw.rozb.mc.threads.area.AreaGate;
import pw.rozb.mc.threads.area.AreaRuntime;
import pw.rozb.mc.threads.area.AreaSpawn;
import pw.rozb.mc.threads.save.AsyncSave;
import pw.rozb.mc.threads.save.SpreadSave;
import pw.rozb.mc.threads.debugreport.DebugReporter;
import pw.rozb.mc.threads.debugreport.DebugStatic;
import pw.rozb.mc.threads.vmpfix.VmpFixes;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * rozb-threads — параллельный тик мира по областям (план — документации). Этап 0: конфиг, сводка
 * состояния, {@code /threads}, кэш {@code createState} (п. 0.7, выключатель {@code stages.cheap.createStateCache}) и
 * кэш прав Axiom (п. 0.8, {@code stages.cheap.axiomPermCache}); фоновый поток раз в секунду обновляет снимок сводки и
 * чистит кэш прав от устаревшего. Этап 1 — параллельная фаза трекера сущностей поверх VMP (выключатель
 * {@code stages.tracker}, режим {@code trackerMode}, пакет {@code tracker}): только он создаёт потоки тика — свой пул
 * {@code rozb-threads-tracker-N} при включённом этапе.
 */
public final class RozbThreads implements ModInitializer {
	public static final String MOD_ID = "rozb_threads";
	public static final Logger LOG = LoggerFactory.getLogger("rozb-threads");
	/** Сколько тиков сервера ждать первого вызова обработчика кэша createState, прежде чем счесть миксин не применившимся. */
	private static final int MIXIN_CHECK_TICKS = 100;

	private static ScheduledExecutorService refresher;
	private static int refreshWarnCount;

	@Override
	public void onInitialize() {
		Path file = FabricLoader.getInstance().getConfigDir().resolve("rozb_threads").resolve("config.json");
		ThreadsConfig.Result r = ThreadsConfig.load(file);
		for (String w : r.warnings()) LOG.warn("Конфиг {}: {}", file.getFileName(), w);
		// несовместимые моды (Fabrolia, fabric-per-player-spawns): конфликтующее не включается, сервер стартует; этап 2 —
		// отдельно, в AreaAsyncGuard при загрузке миксинов
		ThreadsConflicts.Result conflicts = ThreadsConflicts.apply(r.config(), FabricLoader.getInstance()::isModLoaded);
		for (String n : conflicts.notes()) LOG.warn("Несовместимый мод: {}", n);
		ThreadsConflicts.remember(conflicts.notes());
		ThreadsConfig c = conflicts.config();
		// режим «только статистика» — как решил загрузчик миксинов: файл могли поправить между загрузкой миксинов и
		// инициализацией мода, а без миксинов этапы (или с миксинами без этапов) работать не должны
		ThreadsConfig atMixins = EarlyConfig.loaded();
		if (atMixins != null && atMixins.statsOnly() != c.statsOnly()) {
			LOG.warn("Конфиг: statsOnly изменился после загрузки миксинов — берётся конфиг загрузки (statsOnly {})",
				atMixins.statsOnly());
			c = atMixins;
		}
		ThreadsState.statsOnly(c.statsOnly());
		ThreadsLog.configure(c.verboseLogs());
		if (c.statsOnly()) {
			LOG.warn("Режим «только статистика» (statsOnly): мод в тик не вмешивается — этапы, кэши, ускорения, исправления "
				+ "VMP и автосохранение со сроком выключены, остальные ключи конфига не действуют; остаётся замер тика{}",
				c.debugReport().active() ? " и отладочная отправка (debugReport)"
					: " (отладочная отправка выключена — сводки никуда не уходят)");
		}

		String version = FabricLoader.getInstance().getModContainer(MOD_ID)
			.map(m -> m.getMetadata().getVersion().getFriendlyString()).orElse("?");
		ThreadsState.publish(ThreadsStatus.initial(version, c, r.warnings().size(), System.currentTimeMillis()));
		ThreadsState.createState().configure(c.stages().cheap().createStateCache(), c.createStateCachePeriodTicks());
		ThreadsState.axiomPerm().configure(c.stages().cheap().axiomPermCache());
		TrackerRuntime.configure(c);
		// этап 1: проверки VMP и миксинов, пул — к запуску сервера; пул гасится при остановке
		ServerLifecycleEvents.SERVER_STARTED.register(s -> TrackerRuntime.onServerStarted());
		ServerLifecycleEvents.SERVER_STOPPING.register(s -> TrackerRuntime.onServerStopping());
		ServerLifecycleEvents.SERVER_STOPPED.register(s -> TrackerRuntime.onServerStopped());
		ServerLevelEvents.UNLOAD.register((server, level) -> TrackerRuntime.forgetLevel(level));

		refresher = Executors.newSingleThreadScheduledExecutor(run -> {
			Thread t = new Thread(run, "rozb-threads-status");
			t.setDaemon(true);
			return t;
		});
		refresher.scheduleWithFixedDelay(RozbThreads::refreshSafely, 1, 1, TimeUnit.SECONDS);
		ServerLifecycleEvents.SERVER_STOPPED.register(s -> refresher.shutdownNow());
		// обработчик кэша createState зовётся из tickChunks каждого мира на каждом тике (кроме /tick freeze): за первые
		// тики его не было — миксин пропущен (ошибка применения при необязательном конфиге миксинов или чужая правка).
		// В режиме «только статистика» миксинов нет вовсе — проверять нечего
		if (!c.statsOnly()) ServerTickEvents.END_SERVER_TICK.register(s -> {
			if (s.getTickCount() != MIXIN_CHECK_TICKS) return;
			CreateStateStats cs = ThreadsState.createState();
			if (cs.mark() != CreateStateStats.Mark.PENDING) return;
			cs.mark(CreateStateStats.Mark.NOT_APPLIED);
			LOG.warn("Кэш createState: миксин не применился — за {} тиков ServerChunkCache.tickChunks ни разу не вызвал "
				+ "его обработчик (Mixin пропустил его с ошибкой выше в логе или сервер заморожен /tick freeze); "
				+ "кэш выключен, спавн ванильный", MIXIN_CHECK_TICKS);
		});

		// кэш прав Axiom: в режиме «только статистика» ни загрузки класса Axiom при запуске, ни обработчиков входа и выхода
		if (!c.statsOnly()) {
			registerAxiomPerms();
			registerInvRestoreCache(c);
			registerLedgerOptim(c);
		}
		registerVmpFixes(c);
		registerSpreadSave(c);
		registerDebugReport(c, version);
		pw.rozb.mc.threads.area.AreaHandlers.checkMarked(c.markedMods());
		AreaRuntime.configure(c.areaSizeChunks(), c.effectivePoolThreads());
		// при Async этап 2 не включается (AreaGate.blocked) — кэш чанков потоков с ним
		boolean chunkCache = c.areaChunkCache() && AreaGate.blocked() == null;
		AreaRuntime.chunkCache(chunkCache);
		if (chunkCache && c.stages().entities()) {
			ThreadsLog.detail(LOG, "Кэш чанков потоков областей включён (areaChunkCache): кэш 64×64 и чтение на входе Level.getChunk");
		}
		pw.rozb.mc.threads.area.AreaViolations.strict(c.violationMode() == ThreadsConfig.ViolationMode.STRICT);
		// инварианты фазы областей на барьере — только strict (стенд); в soft не стоят ничего
		pw.rozb.mc.threads.area.AreaInvariants.strict(c.violationMode() == ThreadsConfig.ViolationMode.STRICT);
		String shake = AreaRuntime.shakeLine();
		if (shake != null && c.stages().entities()) LOG.warn("Фаза областей, отладка стенда: {}", shake);
		if (c.stages().entities() && AreaGate.blocked() == null) {
			ThreadsLog.detail(LOG, "Этап 2.2: тик сущностей и чанков по областям включён (stages.entities) — область {} чанков, пул {}{}",
				c.areaSizeChunks(), AreaRuntime.poolThreads(), c.globalMobCap() ? ", общий лимит мобов мира включён (globalMobCap)" : "");
			AreaEntities.configure(c.mainThreadEntities());
			ServerLevelEvents.UNLOAD.register((server, level) -> AreaRuntime.forgetLevel(level));
			ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> AreaSpawn.forget(handler.player.level()));
			ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((player, from, to) -> AreaSpawn.forget(from));
			pw.rozb.mc.threads.area.AreaChunks.configure(c.globalMobCap());
			// follow_range и SpawnRange из NBT, команд и модов — не дальше замка 3×3 
			pw.rozb.mc.threads.area.AreaRanges.configure(c.areaSizeChunks());
			// проверка потока: отменённые миксины C2ME не должны оказаться в классах (иначе исключение на первом спавне)
			ServerLifecycleEvents.SERVER_STARTING.register(s -> {
				// команды-счётчики Carpet: пока активны, фаза областей идёт в один поток
				pw.rozb.mc.threads.area.AreaCarpet.register();
				pw.rozb.mc.threads.area.AreaSerial.listener((prev, why) -> broadcastSerialChange(s, prev, why));
				// ускорения спавна: миксин мог отвалиться целиком — этап не мешает, только отметка и строка в лог
				try {
					java.util.List<String> lost = pw.rozb.mc.threads.area.AreaStartupCheck.speedups(net.minecraft.world.level.NaturalSpawner.class);
					if (!lost.isEmpty() && MixinMarks.notApplied("спавн: ускорения попытки (AreaSpawnMixin)",
							"в NaturalSpawner не вшиты " + String.join(", ", lost))) {
						LOG.warn("Вставка не встала — спавн в потоках областей: в NaturalSpawner не вшиты обработчики AreaSpawnMixin {} "
							+ "(ошибка применения выше в логе?); попытки спавна идут ванильным путём", String.join(", ", lost));
					}
				} catch (Throwable t) {
					LOG.warn("Не удалось проверить миксин ускорений спавна: {}", t.toString());
				}
				java.util.List<String> problems = pw.rozb.mc.threads.area.AreaStartupCheck.problems(
					net.minecraft.server.level.ChunkMap.class, net.minecraft.world.level.Level.class,
					net.minecraft.server.ServerScoreboard.class, net.minecraft.world.level.redstone.CollectingNeighborUpdater.class,
					areaAccessors());
				if (problems.isEmpty()) return;
				AreaGate.block(String.join("; ", problems));
				pw.rozb.mc.threads.area.AreaRanges.off();
				LOG.error("Этап 2.2 не включён: {}. Сущности тикаются как без этапа", AreaGate.blocked());
			});
			ServerLifecycleEvents.SERVER_STOPPED.register(s -> {
				pw.rozb.mc.threads.area.AreaSerial.listener(null);
				AreaRuntime.close();
			});
		}

		CommandRegistrationCallback.EVENT.register((d, registry, env) -> d.register(Commands.literal("threads")
			.requires(src -> src.permissions().hasPermission(Permissions.COMMANDS_ADMIN))
			.executes(ctx -> {
				ThreadsStatus s = ThreadsState.status();
				ctx.getSource().sendSuccess(() -> Component.literal(ThreadsReport.text(s)), false);
				return 1;
			})
			.then(trackerCommand())));

		if (c.statsOnly()) {
			LOG.info("rozb-threads {} загружен, конфиг {}; режим «только статистика»", version, file.getFileName());
			return;
		}
		boolean entitiesOn = c.stages().entities() && AreaGate.blocked() == null;
		LOG.info("rozb-threads {} загружен, конфиг {}; области {}; трекер {}; автосохранение {}; подробности: /threads",
			version,
			file.getFileName(),
			entitiesOn ? c.areaSizeChunks() + " чанков, пул " + AreaRuntime.poolThreads() : "выкл",
			c.stages().tracker() ? c.trackerMode().id() : "выкл",
			c.autosave().spread() ? "со сроком " + c.autosave().spreadSeconds() + " с"
				: c.autosave().asyncFiles() ? "фон" : "ваниль");
	}

	/**
	 * Кэш прав Axiom: отметка «Axiom не найден» или «не применился» к запуску сервера, подписка на LuckPerms (если он
	 * есть и кэш включён) и сброс игрока при входе, выходе и смене мира — Axiom в эти моменты сам забывает свой кэш на
	 * тик, а LuckPerms может считать права по миру.
	 */
	/**
	 * Интерфейсы этапа 2.2, которые миксины навешивают на классы игры: аксессоры с методами экземпляра и состояние
	 * тихони. Проверяются при старте ({@code AreaStartupCheck}): аксессор, который отвалился молча, дал бы
	 * {@code ClassCastException} в потоке области.
	 */
	private static List<pw.rozb.mc.threads.area.AreaStartupCheck.Accessor> areaAccessors() {
		String mc = "net.minecraft.";
		return List.of(
			accessor(mc + "world.level.Level", pw.rozb.mc.threads.mixin.area.AreaLevelNeighborUpdaterAccess.class),
			accessor(mc + "world.level.redstone.CollectingNeighborUpdater", pw.rozb.mc.threads.mixin.area.AreaNeighborUpdaterAccess.class),
			accessor(mc + "world.entity.item.PrimedTnt", pw.rozb.mc.threads.mixin.area.AreaPrimedTntAccess.class),
			accessor(mc + "world.entity.animal.bee.Bee", pw.rozb.mc.threads.mixin.area.AreaBeeAccess.class),
			accessor(mc + "server.level.DistanceManager", pw.rozb.mc.threads.mixin.area.AreaDistanceManagerAccess.class),
			accessor(mc + "server.level.SimulationChunkTracker", pw.rozb.mc.threads.mixin.area.AreaSimulationTrackerAccess.class),
			accessor(mc + "world.level.LocalMobCapCalculator", pw.rozb.mc.threads.mixin.area.AreaLocalMobCapAccess.class),
			accessor(mc + "world.level.LocalMobCapCalculator$MobCounts", pw.rozb.mc.threads.mixin.area.AreaMobCountsAccess.class),
			accessor(mc + "world.entity.ai.navigation.PathNavigation", pw.rozb.mc.threads.mixin.area.AreaPathNavigationAccess.class),
			accessor(mc + "world.entity.monster.Phantom", pw.rozb.mc.threads.mixin.area.AreaPhantomAccess.class),
			accessor(mc + "server.MinecraftServer", pw.rozb.mc.threads.mixin.area.AreaServerStorageAccess.class),
			accessor(mc + "world.entity.animal.allay.Allay", pw.rozb.mc.threads.area.AllayNoteblock.class),
			accessor(mc + "world.entity.Entity", pw.rozb.mc.threads.area.AreaMovedEntity.class),
			accessor(mc + "world.entity.Entity$Movement", pw.rozb.mc.threads.mixin.area.AreaEntityMovementAccess.class),
			accessor(mc + "world.entity.Mob", pw.rozb.mc.threads.mixin.area.AreaMobGoalsAccess.class),
			accessor(mc + "world.entity.ai.behavior.GateBehavior", pw.rozb.mc.threads.mixin.area.AreaGateBehaviorAccess.class),
			accessor(mc + "world.entity.ai.Brain", pw.rozb.mc.threads.mixin.area.AreaBrainBehaviorsAccess.class),
			accessor(mc + "world.entity.ambient.Bat", pw.rozb.mc.threads.mixin.area.AreaBatAccess.class),
			accessor(mc + "world.entity.ai.attributes.AttributeMap", pw.rozb.mc.threads.area.AreaSpeedCache.class));
	}

	private static pw.rozb.mc.threads.area.AreaStartupCheck.Accessor accessor(String target, Class<?> iface) {
		return new pw.rozb.mc.threads.area.AreaStartupCheck.Accessor(target, iface);
	}

	private static void registerAxiomPerms() {
		AxiomPermStats ax = ThreadsState.axiomPerm();
		ServerLifecycleEvents.SERVER_STARTED.register(s -> {
			if (!FabricLoader.getInstance().isModLoaded("axiom")) {
				ax.mark(AxiomPermStats.Mark.ABSENT);
				ThreadsLog.detail(LOG, "Кэш прав Axiom: Axiom не найден — правки нет");
				return;
			}
			if (ax.mark() == AxiomPermStats.Mark.PENDING) {
				// класс Axiom ещё не загружен (обычно его грузит сам Axiom при старте) — загрузить, тогда Mixin его правит
				try {
					Class.forName("com.moulberry.axiom.AxiomServer");
				} catch (ClassNotFoundException | LinkageError e) {
					LOG.warn("Кэш прав Axiom: класс AxiomServer не загрузился ({})", e.toString());
				}
				ax.markIfPending(AxiomPermStats.Mark.NOT_APPLIED);
			}
			if (ax.mark() != AxiomPermStats.Mark.APPLIED) {
				LOG.warn("Кэш прав Axiom: миксин не применился (ошибка выше в логе или другая версия Axiom); права "
					+ "проверяются как без мода");
				return;
			}
			if (!ax.configuredOn()) {
				ThreadsLog.detail(LOG, "Кэш прав Axiom: миксин применился, кэш выключен (выключатель в конфиге) — только замер времени");
				return;
			}
			if (FabricLoader.getInstance().isModLoaded("luckperms")) {
				try {
					LuckPermsHook.subscribe();
					ax.luckPerms(true);
				} catch (RuntimeException | LinkageError e) {
					LOG.warn("Кэш прав Axiom: не удалось подписаться на события LuckPerms ({}), сброс только по сроку",
						e.toString());
				}
			}
			ThreadsLog.detail(LOG, "Кэш прав Axiom: миксин применился, кэш включён, срок {} мс, сброс по LuckPerms {}",
				AxiomPermStats.TTL_MILLIS, ax.luckPerms() ? "есть" : "нет (LuckPerms не найден)");
		});
		ServerPlayConnectionEvents.JOIN.register((handler, sender, s) -> AxiomPerms.invalidate(handler.player.getUUID()));
		ServerPlayConnectionEvents.DISCONNECT.register((handler, s) -> AxiomPerms.forget(handler.player.getUUID()));
		ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((p, from, to) -> AxiomPerms.invalidate(p.getUUID()));
	}

	private static void registerInvRestoreCache(ThreadsConfig c) {
		boolean on = c.stages().cheap().invRestoreCache();
		boolean modLoaded = FabricLoader.getInstance().isModLoaded("invrestore");
		pw.rozb.mc.threads.save.InvRestoreCache.configure(on, modLoaded);
		if (!on || !modLoaded) return;
		ServerLifecycleEvents.SERVER_STARTED.register(s -> {
			if (pw.rozb.mc.threads.save.InvRestoreCache.mark() == pw.rozb.mc.threads.save.InvRestoreCache.Mark.PENDING) {
				try {
					Class.forName("eu.pb4.playerdata.api.storage.NbtCodecDataStorage");
				} catch (ClassNotFoundException | LinkageError e) {
					LOG.warn("Кэш InvRestore: класс NbtCodecDataStorage не загрузился ({})", e.toString());
				}
				if (pw.rozb.mc.threads.save.InvRestoreCache.mark() == pw.rozb.mc.threads.save.InvRestoreCache.Mark.PENDING) {
					pw.rozb.mc.threads.save.InvRestoreCache.mixinApplied(false);
				}
			}
			if (pw.rozb.mc.threads.save.InvRestoreCache.mark() == pw.rozb.mc.threads.save.InvRestoreCache.Mark.APPLIED
					&& pw.rozb.mc.threads.save.InvRestoreCache.initRuntime()) {
				ThreadsLog.detail(LOG, "Кэш InvRestore: миксин применился — пропуск неизменённых сохранений, сжатый кэш NBT (до 32 МиБ) и фоновая запись");
			} else {
				LOG.warn("Кэш InvRestore: не активирован ({}); сохранение идёт прежним путём",
					pw.rozb.mc.threads.save.InvRestoreCache.mark().ru());
			}
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(s -> pw.rozb.mc.threads.save.InvRestoreCache.flushAndShutdown());
	}

	private static void registerLedgerOptim(ThreadsConfig c) {
		boolean on = c.stages().cheap().ledgerFastLog();
		boolean modLoaded = FabricLoader.getInstance().isModLoaded("ledger");
		pw.rozb.mc.threads.ledger.LedgerOptim.configure(on, modLoaded);
		if (!on || !modLoaded) return;
		ServerLifecycleEvents.SERVER_STARTED.register(s -> {
			if (pw.rozb.mc.threads.ledger.LedgerOptim.mark() == pw.rozb.mc.threads.ledger.LedgerOptim.Mark.PENDING) {
				try {
					Class.forName("com.github.quiltservertools.ledger.utility.NbtUtils");
				} catch (ClassNotFoundException | LinkageError e) {
					LOG.warn("Кэш Ledger: класс NbtUtils не загрузился ({})", e.toString());
				}
				if (pw.rozb.mc.threads.ledger.LedgerOptim.mark() == pw.rozb.mc.threads.ledger.LedgerOptim.Mark.PENDING) {
					pw.rozb.mc.threads.ledger.LedgerOptim.mixinApplied(false);
				}
			}
			if (pw.rozb.mc.threads.ledger.LedgerOptim.mark() == pw.rozb.mc.threads.ledger.LedgerOptim.Mark.APPLIED) {
				boolean ok = pw.rozb.mc.threads.ledger.LedgerOptim.initRuntime();
				ThreadsLog.detail(LOG, "Кэш Ledger: миксины применились — кэш BlockState, ранний blacklist ({}) и PRAGMA SQLite ({})",
					ok ? "включён" : "недоступен",
					pw.rozb.mc.threads.ledger.LedgerOptim.snapshot().sqliteTuned() ? "включены" : "без изменений");
			} else {
				LOG.warn("Кэш Ledger: не активирован ({}); Ledger работает без правок",
					pw.rozb.mc.threads.ledger.LedgerOptim.mark().ru());
			}
		});
	}

	/**
	 * Отладочный режим с отправкой на наш сервер ({@code debugReport}, документацию проекта; включён по
	 * умолчанию): выключен ({@code "enabled": false}) — ни потока, ни обработчиков, ни сети. Включён —
	 * статическая часть (версии, моды, конфиг, железо, флаги JVM, признак режима «только статистика»), часы тика, число
	 * сущностей и игроков на конце тика, brand сервера при запуске и раз в промежуток сводки (MOTD не отправляется:
	 * там бывают название и адрес сервера), финальная пачка при остановке. Всё — через события Fabric API, без
	 * миксинов: так же и в режиме «только статистика».
	 */
	private static void registerDebugReport(ThreadsConfig c, String version) {
		ThreadsConfig.DebugReport cfg = c.debugReport();
		if (!cfg.active()) return;
		FabricLoader fl = FabricLoader.getInstance();
		java.util.function.Function<String, String> ver = id -> fl.getModContainer(id)
			.map(m -> m.getMetadata().getVersion().getFriendlyString()).orElse("");
		List<DebugStatic.Mod> mods = new ArrayList<>();
		for (net.fabricmc.loader.api.ModContainer m : fl.getAllMods()) {
			// только моды верхнего уровня: вложенные jar (модули Fabric API и библиотеки) — шум
			if (m.getContainingMod().isPresent()) continue;
			mods.add(new DebugStatic.Mod(m.getMetadata().getId(), m.getMetadata().getVersion().getFriendlyString()));
		}
		mods.sort(java.util.Comparator.comparing(DebugStatic.Mod::id));
		DebugStatic.Base base = DebugStatic.base(version, ver.apply("minecraft"), ver.apply("fabricloader"),
			ver.apply("fabric-api"), mods, c.toJson(), c.statsOnly());
		DebugReporter.start(cfg, c.violationMode().id(), base, version, LOG);
		DebugReporter.stallContext(() -> SpreadSave.inAutoSave() ? "autoSave" : null);
		ServerTickEvents.START_SERVER_TICK.register(s -> DebugReporter.tickStart());
		ServerTickEvents.END_SERVER_TICK.register(s -> {
			DebugReporter.counts(tickedEntities(s), s.getPlayerCount());
			if (DebugReporter.tickEnd()) DebugReporter.serverInfo(s.getServerModName());
		});
		ServerLifecycleEvents.SERVER_STARTED.register(s -> {
			DebugReporter.entityNames(t -> t instanceof net.minecraft.world.entity.EntityType<?> type
				? net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(type).toString() : String.valueOf(t));
			DebugReporter.serverInfo(s.getServerModName(), activeStages(c));
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(s -> DebugReporter.stop());
		LOG.info("Отладочная отправка включена (debugReport): сервер «{}», пачка раз в {} с на {}; "
			+ "без ников, UUID, IP и MOTD; выключить — \"debugReport\": "
			+ "{\"enabled\": false} в config/rozb_threads/config.json{}", cfg.serverName(), cfg.periodSeconds(),
			cfg.endpoint(), cfg.includeProfile() ? "; includeProfile зарезервирован — профиль spark не отправляется" : "");
	}

	/** Фактическое состояние этапов после старта сервера (с учётом statsOnly, VMP, конфликтов и применившихся миксинов). */
	private static Map<String, Boolean> activeStages(ThreadsConfig c) {
		Map<String, Boolean> m = new LinkedHashMap<>();
		boolean vmp = FabricLoader.getInstance().isModLoaded(VmpFixes.VMP_MOD_ID);
		boolean active = !c.statsOnly();
		boolean entities = active && AreaGate.entities();
		boolean tracker = active && c.stages().tracker() && vmp && TrackerGate.mixinProblem().isEmpty();
		boolean spread = active && c.autosave().spread()
			&& SpreadSave.Host.class.isAssignableFrom(net.minecraft.server.level.ChunkMap.class)
			&& SpreadSave.ServerHook.class.isAssignableFrom(net.minecraft.server.MinecraftServer.class);
		boolean spreadEnt = spread && c.autosave().spreadEntities()
			&& SpreadSave.EntityHost.class.isAssignableFrom(net.minecraft.world.level.entity.PersistentEntitySectionManager.class);
		boolean spreadPl = spread && c.autosave().spreadPlayers()
			&& SpreadSave.PlayerHost.class.isAssignableFrom(net.minecraft.server.players.PlayerList.class);
		m.put("entities", entities);
		m.put("chunks", entities);
		m.put("tracker", tracker);
		m.put("autosaveSpread", spread);
		m.put("autosaveSpreadEntities", spreadEnt);
		m.put("autosaveSpreadPlayers", spreadPl);
		m.put("autosaveAsyncFiles", active && c.autosave().asyncFiles() && AsyncSave.active());
		m.put("invRestoreCache", active && c.stages().cheap().invRestoreCache()
			&& pw.rozb.mc.threads.save.InvRestoreCache.active());
		m.put("ledgerFastLog", active && c.stages().cheap().ledgerFastLog()
			&& pw.rozb.mc.threads.ledger.LedgerOptim.active());
		m.put("vmp", vmp);
		return m;
	}

	/** Ванильный порог {@code ServerLevel.EMPTY_TIME_NO_TICK}: столько тиков без игроков и тикетов — и сущности мира не тикаются. */
	private static final int EMPTY_TIME_NO_TICK = 300;
	private static boolean entityCountBroken;

	/**
	 * Сущностей в списках тика миров, где сущности в этом тике тикались ({@code emptyTime} меньше порога — то же
	 * условие, что у ванильного {@code ServerLevel.tick}): ровно столько обходит {@code EntityTickList.forEach} — и
	 * ваниль, и фаза областей. Только чтение полей (виденер), главный поток на конце тика сервера. Поле не читается
	 * (другой мод переписал мир) — один WARN, дальше 0.
	 */
	static int tickedEntities(net.minecraft.server.MinecraftServer s) {
		if (entityCountBroken) return 0;
		try {
			int n = 0;
			for (net.minecraft.server.level.ServerLevel l : s.getAllLevels()) {
				if (l.emptyTime < EMPTY_TIME_NO_TICK) n += l.entityTickList.active.size();
			}
			return n;
		} catch (RuntimeException | LinkageError e) {
			entityCountBroken = true;
			LOG.warn("Отладочная отправка: число сущностей не читается ({}), в сводках дальше 0", e.toString());
			return 0;
		}
	}

	/**
	 * Исправления VMP ({@code fixes.*}): к запуску сервера загрузчик миксинов уже прошёл {@code ChunkMap} — отметка не
	 * поставлена, значит обработчик не встал (миксин пропущен с ошибкой выше в логе); одна строка в лог о состоянии.
	 */
	private static void registerVmpFixes(ThreadsConfig c) {
		ServerLifecycleEvents.SERVER_STARTED.register(s -> {
			if (c.fixes().vmpFarSync()) {
				// NearbyEntityTracking грузится вместе с ChunkMap первого мира — к запуску сервера отметка уже стоит
				if (VmpFixes.farSyncMark() == VmpFixes.Mark.PENDING) VmpFixes.farSyncApplied(false);
				VmpFixes.Mark f = VmpFixes.farSyncMark();
				if (f == VmpFixes.Mark.APPLIED) {
					ThreadsLog.detail(LOG, "Исправление vmpFarSync: включено — сущности вне зоны симуляции со зрителями досылают "
						+ "позицию");
				} else if (f == VmpFixes.Mark.ABSENT) {
					ThreadsLog.detail(LOG, "Исправление vmpFarSync: {}", f.ru());
				} else {
					LOG.warn("Исправление vmpFarSync: включено в конфиге, но {}", f.ru());
				}
			}
			if (c.fixes().vmpTicketLevels()) {
				if (VmpFixes.ticketLevelsMark() == VmpFixes.Mark.PENDING) VmpFixes.ticketLevelsApplied(VmpFixes.Mark.NOT_APPLIED, "");
				VmpFixes.Mark t = VmpFixes.ticketLevelsMark();
				if (t == VmpFixes.Mark.APPLIED) {
					ThreadsLog.detail(LOG, "Исправление vmpTicketLevels: включено, миксин применился — неизменённые тикеты пропускаются до C2ME");
				} else if (t == VmpFixes.Mark.ABSENT) {
					ThreadsLog.detail(LOG, "Исправление vmpTicketLevels: {}", VmpFixes.ticketLevelsDetail().isEmpty()
						? "не нужно (нет VMP+C2ME)" : VmpFixes.ticketLevelsDetail());
				} else {
					LOG.warn("Исправление vmpTicketLevels: включено в конфиге, но {}", t.ru());
				}
			}
			List<String> foreignTouches = ForeignMixinGuards.diagnosticTouches();
			if (!foreignTouches.isEmpty()) {
				LOG.warn("Наблюдатель чужих миксинов: непроверенные миксины в критических методах ({}): {}",
					foreignTouches.size(), String.join("; ", foreignTouches));
			}
			if (!c.fixes().vmpGhostViewers()) return;
			if (VmpFixes.ghostViewersMark() == VmpFixes.Mark.PENDING) VmpFixes.ghostViewersApplied(false);
			VmpFixes.Mark m = VmpFixes.ghostViewersMark();
			if (m == VmpFixes.Mark.APPLIED) {
				ThreadsLog.detail(LOG, "Исправление vmpGhostViewers: включено, миксин применился — уходящий игрок снимается со всех трекеров");
			} else if (m == VmpFixes.Mark.ABSENT) {
				ThreadsLog.detail(LOG, "Исправление vmpGhostViewers: {}", m.ru());
			} else {
				LOG.warn("Исправление vmpGhostViewers: включено в конфиге, но {}", m.ru());
			}
		});
	}

	/**
	 * Автосохранение со сроком ({@code autosave.spread}): порции прохода — в конце каждого тика сервера; к
	 * запуску сервера — проверка, что оба миксина встали (иначе сохранение просто остаётся ванильным).
	 */
	private static void registerSpreadSave(ThreadsConfig c) {
		SpreadSave.configure(c.autosave());
		AsyncSave.configure(!c.statsOnly() && c.autosave().asyncFiles());
		if (!c.statsOnly() && c.autosave().asyncFiles()) {
			ServerLifecycleEvents.SERVER_STARTED.register(s -> {
				boolean serverHook = SpreadSave.ServerHook.class.isAssignableFrom(net.minecraft.server.MinecraftServer.class);
				boolean playerHook = AsyncSave.PlayerDataHook.class.isAssignableFrom(net.minecraft.world.level.storage.PlayerDataStorage.class);
				boolean levelHook = AsyncSave.LevelStorageHook.class.isAssignableFrom(net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess.class);
				boolean ok = serverHook && playerHook && levelHook;
				AsyncSave.onServerStarted(ok);
				if (ok) {
					ThreadsLog.detail(LOG, "Фоновая запись автосохранения (autosave.asyncFiles): включена — сжатие GZIP и замена "
						+ "файлов игроков и level.dat идут в отдельном I/O-потоке с барьерами перед загрузкой и остановкой");
				} else {
					LOG.warn("Фоновая запись автосохранения (autosave.asyncFiles): не встал миксин ({}{}{}); запись остаётся синхронной",
						serverHook ? "" : "MinecraftServer ",
						playerHook ? "" : "PlayerDataStorage ",
						levelHook ? "" : "LevelStorageAccess");
				}
			});
			ServerLifecycleEvents.SERVER_STOPPED.register(s -> AsyncSave.shutdown());
		}
		if (!c.autosave().spread()) return;
		ServerTickEvents.END_SERVER_TICK.register(SpreadSave::tick);
		ServerLifecycleEvents.SERVER_STARTED.register(s -> {
			boolean chunkMap = SpreadSave.Host.class.isAssignableFrom(net.minecraft.server.level.ChunkMap.class);
			boolean server = SpreadSave.ServerHook.class.isAssignableFrom(net.minecraft.server.MinecraftServer.class);
			boolean entHost = !c.autosave().spreadEntities()
				|| SpreadSave.EntityHost.class.isAssignableFrom(net.minecraft.world.level.entity.PersistentEntitySectionManager.class);
			boolean plHost = !c.autosave().spreadPlayers()
				|| SpreadSave.PlayerHost.class.isAssignableFrom(net.minecraft.server.players.PlayerList.class);
			if (chunkMap && server) {
				ThreadsLog.detail(LOG, "Автосохранение со сроком: включено — изменённые чанки и их POI{}, {}{} пишутся за {} с после "
					+ "планового автосохранения (увеличивает окно возможной потери при аварийном падении на {} с); "
					+ "/save-all, выход игрока и остановка — по ванили",
					"",
					c.autosave().spreadEntities() && entHost ? "чанки сущностей" : "сущности по ванили",
					c.autosave().spreadPlayers() && plHost ? ", данные игроков" : "",
					c.autosave().spreadSeconds(), c.autosave().spreadSeconds());
				if (!entHost) LOG.warn("Автосохранение со сроком: не встал миксин PersistentEntitySectionManager — сущности сохраняются по ванили");
				if (!plHost) LOG.warn("Автосохранение со сроком: не встал миксин PlayerList — игроки сохраняются по ванили");
			} else {
				LOG.warn("Автосохранение со сроком: включено в конфиге, но не встал миксин {} (ошибка выше в логе?); "
					+ "автосохранение ванильное", chunkMap ? "MinecraftServer.autoSave"
					: server ? "ChunkMap.saveAllChunks" : "ChunkMap.saveAllChunks и MinecraftServer.autoSave");
			}
		});
	}

	private static final Pattern DUMP_LABEL = Pattern.compile("[a-zA-Z0-9_-]{1,32}");

	/**
	 * {@code /threads tracker check} — проверка инвариантов фазы трекера прямо сейчас; {@code /threads tracker dump
	 * <метка>} — «кто кого видит» по {@code seenBy} в {@code config/rozb_threads/tracker-dump-<метка>.txt} (сверка
	 * сценария с выключателем этапа и без; работает и при выключенном этапе).
	 */
	private static LiteralArgumentBuilder<CommandSourceStack> trackerCommand() {
		return Commands.literal("tracker")
			.then(Commands.literal("check").executes(ctx -> {
				String text = String.join("\n", TrackerRuntime.checkNow());
				ctx.getSource().sendSuccess(() -> Component.literal(text), false);
				return 1;
			}))
			.then(Commands.literal("dump").then(Commands.argument("label", StringArgumentType.word()).executes(ctx -> {
				String label = StringArgumentType.getString(ctx, "label");
				if (!DUMP_LABEL.matcher(label).matches()) {
					ctx.getSource().sendFailure(Component.literal("Метка — латиница, цифры, «_» и «-», до 32 знаков"));
					return 0;
				}
				try {
					TrackerDump.Result r = TrackerDump.write(ctx.getSource().getServer(),
						FabricLoader.getInstance().getConfigDir().resolve("rozb_threads"), label);
					ctx.getSource().sendSuccess(() -> Component.literal("Трекер: игроков " + r.players() + ", пар " + r.pairs()
						+ " → " + r.file().getFileName()), false);
					return 1;
				} catch (Exception e) {
					ctx.getSource().sendFailure(Component.literal("Не удалось записать: " + e));
					return 0;
				}
			})));
	}

	private static void broadcastSerialChange(net.minecraft.server.MinecraftServer server, String prev, String why) {
		var list = server.getPlayerList();
		if (list == null) return;
		Component msg = why != null
			? Component.literal("[rozb-threads] ").withStyle(ChatFormatting.GOLD)
				.append(Component.literal("Мир перешёл в один поток вместо многопотока (" + why + ")").withStyle(ChatFormatting.YELLOW))
			: Component.literal("[rozb-threads] ").withStyle(ChatFormatting.GOLD)
				.append(Component.literal("Многопоток снова работает (отключено: " + prev + ")").withStyle(ChatFormatting.GREEN));
		for (var player : list.getPlayers()) player.sendSystemMessage(msg);
	}

	/** Исключение в плановой задаче молча остановило бы все следующие запуски — глотаем и пишем в лог. */
	private static void refreshSafely() {
		try {
			AxiomPerms.prune();
			ThreadsState.refresh();
		} catch (RuntimeException | LinkageError e) {
			if (refreshWarnCount < 3) {
				refreshWarnCount++;
				LOG.warn("Не удалось обновить сводку: {}{}", e.toString(),
					refreshWarnCount == 3 ? " (дальше такие ошибки не пишутся)" : "");
			}
		}
	}
}
