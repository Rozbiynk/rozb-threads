package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.McTargets;
import pw.rozb.mc.threads.area.AreaBarrier;
import pw.rozb.mc.threads.area.AreaChunks;

import java.util.List;

/**
 * Этап 2.2: тик чанков по областям ({@link AreaChunks}). В {@code tickChunks} главный поток записывает вызовы тика
 * чанка спавна вместо исполнения; перед особыми спавнерами (и в конце метода, если их не было) записанное исполняет
 * пул. Молния из потока области — на барьер: выбор точки ищет громоотвод за 128 блоков .
 */
@Mixin(value = ServerChunkCache.class, priority = 500)
public abstract class AreaChunkTicksMixin {
	@Shadow
	private boolean spawnEnemies;

	@Inject(method = McTargets.TICK_CHUNKS, at = @At("HEAD"), require = 1)
	private void rozbThreads$beginChunkTicks(CallbackInfo ci) {
		AreaChunks.begin();
	}

	@Inject(method = "tickSpawningChunk", at = @At("HEAD"), cancellable = true, require = 1)
	//#if MC>=26.3
	private void rozbThreads$collectSpawningChunk(LevelChunk chunk, List<MobCategory> categories,
			NaturalSpawner.SpawnState state, CallbackInfo ci) {
		if (AreaChunks.collectSpawn(chunk, 1L, state)) ci.cancel();
	}
	//#else
	//$ private void rozbThreads$collectSpawningChunk(LevelChunk chunk, long timeDiff, List<MobCategory> categories,
	//$ 		NaturalSpawner.SpawnState state, CallbackInfo ci) {
	//$ 	if (AreaChunks.collectSpawn(chunk, timeDiff, state)) ci.cancel();
	//$ }
	//#endif

	@Inject(method = McTargets.TICK_CHUNKS, require = 1,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;tickCustomSpawners(Z)V"))
	private void rozbThreads$runBeforeCustomSpawners(CallbackInfo ci) {
		AreaChunks.run((ServerChunkCache) (Object) this, spawnEnemies);
	}

	@Inject(method = McTargets.TICK_CHUNKS, at = @At("TAIL"), require = 1)
	private void rozbThreads$runAtEnd(CallbackInfo ci) {
		AreaChunks.run((ServerChunkCache) (Object) this, spawnEnemies);
	}

	@WrapOperation(method = "tickSpawningChunk", require = 1,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;tickThunder(Lnet/minecraft/world/level/chunk/LevelChunk;)V"))
	private void rozbThreads$thunderAtBarrier(ServerLevel level, LevelChunk chunk, Operation<Void> original) {
		if (!AreaBarrier.worker()) {
			original.call(level, chunk);
			return;
		}
		// без грозы tickThunder ничего не делает — на барьер идёт только во время грозы
		if (level.isRaining() && level.isThundering()) AreaBarrier.world(() -> original.call(level, chunk));
	}
}
