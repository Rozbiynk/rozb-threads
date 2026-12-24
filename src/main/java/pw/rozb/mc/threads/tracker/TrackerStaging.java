package pw.rozb.mc.threads.tracker;

import com.ishland.vmp.common.playerwatching.EntityTrackerExtension;
import com.ishland.vmp.mixins.access.IThreadedAnvilChunkStorage;
import com.ishland.vmp.mixins.access.IThreadedAnvilChunkStorageEntityTracker;
import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectListIterator;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import pw.rozb.mc.threads.mixin.tracker.TrackerNearbyAccess;
import pw.rozb.mc.threads.vmpfix.FarSyncCheck;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Staging одной фазы трекера (порт {@code tickStaging} VMP): выпуск отработавших трекеров в {@code areaMap},
 * параллельный расчёт секций и расхождений видимости, воспроизведение и тик в пуле с сохранением порядка VMP.
 */
final class TrackerStaging {
	/** Срок жизни трекера в staging VMP (тики). */
	private static final int STAGING_LIFETIME = 200;

	private final ServerLevel level;
	private final ChunkMap chunkMap;
	private final TrackerNearbyAccess acc;

	ChunkMap.TrackedEntity[] staged = new ChunkMap.TrackedEntity[64];
	boolean[] stChanged = new boolean[64], stInRange = new boolean[64], stMainOnly = new boolean[64], stTicked = new boolean[64];
	byte[] stPooled = new byte[64];
	private SectionPos[] stSection = new SectionPos[64];
	private int[][] stFlips = new int[64][];
	private int[] stFlipN = new int[64];
	int stagedN;
	private int prevStagedN;
	private List<ServerPlayer> worldPlayers = List.of();
	private ServerPlayer[] stPlayers = new ServerPlayer[16];
	private double[] stPlayerX = new double[16], stPlayerZ = new double[16];
	private int[] stPlayerView = new int[16];
	private ServerGamePacketListenerImpl[] stPlayerConn = new ServerGamePacketListenerImpl[16];
	private int stPlayerN;
	/** Секции всех трекеров посчитаны ({@link #position}): шаг 1 дошёл до барьера или считал главный поток. */
	boolean positioned;

	TrackerStaging(ServerLevel level, ChunkMap chunkMap, TrackerNearbyAccess acc) {
		this.level = level;
		this.chunkMap = chunkMap;
		this.acc = acc;
	}

	/**
	 * Начало {@code tickStaging} (главный): счётчик тиков VMP, выпуск отработавших 200 тиков в {@code areaMap};
	 * оставшиеся — в массив по порядку VMP. Трекеров не трогает; их секции считает {@link #position}.
	 */
	void release(TrackerCheck check, boolean checkBroken) {
		long now = acc.rozbThreads$ticks().incrementAndGet();
		ObjectLinkedOpenHashSet<?> st = acc.rozbThreads$stagingTrackers();
		for (ObjectListIterator<?> it = st.iterator(); it.hasNext(); ) {
			Object rec = it.next();
			if (now - VmpBridge.stagedTickAdded(rec) < STAGING_LIFETIME) break;
			it.remove();
			ChunkMap.TrackedEntity t = VmpBridge.stagedTracker(rec);
			acc.rozbThreads$addEntityTrackerAreaMap(t);
			if (!checkBroken) check.released(t);
		}
		worldPlayers = level.players();
		int np = worldPlayers.size();
		if (stPlayers.length < np) {
			int nc = Math.max(np, stPlayers.length * 2);
			stPlayers = new ServerPlayer[nc];
			stPlayerX = new double[nc];
			stPlayerZ = new double[nc];
			stPlayerView = new int[nc];
			stPlayerConn = new ServerGamePacketListenerImpl[nc];
		}
		stPlayerN = 0;
		IThreadedAnvilChunkStorage tacs = (IThreadedAnvilChunkStorage) chunkMap;
		for (ServerPlayer p : worldPlayers) {
			stPlayers[stPlayerN] = p;
			Vec3 pos = p.position();
			stPlayerX[stPlayerN] = pos.x;
			stPlayerZ[stPlayerN] = pos.z;
			stPlayerView[stPlayerN] = tacs.invokeGetViewDistance(p) * 16;
			stPlayerConn[stPlayerN] = p.connection;
			stPlayerN++;
		}
		int n = st.size();
		if (staged.length < n) {
			int c = Math.max(n, staged.length * 2);
			staged = Arrays.copyOf(staged, c);
			stChanged = Arrays.copyOf(stChanged, c);
			stInRange = Arrays.copyOf(stInRange, c);
			stMainOnly = Arrays.copyOf(stMainOnly, c);
			stTicked = Arrays.copyOf(stTicked, c);
			stPooled = Arrays.copyOf(stPooled, c);
			stSection = Arrays.copyOf(stSection, c);
			stFlips = Arrays.copyOf(stFlips, c);
			stFlipN = Arrays.copyOf(stFlipN, c);
		}
		int i = 0;
		for (Object rec : st) {
			ChunkMap.TrackedEntity t = VmpBridge.stagedTracker(rec);
			staged[i] = t;
			stMainOnly[i] = false;
			stPooled[i] = 0;
			stTicked[i] = false;
			stFlipN[i] = 0;
			i++;
		}
		if (i < prevStagedN) {
			Arrays.fill(staged, i, prevStagedN, null);
			Arrays.fill(stSection, i, prevStagedN, null);
		}
		stagedN = i;
		prevStagedN = i;
		positioned = false;
	}

