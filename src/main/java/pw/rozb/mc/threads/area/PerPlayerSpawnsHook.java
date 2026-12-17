package pw.rozb.mc.threads.area;

import dev.lambdacraft.perplayerspawns.access.ServerChunkCacheMixinAccess;
import dev.lambdacraft.perplayerspawns.access.SpawnStateAccess;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.world.level.NaturalSpawner;

/**
 * Работа с типами fabric-per-player-spawns, вынесенная из {@link PerPlayerSpawnsBridge}: этот класс JVM подтягивает
 * только когда мост активен, то есть мод точно установлен.
 */
final class PerPlayerSpawnsHook {
	/** Сбрасывает счётчики мода в состоянии, если оно их несёт. */
	static void clearCounts(NaturalSpawner.SpawnState state) {
		if (state instanceof SpawnStateAccess access
				&& access.fabric_per_player_spawns$getPlayerMobCountMap() instanceof PerPlayerCountAccess counts) {
			counts.rozbThreads$clear();
		}
	}

	/** Связывает состояние области с менеджером чанков и отдаёт ему таблицу счётчиков глобального состояния. */
	static void attach(ServerChunkCache cache, NaturalSpawner.SpawnState global, NaturalSpawner.SpawnState areaState) {
		if (areaState instanceof SpawnStateAccess dst && cache instanceof ServerChunkCacheMixinAccess cm) {
			dst.fabric_per_player_spawns$setChunkManager(cm);
		}
		if (global instanceof SpawnStateAccess src && areaState instanceof SpawnStateAccess dst
				&& src.fabric_per_player_spawns$getPlayerMobCountMap() instanceof PerPlayerCountAccess srcMap
				&& dst.fabric_per_player_spawns$getPlayerMobCountMap() instanceof PerPlayerCountAccess dstMap) {
			dstMap.rozbThreads$shareFrom(srcMap);
		}
	}
}