package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.random.WeightedList;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.chunk.ChunkGenerator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import pw.rozb.mc.threads.McTargets;
import pw.rozb.mc.threads.area.AreaPhase;
import pw.rozb.mc.threads.area.AreaSpawn;

/**
 * Этап 2.2: попытка естественного спавна в потоке области дешевле, исход тот же ({@link AreaSpawn}). Ближайший игрок —
 * по раскладке игроков вместо перебора всех (у VMP {@code ServerLevel.getNearestPlayer} при дальности меньше нуля тоже
 * уходит в ванильный перебор); список мобов точки для первой точки стаи — один расчёт вместо двух подряд. Не из потока
 * области и там, где замена не может поручиться за ответ, идёт исходный вызов со всеми чужими вставками.
 *
 * <p>Всё здесь — ускорение, без которого спавн работает как раньше, поэтому {@code require = 0}: не нашлась точка
 * (метод переписан другим модом, сменилась сигнатура в новой версии игры) — замены просто нет, о чём при старте пишут
 * {@code ThreadsMixinPlugin} (точки вызова сверяются с полным дескриптором) и {@code AreaStartupCheck.speedups} (миксин
 * не вшит целиком), с отметкой в {@code /threads}. Отдельного ключа нет: миксин ставится с этапом ({@code stages.entities}).
 */
@Mixin(NaturalSpawner.class)
public abstract class AreaSpawnMixin {
	@WrapOperation(method = "spawnCategoryForPosition(Lnet/minecraft/world/entity/MobCategory;Lnet/minecraft/server/level/ServerLevel;"
		+ "Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/NaturalSpawner$SpawnPredicate;"
		+ "Lnet/minecraft/world/level/NaturalSpawner$AfterSpawnCallback;)V", require = 0,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;getNearestPlayer(DDDDZ)Lnet/minecraft/world/entity/player/Player;"))
	private static Player rozbThreads$nearestByGrid(ServerLevel level, double x, double y, double z, double maxDist, boolean filterOutCreative,
			Operation<Player> original) {
		// раскладка отвечает ровно на ванильный вопрос этого места: любая дальность, отсев только наблюдателей
		if (maxDist < 0.0 && !filterOutCreative && Thread.currentThread() instanceof AreaPhase.Worker w && w.inWork()) {
			Player p = AreaSpawn.nearest(w, level, x, y, z);
			if (p != null) return p;
		}
		return original.call(level, x, y, z, maxDist, filterOutCreative);
	}

	// список мобов точки: в 26.3 у mobsAt нет параметра биома (McTargets.MOBS_AT). Ключ памятки — мир, категория и точка:
	// биом (26.2 — параметр, у canSpawnMobAt null и level.getBiome(pos) внутри; 26.3 — атрибуты окружения мира в точке)
	// и структуры — тоже от мира и точки, так что тот же ключ даёт тот же список в обеих версиях
	//#if MC>=26.3
	@WrapOperation(method = "getRandomSpawnMobAt", require = 0, at = @At(value = "INVOKE", target = McTargets.MOBS_AT))
	private static WeightedList<MobSpawnSettings.SpawnerData> rozbThreads$rememberMobs(ServerLevel level, StructureManager structures,
			ChunkGenerator generator, MobCategory category, BlockPos pos, Operation<WeightedList<MobSpawnSettings.SpawnerData>> original) {
		WeightedList<MobSpawnSettings.SpawnerData> list = original.call(level, structures, generator, category, pos);
		if (Thread.currentThread() instanceof AreaPhase.Worker w && w.inWork()) AreaSpawn.remember(w, level, category, pos, list);
		return list;
	}

	@WrapOperation(method = "canSpawnMobAt", require = 0, at = @At(value = "INVOKE", target = McTargets.MOBS_AT))
	private static WeightedList<MobSpawnSettings.SpawnerData> rozbThreads$recallMobs(ServerLevel level, StructureManager structures,
			ChunkGenerator generator, MobCategory category, BlockPos pos, Operation<WeightedList<MobSpawnSettings.SpawnerData>> original) {
		if (Thread.currentThread() instanceof AreaPhase.Worker w && w.inWork()) {
			WeightedList<MobSpawnSettings.SpawnerData> list = AreaSpawn.recall(w, level, category, pos);
			if (list != null) return list;
		}
		return original.call(level, structures, generator, category, pos);
	}
	//#else
	//$ @WrapOperation(method = "getRandomSpawnMobAt", require = 0, at = @At(value = "INVOKE", target = McTargets.MOBS_AT))
	//$ private static WeightedList<MobSpawnSettings.SpawnerData> rozbThreads$rememberMobs(ServerLevel level, StructureManager structures,
	//$ 		ChunkGenerator generator, MobCategory category, BlockPos pos, net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome> biome,
	//$ 		Operation<WeightedList<MobSpawnSettings.SpawnerData>> original) {
	//$ 	WeightedList<MobSpawnSettings.SpawnerData> list = original.call(level, structures, generator, category, pos, biome);
	//$ 	if (Thread.currentThread() instanceof AreaPhase.Worker w && w.inWork()) AreaSpawn.remember(w, level, category, pos, list);
	//$ 	return list;
	//$ }
	//$
	//$ @WrapOperation(method = "canSpawnMobAt", require = 0, at = @At(value = "INVOKE", target = McTargets.MOBS_AT))
	//$ private static WeightedList<MobSpawnSettings.SpawnerData> rozbThreads$recallMobs(ServerLevel level, StructureManager structures,
	//$ 		ChunkGenerator generator, MobCategory category, BlockPos pos, net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome> biome,
	//$ 		Operation<WeightedList<MobSpawnSettings.SpawnerData>> original) {
	//$ 	if (Thread.currentThread() instanceof AreaPhase.Worker w && w.inWork()) {
	//$ 		WeightedList<MobSpawnSettings.SpawnerData> list = AreaSpawn.recall(w, level, category, pos);
	//$ 		if (list != null) return list;
	//$ 	}
	//$ 	return original.call(level, structures, generator, category, pos, biome);
	//$ }
	//#endif
}
