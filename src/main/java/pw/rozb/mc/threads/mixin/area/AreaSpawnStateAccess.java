package pw.rozb.mc.threads.mixin.area;

import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.LocalMobCapCalculator;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.PotentialCalculator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Ванильное состояние спавна из готовых счётчиков (параллельный счёт мобов, {@code MobCountPass}). */
@Mixin(NaturalSpawner.SpawnState.class)
public interface AreaSpawnStateAccess {
	@Invoker("<init>")
	static NaturalSpawner.SpawnState rozbThreads$create(int spawnableChunkCount, Object2IntOpenHashMap<MobCategory> counts,
			PotentialCalculator potential, LocalMobCapCalculator localMobCap) {
		throw new AssertionError();
	}
}