	/** Новая секция трекера staging, сменилась ли она и в зоне ли тика сущностей её чанк (только чтение). */
	void position(int i, ChunkMap.DistanceManager dm) {
		ChunkMap.TrackedEntity t = staged[i];
		SectionPos was = ((IThreadedAnvilChunkStorageEntityTracker) t).getTrackedSection();
		SectionPos now = SectionPos.of(((TrackerSlot) t).rozbThreads$entity());
		stSection[i] = now;
		stChanged[i] = !Objects.equals(was, now);
		stInRange[i] = dm.inEntityTickingRange(ChunkPos.pack(now.x(), now.z()));
	}

	/** Тикать ли трекер staging — условие {@code tickStaging} VMP (+ {@code farSync}, если включён). */
	boolean tickDue(int i, boolean farSync) {
		if (stInRange[i]) return true;
		boolean far = farSync && FarSyncCheck.markIfDue(staged[i]);
		return far || stChanged[i];
	}

	/** Секции всех трекеров staging — на главном потоке (исходный путь без пула). */
	void positionAll(ChunkMap.DistanceManager dm) {
		for (int i = 0; i < stagedN; i++) position(i, dm);
		positioned = true;
	}

	/** Копия для исходного пути после отказа: те же трекеры, секции пересчитаны главным потоком в свои массивы. */
	TrackerStaging recounted(ChunkMap.DistanceManager dm) {
		TrackerStaging r = new TrackerStaging(level, chunkMap, acc);
		int c = Math.max(stagedN, 1);
		r.staged = Arrays.copyOf(staged, c);
		r.stChanged = new boolean[c];
		r.stInRange = new boolean[c];
		r.stMainOnly = new boolean[c];
		r.stSection = new SectionPos[c];
		r.stFlips = new int[c][];
		r.stFlipN = new int[c];
		r.stagedN = stagedN;
		r.worldPlayers = worldPlayers;
		r.positionAll(dm);
		return r;
	}

	void discardStaged() {
		if (prevStagedN == 0) return;
		Arrays.fill(staged, 0, prevStagedN, null);
		Arrays.fill(stSection, 0, prevStagedN, null);
		prevStagedN = stagedN = 0;
	}

	void forgetPlayers() {
		int n = Math.min(stPlayerN, stPlayers.length);
		Arrays.fill(stPlayers, 0, n, null);
		Arrays.fill(stPlayerConn, 0, n, null);
		stPlayerN = 0;
		worldPlayers = List.of();
	}

