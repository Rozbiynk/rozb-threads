package pw.rozb.mc.threads.save;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Util;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pw.rozb.mc.threads.ThreadsConfig;
import pw.rozb.mc.threads.ThreadsLog;
import pw.rozb.mc.threads.debugreport.DebugReporter;

import java.util.concurrent.TimeUnit;

/**
 * Плановое автосохранение со сроком (документацию проекта «Автосохранение»). Ванильное
 * автосохранение раз в 5 минут пишет все изменённые чанки одним тиком ({@code ChunkMap.saveAllChunks(false)}); здесь
 * тот же набор запоминается в момент автосохранения и пишется тем же ванильным {@code saveChunkIfNeeded} порциями в
 * конце тиков сервера, равномерно за срок ({@link SpreadSchedule}).
 *
 * <p>Растягивается только плановое автосохранение ({@code MinecraftServer.autoSave} при идущих тиках). Засыпание пустого
 * сервера (тоже {@code autoSave}, но после него тиков нет), {@code /save-all} (с {@code flush} и без), остановка,
 * сохранение при выгрузке чанка, сущности ({@code entityManager.autoSave} в {@code ServerLevel.save}), {@code level.dat}
 * и данные мира — по ванили. POI каждого чанка сбрасываются прямо перед записью этого чанка в порции прохода, как в
 * ванильном {@code save}. Любое нерастянутое сохранение чанков мира покрывает и его недописанный проход — проход
 * снимается.
 *
 * <p>Всё — на главном потоке: набор снимается внутри {@code autoSave} (после {@code tickChildren}), порции — в
 * {@code END_SERVER_TICK}; фаза областей к этому моменту закончена ({@code AreaPhase.run} ждёт барьера внутри тика
 * мира), потоков областей в работе нет.
 */
public final class SpreadSave {
	private static final Logger LOG = LoggerFactory.getLogger("rozb-threads");
	/** Бюджет порций на тик (все миры вместе). Средняя порция на живом — около миллисекунды (0,5–0,8 с за 30 с). */
	public static final long TICK_BUDGET_NANOS = TimeUnit.MILLISECONDS.toNanos(10);
	/** Не чаще одного предупреждения об опоздании за этот срок; пропущенные считаются и называются в следующем. */
	static final long WARN_PERIOD_NANOS = TimeUnit.MINUTES.toNanos(30);

	/** Проход со сроком одного {@code ChunkMap}; навешивает {@code AutosaveChunkMapMixin}. */
	public interface Host {
		/**
		 * Порция прохода: взять положенное по расписанию на {@code nowNanos}, не выходя за {@code budgetEndNanos} (со
		 * сроком — всё оставшееся, без бюджета). Прохода нет — ничего.
		 */
		void rozbThreads$spreadStep(long nowNanos, long budgetEndNanos);
	}

	/** Проход со сроком одного {@code PersistentEntitySectionManager}; навешивает {@code AutosaveEntityManagerMixin}. */
	public interface EntityHost {
		void rozbThreads$spreadEntitiesStep(ServerLevel level, long nowNanos, long budgetEndNanos);
	}

	/** Проход со сроком одного {@code PlayerList}; навешивает {@code AutosavePlayerListMixin}. */
	public interface PlayerHost {
		void rozbThreads$spreadPlayersStep(MinecraftServer server, long nowNanos, long budgetEndNanos);
	}

	/** Отметка, что миксин {@code MinecraftServer.autoSave} встал ({@code AutosaveServerMixin}). */
	public interface ServerHook {
	}

	private static volatile boolean enabled, spreadEntities, spreadPlayers;
	/** Идёт {@code MinecraftServer.autoSave}; читает и фоновый поток {@code DebugReporter.checkStall}. */
	private static volatile boolean inAutoSave;
	private static long durationNanos = TimeUnit.SECONDS.toNanos(ThreadsConfig.Autosave.SECONDS_DEFAULT);
	/** Идёт плановое автосохранение; только главный поток. */
	private static boolean planned;
	/** Замер текущего {@code autoSave} на главном потоке: старт, вид и вклад каждого этапа. */
	private static long autoSaveStartNanos;
	private static boolean autoSavePlanned;
	private static long playersNanos;
	private static long levelDataNanos;
	private static long chunkSaveNanos;
	private static long spreadStartNanos;
	private static long entitiesNanos;
	private static long worldDataNanos;
	private static long savedDataNanos;
	private static long scoreboardNanos;
	private static long diskCheckNanos;
	private static int spreadStartChunks;
	private static int spreadEntitiesChunks;
	private static int spreadPlayersCount;
	private static int spreadStartWorlds;
	private static long lastWarn;
	private static boolean warned;
	private static int suppressed;

