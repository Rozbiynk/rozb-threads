package pw.rozb.mc.threads.area;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.NaturalSpawner;
import pw.rozb.mc.threads.ThreadsProps;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Состояния спавна областей по мирам и переиспользуемые буферы категорий для {@link AreaChunks}.
 */
final class AreaChunkSpawnState {
	/** Состояния спавна областей одного мира. Меняет только главный поток вне фазы; поток области берёт своё. */
	static final class LevelSpawn {
		NaturalSpawner.SpawnState global;
		Long2ObjectOpenHashMap<Object2IntOpenHashMap<MobCategory>> counts = new Long2ObjectOpenHashMap<>();
		final Long2ObjectOpenHashMap<NaturalSpawner.SpawnState> states = new Long2ObjectOpenHashMap<>();
		final int[] globalAdded = new int[MobCategory.values().length];

		void reset(NaturalSpawner.SpawnState global, Long2ObjectOpenHashMap<Object2IntOpenHashMap<MobCategory>> counts) {
			this.global = global;
			this.counts = counts;
			this.states.clear();
			Arrays.fill(this.globalAdded, 0);
		}

		NaturalSpawner.SpawnState state(long area, ServerChunkCache cache) {
			NaturalSpawner.SpawnState s = states.get(area);
			if (s == null) {
				Object2IntOpenHashMap<MobCategory> c = counts.get(area);
				s = new NaturalSpawner.SpawnState(global.getSpawnableChunkCount(), c != null ? c : new Object2IntOpenHashMap<>(),
					new AreaPotential(global.spawnPotential), global.localMobCapCalculator);
				PerPlayerSpawnsBridge.attach(cache, global, s);
				states.put(area, s);
			}
			return s;
		}
	}

	private static volatile boolean globalMobCap = ThreadsProps.flag(ThreadsProps.AREA_GLOBAL_MOB_CAP);
	private static final int[] beforeGlobal = new int[MobCategory.values().length];
	private static final Map<ServerLevel, LevelSpawn> SPAWN = new WeakHashMap<>();

	// переиспользуемые массивы состояния областей на время run() — без Long2ObjectLinkedOpenHashMap и без Bucket
	private static NaturalSpawner.SpawnState[] areaStates = new NaturalSpawner.SpawnState[256];
	@SuppressWarnings("unchecked")
	private static List<MobCategory>[] areaCats = new List[256];

	private AreaChunkSpawnState() {
	}

	static void configure(boolean globalCap) {
		globalMobCap = globalCap || ThreadsProps.flag(ThreadsProps.AREA_GLOBAL_MOB_CAP);
	}

	static boolean globalMobCap() {
		return globalMobCap;
	}

	static int[] beforeGlobal() {
		return beforeGlobal;
	}

	static LevelSpawn get(ServerLevel level) {
		return SPAWN.get(level);
	}

	static LevelSpawn getOrCreate(ServerLevel level) {
		return SPAWN.computeIfAbsent(level, l -> new LevelSpawn());
	}

	static void resetLevel(ServerLevel level, NaturalSpawner.SpawnState global,
			Long2ObjectOpenHashMap<Object2IntOpenHashMap<MobCategory>> counts) {
		LevelSpawn ls = SPAWN.computeIfAbsent(level, l -> new LevelSpawn());
		ls.reset(global, counts);
	}

	@SuppressWarnings("unchecked")
	static void ensureAreaArrays(int n) {
		if (areaStates.length < n) {
			int nc = Math.max(n, areaStates.length * 2);
			areaStates = new NaturalSpawner.SpawnState[nc];
			areaCats = new List[nc];
		}
	}

	static NaturalSpawner.SpawnState[] states() {
		return areaStates;
	}

	static List<MobCategory>[] cats() {
		return areaCats;
	}

	@SuppressWarnings("unchecked")
	static void resetAreaArraysOnTimeout() {
		areaStates = new NaturalSpawner.SpawnState[256];
		areaCats = new List[256];
	}

	static void forget(ServerLevel level) {
		SPAWN.remove(level);
	}

	static void resetAll() {
		SPAWN.clear();
		Arrays.fill(areaStates, null);
		Arrays.fill(areaCats, null);
	}
}