	/** Шаг 1, compute (рабочий, только чтение): у каких игроков мира видимость трекера staging разошлась с {@code seenBy}. */
	void compute(int i, boolean lazyMainOnly) {
		ChunkMap.TrackedEntity t = staged[i];
		TrackerSlot ts = (TrackerSlot) t;
		Entity e = ts.rozbThreads$entity();
		if (lazyMainOnly) stMainOnly[i] = TrackerRuntime.mainOnly(e);
		Set<?> seenBy = ts.rozbThreads$seenBy();
		boolean emptySeen = seenBy.isEmpty();
		int range = ((IThreadedAnvilChunkStorageEntityTracker) t).invokeGetMaxTrackDistance();
		Vec3 ep = e.position();
		double ex = ep.x, ez = ep.z;
		int[] out = stFlips[i];
		int n = 0;
		ServerPlayer[] ps = stPlayers;
		double[] pxArr = stPlayerX, pzArr = stPlayerZ;
		int[] pvArr = stPlayerView;
		ServerGamePacketListenerImpl[] pcArr = stPlayerConn;
		for (int p = 0, np = stPlayerN; p < np; p++) {
			ServerPlayer player = ps[p];
			if (player == e) continue;
			double dx = pxArr[p] - ex, dz = pzArr[p] - ez;
			double d = Math.min(range, pvArr[p]);
			boolean inDist = dx * dx + dz * dz <= d * d;
			if (!inDist) {
				if (emptySeen || !seenBy.contains(pcArr[p])) continue;
			} else {
				boolean vis = e.broadcastToPlayer(player);
				boolean have = !emptySeen && seenBy.contains(pcArr[p]);
				if (vis == have) continue;
			}
			if (out == null || n == out.length) out = out == null ? new int[4] : Arrays.copyOf(out, n * 2);
			out[n++] = p;
		}
		stFlips[i] = out;
		stFlipN[i] = n;
	}

	/** Расхождения трекера staging — {@code updatePlayer} по порядку игроков мира (остальные вызовы VMP пустые). */
	private void applyStagedFlips(int i) {
		ChunkMap.TrackedEntity t = staged[i];
		int[] f = stFlips[i];
		for (int k = 0, n = stFlipN[i]; k < n; k++) t.updatePlayer(stPlayers[f[k]]);
		stFlipN[i] = 0;
	}

	/** Режим compute (главный): циклы {@code tickStaging} в порядке VMP по расхождениям из шага 1. */
	int replay(boolean farSync) {
		int ticked = 0;
		for (int i = 0; i < stagedN; i++) {
			ChunkMap.TrackedEntity t = staged[i];
			if (stChanged[i]) {
				applyStagedFlips(i);
				((IThreadedAnvilChunkStorageEntityTracker) t).setTrackedSection(stSection[i]);
			}
			if (tickDue(i, farSync)) {
				((EntityTrackerExtension) t).tryTick();
				ticked++;
			}
		}
		for (int i = 0; i < stagedN; i++) applyStagedFlips(i);
		return ticked;
	}

	/** Режим compute с тиком в пуле: трекеры staging, оттикавшие в пуле, отправляют буфер в том же порядке VMP. */
	int replayPooled(boolean anyQuarantined, boolean farSync, int slotCount, SendBuffer sendBuf, SendBuffer.Sink sink) {
		int ticked = 0;
		for (int i = 0; i < stagedN; i++) {
			ChunkMap.TrackedEntity t = staged[i];
			if (anyQuarantined && TrackerRuntime.quarantined(t)) continue;
			if (stPooled[i] != 0) {
				int s = slotCount + i;
				if (!sendBuf.empty(s)) sendBuf.flush(s, t, sink);
				if (stTicked[i]) ticked++;
				continue;
			}
			if (stChanged[i]) {
				applyStagedFlips(i);
				((IThreadedAnvilChunkStorageEntityTracker) t).setTrackedSection(stSection[i]);
			}
			if (tickDue(i, farSync)) {
				((EntityTrackerExtension) t).tryTick();
				ticked++;
			}
		}
		for (int i = 0; i < stagedN; i++) {
			if (anyQuarantined && TrackerRuntime.quarantined(staged[i])) continue;
			applyStagedFlips(i);
		}
		return ticked;
	}

	/** Исходный путь staging после {@link #release}: оба цикла VMP с полным {@code updatePlayers}; {@code skip} — карантин. */
	void sequential(Predicate<ChunkMap.TrackedEntity> skip, boolean farSync) {
		for (int i = 0; i < stagedN; i++) {
			ChunkMap.TrackedEntity t = staged[i];
			if (skip != null && skip.test(t)) continue;
			if (stChanged[i]) {
				t.updatePlayers(worldPlayers);
				((IThreadedAnvilChunkStorageEntityTracker) t).setTrackedSection(stSection[i]);
			}
			if (tickDue(i, farSync)) ((EntityTrackerExtension) t).tryTick();
		}
		for (int i = 0; i < stagedN; i++) {
			if (skip == null || !skip.test(staged[i])) staged[i].updatePlayers(worldPlayers);
		}
	}
}