	private SpreadSave() {
	}

	public static void configure(ThreadsConfig.Autosave c) {
		enabled = c.spread();
		spreadEntities = c.spreadEntities();
		spreadPlayers = c.spreadPlayers();
		durationNanos = TimeUnit.SECONDS.toNanos(c.spreadSeconds());
	}

	public static boolean enabled() {
		return enabled;
	}

	public static long durationNanos() {
		return durationNanos;
	}

	/** Ставит {@code AutosaveServerMixin} вокруг {@code autoSave}: {@code true} — плановое, растягивается. */
	public static void planned(boolean on) {
		planned = on;
	}

	/** Сейчас главный поток внутри {@code MinecraftServer.autoSave}. */
	public static boolean inAutoSave() {
		return inAutoSave;
	}

	/** Начало {@code MinecraftServer.autoSave}: помечает плановое сохранение и запускает замер для отладочной отправки. */
	public static void beginAutoSave(boolean plannedSave) {
		planned = plannedSave;
		autoSavePlanned = plannedSave;
		autoSaveStartNanos = Util.getNanos();
		playersNanos = 0;
		levelDataNanos = 0;
		chunkSaveNanos = 0;
		spreadStartNanos = 0;
		entitiesNanos = 0;
		worldDataNanos = 0;
		savedDataNanos = 0;
		scoreboardNanos = 0;
		diskCheckNanos = 0;
		spreadStartChunks = 0;
		spreadEntitiesChunks = 0;
		spreadPlayersCount = 0;
		spreadStartWorlds = 0;
		inAutoSave = true;
	}

	public static void addPlayersNanos(long nanos) {
		playersNanos += Math.max(0L, nanos);
	}

	public static void addLevelDataNanos(long nanos) {
		levelDataNanos += Math.max(0L, nanos);
	}

	public static void addChunkSaveNanos(long nanos) {
		chunkSaveNanos += Math.max(0L, nanos);
	}

	public static void addEntitiesNanos(long nanos) {
		entitiesNanos += Math.max(0L, nanos);
	}

	public static void addWorldDataNanos(long nanos) {
		worldDataNanos += Math.max(0L, nanos);
	}

	public static void addSavedDataNanos(long nanos) {
		savedDataNanos += Math.max(0L, nanos);
	}

	public static void addScoreboardNanos(long nanos) {
		scoreboardNanos += Math.max(0L, nanos);
	}

	public static void addDiskCheckNanos(long nanos) {
		diskCheckNanos += Math.max(0L, nanos);
	}

	/** Конец {@code MinecraftServer.autoSave}: снимает флаги и передаёт расклад времени в {@code DebugReporter}. */
	public static void endAutoSave() {
		planned = false;
		inAutoSave = false;
		long totalNanos = Math.max(0L, Util.getNanos() - autoSaveStartNanos);
		DebugReporter.autosave(formatAutoSave(autoSavePlanned, totalNanos, playersNanos, levelDataNanos, chunkSaveNanos,
			spreadStartNanos, entitiesNanos, worldDataNanos, savedDataNanos, scoreboardNanos, diskCheckNanos,
			spreadStartChunks, spreadEntitiesChunks, spreadPlayersCount, spreadStartWorlds));
	}

	static String formatAutoSave(boolean plannedSave, long totalNanos, long playersNanos, long levelDataNanos,
			long chunkSaveNanos, long startSpreadNanos, long entitiesNanos, long worldDataNanos, long savedDataNanos,
			long scoreboardNanos, long diskCheckNanos, int chunks, int entityChunks, int playersCount, int worlds) {
		long totalMs = Math.round(totalNanos / 1_000_000.0);
		long playersMs = Math.round(playersNanos / 1_000_000.0);
		long levelDataMs = Math.round(levelDataNanos / 1_000_000.0);
		long chunksMs = Math.round(chunkSaveNanos / 1_000_000.0);
		long startMs = Math.round(startSpreadNanos / 1_000_000.0);
		long entitiesMs = Math.round(entitiesNanos / 1_000_000.0);
		long worldDataMs = Math.round(worldDataNanos / 1_000_000.0);
		long savedDataMs = Math.round(savedDataNanos / 1_000_000.0);
		long scoreboardMs = Math.round(scoreboardNanos / 1_000_000.0);
		long diskCheckMs = Math.round(diskCheckNanos / 1_000_000.0);
		long otherMs = Math.max(0L, totalMs - playersMs - levelDataMs - chunksMs - entitiesMs
			- worldDataMs - savedDataMs - scoreboardMs - diskCheckMs);
		String prefix = plannedSave ? "плановое" : "неплановое";
		return prefix + ": всего " + totalMs + " мс (players " + playersMs + ", levelData " + levelDataMs
			+ ", chunks " + chunksMs + " [startSpread " + startMs + "], entities " + entitiesMs
			+ ", worldData " + worldDataMs + ", savedData " + savedDataMs
			+ ", scoreboard " + scoreboardMs + ", diskCheck " + diskCheckMs
			+ ", other " + otherMs + "; чанков " + chunks + ", энтити-чанков " + entityChunks
			+ ", игроков " + playersCount + ", миров " + worlds + ")";
	}

