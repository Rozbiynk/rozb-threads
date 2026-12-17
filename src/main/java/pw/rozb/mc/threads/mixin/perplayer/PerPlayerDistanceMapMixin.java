package pw.rozb.mc.threads.mixin.perplayer;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.lambdacraft.perplayerspawns.util.PooledHashSets;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import pw.rozb.mc.threads.area.AreaPhase;

/**
 * Совместимость с fabric-per-player-spawns: карта расстояний «ключ × игроки». Во время параллельной фазы карта строго
 * не изменяется, поэтому чтение из потока области идёт напрямую из {@code playerMapUnsynched} без синхронизации;
 * из остальных потоков — исходным путём мода. Без мода миксин не ставится ({@code @Pseudo}).
 */
@Pseudo
@Mixin(targets = "dev.lambdacraft.perplayerspawns.util.PlayerDistanceMap", remap = false)
public abstract class PerPlayerDistanceMapMixin {
	@Shadow
	@Final
	private Long2ObjectOpenHashMap<PooledHashSets.PooledObjectLinkedOpenHashSet<ServerPlayer>> playerMapUnsynched;

	@Shadow
	@Final
	private static PooledHashSets.PooledObjectLinkedOpenHashSet<ServerPlayer> EMPTY_SET;

	@WrapMethod(method = "getPlayersInRange(J)Ldev/lambdacraft/perplayerspawns/util/PooledHashSets$PooledObjectLinkedOpenHashSet;", require = 0)
	private PooledHashSets.PooledObjectLinkedOpenHashSet<ServerPlayer> rozbThreads$unlockedRead(long key,
			Operation<PooledHashSets.PooledObjectLinkedOpenHashSet<ServerPlayer>> original) {
		if (Thread.currentThread() instanceof AreaPhase.Worker w && w.inWork()) return playerMapUnsynched.getOrDefault(key, EMPTY_SET);
		return original.call(key);
	}
}