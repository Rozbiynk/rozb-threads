package pw.rozb.mc.threads.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import pw.rozb.mc.threads.McTargets;
import pw.rozb.mc.threads.dryrun.DryRun;
import pw.rozb.mc.threads.dryrun.DryRunCategory;
import pw.rozb.mc.threads.dryrun.DryRunMc;
import pw.rozb.mc.threads.dryrun.DryRunPoint;
import pw.rozb.mc.threads.dryrun.DryRunRecorder;

import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Сухой прогон, точки в {@code ServerChunkCache}: спавн в одном чанке ({@code tickSpawningChunk} — ещё время обитания
 * и молния) и фазы {@code tickChunks} (вместе с {@code createState} и особыми спавнерами) и {@code tick} целиком.
 *
 * <p>С {@code enableAsyncSpawn} Async оборачивает {@code tickSpawningChunk} своим {@code @WrapMethod} и уносит спавн в
 * пул; если его обёртка окажется внутри нашей, замер увидит только постановку задачи. На стенде асинхронный спавн
 * выключен; для чистого замера Async лучше снять.
 */
@Mixin(ServerChunkCache.class)
public abstract class DryRunServerChunkCacheMixin {
	@Shadow
	@Final
	ServerLevel level;

	//#if MC>=26.3
	@WrapMethod(method = McTargets.TICK_SPAWNING_CHUNK, require = 0)
	private void rozbThreads$dryRunSpawn(LevelChunk chunk, List<MobCategory> categories,
			NaturalSpawner.SpawnState state, Operation<Void> original) {
		DryRunRecorder r = DryRun.REC;
		if (!r.on) {
			original.call(chunk, categories, state);
			return;
		}
		ChunkPos p = chunk.getPos();
		DryRunRecorder.Frames f = r.enter(DryRunMc.world(level), DryRunCategory.SPAWN.ordinal(), p.x(), p.z(),
			DryRunPoint.SPAWN);
		try {
			original.call(chunk, categories, state);
		} finally {
			f.exit();
		}
	}

	@WrapMethod(method = McTargets.TICK_CHUNKS, require = 0)
	private void rozbThreads$dryRunTickChunks(ProfilerFiller profiler, Operation<Void> original) {
		DryRunRecorder r = DryRun.REC;
		if (!r.on) {
			original.call(profiler);
			return;
		}
		long t = r.now();
		int ph = r.phaseEnter(DryRunRecorder.PHASE_TICK_CHUNKS);
		try {
			original.call(profiler);
		} finally {
			r.phaseExit(ph);
			r.phase(DryRunMc.world(level), DryRunPoint.TICK_CHUNKS, r.now() - t);
		}
	}
	//#else
	//$ // 26.2: tickSpawningChunk и tickChunks ещё с прошедшим временем
	//$ @WrapMethod(method = McTargets.TICK_SPAWNING_CHUNK, require = 0)
	//$ private void rozbThreads$dryRunSpawn(LevelChunk chunk, long timeDiff, List<MobCategory> categories,
	//$ 		NaturalSpawner.SpawnState state, Operation<Void> original) {
	//$ 	DryRunRecorder r = DryRun.REC;
	//$ 	if (!r.on) {
	//$ 		original.call(chunk, timeDiff, categories, state);
	//$ 		return;
	//$ 	}
	//$ 	ChunkPos p = chunk.getPos();
	//$ 	DryRunRecorder.Frames f = r.enter(DryRunMc.world(level), DryRunCategory.SPAWN.ordinal(), p.x(), p.z(),
	//$ 		DryRunPoint.SPAWN);
	//$ 	try {
	//$ 		original.call(chunk, timeDiff, categories, state);
	//$ 	} finally {
	//$ 		f.exit();
	//$ 	}
	//$ }
	//$
	//$ @WrapMethod(method = McTargets.TICK_CHUNKS, require = 0)
	//$ private void rozbThreads$dryRunTickChunks(ProfilerFiller profiler, long timeDiff, Operation<Void> original) {
	//$ 	DryRunRecorder r = DryRun.REC;
	//$ 	if (!r.on) {
	//$ 		original.call(profiler, timeDiff);
	//$ 		return;
	//$ 	}
	//$ 	long t = r.now();
	//$ 	int ph = r.phaseEnter(DryRunRecorder.PHASE_TICK_CHUNKS);
	//$ 	try {
	//$ 		original.call(profiler, timeDiff);
	//$ 	} finally {
	//$ 		r.phaseExit(ph);
	//$ 		r.phase(DryRunMc.world(level), DryRunPoint.TICK_CHUNKS, r.now() - t);
	//$ 	}
	//$ }
	//#endif

	@WrapMethod(method = "tick(Ljava/util/function/BooleanSupplier;Z)V", require = 0)
	private void rozbThreads$dryRunChunkSource(BooleanSupplier hasTime, boolean tickChunks, Operation<Void> original) {
		DryRunRecorder r = DryRun.REC;
		if (!r.on) {
			original.call(hasTime, tickChunks);
			return;
		}
		long t = r.now();
		try {
			original.call(hasTime, tickChunks);
		} finally {
			r.phase(DryRunMc.world(level), DryRunPoint.CHUNK_SOURCE, r.now() - t);
		}
	}
}