	/** Сейчас идёт плановое автосохранение и проход со сроком включён (зовёт главный поток). */
	public static boolean plannedNow() {
		return enabled && planned;
	}

	/** Сейчас идёт плановое автосохранение и включена растяжка сущностей (зовёт главный поток). */
	public static boolean plannedEntitiesNow() {
		return enabled && spreadEntities && planned;
	}

	/** Сейчас идёт плановое автосохранение и включена растяжка игроков (зовёт главный поток). */
	public static boolean plannedPlayersNow() {
		return enabled && spreadPlayers && planned;
	}

	/** Конец тика сервера: порции проходов чанков, сущностей и игроков с общим бюджетом. */
	public static void tick(MinecraftServer server) {
		if (!enabled) return;
		long now = Util.getNanos();
		long budgetEnd = now + TICK_BUDGET_NANOS;
		for (ServerLevel level : server.getAllLevels()) {
			if (level.getChunkSource().chunkMap instanceof Host h) h.rozbThreads$spreadStep(now, budgetEnd);
		}
		if (spreadEntities) {
			for (ServerLevel level : server.getAllLevels()) {
				if (level.entityManager instanceof EntityHost eh) eh.rozbThreads$spreadEntitiesStep(level, now, budgetEnd);
			}
		}
		if (spreadPlayers && server.getPlayerList() instanceof PlayerHost ph) {
			ph.rozbThreads$spreadPlayersStep(server, now, budgetEnd);
		}
	}

	/** Проход мира начат (или к недописанному добавлены чанки нового автосохранения). */
	public static void started(ServerLevel level, int chunks, int added, int pending, long startNanos) {
		spreadStartNanos += Math.max(0L, startNanos);
		spreadStartChunks += chunks;
		spreadStartWorlds++;
		LOG.debug("Автосохранение со сроком: мир {} — {} изменённых чанков{}, срок {} с", level.dimension().identifier(),
			chunks, added == chunks ? "" : " (новых в недописанном проходе " + added + ", всего ждут " + pending + ")",
			TimeUnit.NANOSECONDS.toSeconds(durationNanos));
	}

	/** Проход мира дописан. */
	public static void finished(ServerLevel level, SpreadSchedule s, int saved, long nowNanos) {
		ThreadsLog.detail(LOG, "Автосохранение со сроком: мир {} — {} чанков в наборе, записано {} за {} с{}", level.dimension().identifier(),
			s.added(), saved, seconds(nowNanos - s.start()),
			s.pausedNanos() > 0 ? " (из них " + seconds(s.pausedNanos()) + " с запись была выключена /save-off)" : "");
	}

	/** Запись мира выключена ({@code /save-off}) посреди прохода: проход стоит, срок не идёт. */
	public static void paused(ServerLevel level, int left) {
		LOG.debug("Автосохранение со сроком: мир {} — запись выключена (/save-off), {} чанков прохода ждут /save-on",
			level.dimension().identifier(), left);
	}

	/** Запись снова включена: проход продолжается, срок сдвинут на паузу. */
	public static void resumed(ServerLevel level, long pauseNanos, int left) {
		LOG.debug("Автосохранение со сроком: мир {} — запись включена после {} с паузы, {} чанков дописываются в остаток срока",
			level.dimension().identifier(), seconds(pauseNanos), left);
	}

	private static String seconds(long nanos) {
		return String.format(java.util.Locale.ROOT, "%.1f", nanos / 1e9);
	}

	/** Проход снят: нерастянутое сохранение (остановка, /save-all, засыпание) записало всё само. */
	public static void superseded(ServerLevel level, int left) {
		LOG.debug("Автосохранение со сроком: мир {} — {} недописанных чанков записало полное сохранение",
			level.dimension().identifier(), left);
	}

	/** Срок вышел, а сверх последней порции осталось {@code late} чанков: пишутся разом. Не чаще раза в полчаса. */
	public static void late(ServerLevel level, int late, int left) {
		DebugReporter.autosave("опоздание прохода: " + level.dimension().identifier() + " — осталось " + left
			+ " чанков (сверх расписания " + late + ")");
		warnLate("мир " + level.dimension().identifier(), left + " чанков", late);
	}

	// ---- сущности (PersistentEntitySectionManager) ----

	public static void entitiesStarted(int chunks, int added, int pending) {
		spreadEntitiesChunks += chunks;
		LOG.debug("Автосохранение со сроком (сущности): {} чанков{}, срок {} с", chunks,
			added == chunks ? "" : " (новых в недописанном проходе " + added + ", всего ждут " + pending + ")",
			TimeUnit.NANOSECONDS.toSeconds(durationNanos));
	}

	public static void entitiesFinished(ServerLevel level, SpreadSchedule s, int saved, long nowNanos) {
		ThreadsLog.detail(LOG, "Автосохранение со сроком (сущности): мир {} — {} чанков в наборе, записано {} за {} с{}",
			level.dimension().identifier(), s.added(), saved, seconds(nowNanos - s.start()),
			s.pausedNanos() > 0 ? " (из них " + seconds(s.pausedNanos()) + " с запись была выключена /save-off)" : "");
	}

	public static void entitiesPaused(ServerLevel level, int left) {
		LOG.debug("Автосохранение со сроком (сущности): мир {} — запись выключена (/save-off), {} чанков ждут /save-on",
			level.dimension().identifier(), left);
	}

	public static void entitiesResumed(ServerLevel level, long pauseNanos, int left) {
		LOG.debug("Автосохранение со сроком (сущности): мир {} — запись включена после {} с паузы, {} чанков дописываются",
			level.dimension().identifier(), seconds(pauseNanos), left);
	}

	public static void entitiesSuperseded(int left) {
		LOG.debug("Автосохранение со сроком (сущности): {} недописанных чанков записало полное сохранение", left);
	}

	public static void entitiesLate(ServerLevel level, int late, int left) {
		DebugReporter.autosave("опоздание сущностей: " + level.dimension().identifier() + " — осталось " + left
			+ " чанков (сверх расписания " + late + ")");
		warnLate("сущности мира " + level.dimension().identifier(), left + " чанков", late);
	}

	// ---- игроки (PlayerList) ----

	public static void playersStarted(int count, int added, int pending) {
		spreadPlayersCount += count;
		LOG.debug("Автосохранение со сроком (игроки): {} игроков{}, срок {} с", count,
			added == count ? "" : " (новых в недописанном проходе " + added + ", всего ждут " + pending + ")",
			TimeUnit.NANOSECONDS.toSeconds(durationNanos));
	}

	public static void playersFinished(SpreadPlayers s, int saved, long nowNanos) {
		ThreadsLog.detail(LOG, "Автосохранение со сроком (игроки): {} в наборе, записано {} за {} с{}",
			s.added(), saved, seconds(nowNanos - s.start()),
			s.pausedNanos() > 0 ? " (из них " + seconds(s.pausedNanos()) + " с запись была выключена /save-off)" : "");
	}

	public static void playersPaused(int left) {
		LOG.debug("Автосохранение со сроком (игроки): запись выключена (/save-off), {} игроков ждут /save-on", left);
	}

	public static void playersResumed(long pauseNanos, int left) {
		LOG.debug("Автосохранение со сроком (игроки): запись включена после {} с паузы, {} игроков дописываются",
			seconds(pauseNanos), left);
	}

	public static void playersSuperseded(int left) {
		LOG.debug("Автосохранение со сроком (игроки): {} недописанных игроков записало полное сохранение", left);
	}

	public static void playersLate(int late, int left) {
		DebugReporter.autosave("опоздание игроков: осталось " + left + " (сверх расписания " + late + ")");
		warnLate("игроки", left + " игроков", late);
	}

	private static void warnLate(String subject, String leftLabel, int late) {
		long now = Util.getNanos();
		if (warned && now - lastWarn < WARN_PERIOD_NANOS) {
			suppressed++;
			return;
		}
		int skipped = suppressed;
		warned = true;
		lastWarn = now;
		suppressed = 0;
		LOG.warn("Автосохранение со сроком: {} не успели за {} с — {} дописаны одним тиком (сверх расписания {}; "
			+ "тики шли медленно или не хватило бюджета {} мс на тик){}", subject,
			TimeUnit.NANOSECONDS.toSeconds(durationNanos), leftLabel, late, TimeUnit.NANOSECONDS.toMillis(TICK_BUDGET_NANOS),
			skipped > 0 ? "; ещё " + skipped + " таких случаев с прошлого предупреждения не записано" : "");
	}
}
