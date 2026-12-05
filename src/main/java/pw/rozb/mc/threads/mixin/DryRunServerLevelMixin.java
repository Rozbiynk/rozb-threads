package pw.rozb.mc.threads.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockEventData;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.ticks.LevelTicks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.dryrun.DryRun;
import pw.rozb.mc.threads.dryrun.DryRunCategory;
import pw.rozb.mc.threads.dryrun.DryRunMc;
import pw.rozb.mc.threads.dryrun.DryRunPoint;
import pw.rozb.mc.threads.dryrun.DryRunRecorder;
import pw.rozb.mc.threads.dryrun.DryRunWorld;

import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

/**
 * Сухой прогон (этап 0, п. 0.5), точки в {@code ServerLevel}. Логика — в {@link DryRunRecorder}; здесь только «чей
 * чанк» и «какая категория». Выключенный сбор — одна проверка {@code on} и вызов оригинала.
 *
 * <ul>
 * <li>{@code tickNonPassenger} — тик сущности вместе с пассажирами (пассажир — в чанк транспорта, по позиции до
 * тика). Обёрнут весь метод ({@code @WrapMethod}): так замер видит и вызов из ванильного цикла, и прямой вызов из
 * пула Async ({@code ParallelProcessor.tickEntity}), а проверки активации ServerCore и immersive_optimization внутри
 * метода попадают в время сущности. Задачи чанков C2ME посреди тика ({@code guardEntityTick}, TAIL) — снаружи.
 * <li>{@code tickChunk} — случайные тики, лёд и снег.
 * <li>Блок- и флюид-тики — обёрнут сам вызов {@code BlockState.tick} / {@code FluidState.tick}, а не метод
 * {@code tickBlock}: в конец {@code tickBlock}/{@code tickFluid} C2ME вставляет задачи чанков посреди тика, их время в
 * блок-тик не идёт.
 * <li>{@code doBlockEvent} — один block event (рассылка пакета — снаружи, в {@code runBlockEvents}).
 * <li>Фазы для сверки: весь {@code tick}, оба {@code LevelTicks.tick}, {@code runBlockEvents} и начало фазы
 * сущностей — отметкой профайлера «entities» (вызов {@code EntityTickList.forEach} перехватывает {@code @Redirect}
 * Async, поэтому меряем не его).
 * </ul>
 */
@Mixin(ServerLevel.class)
public abstract class DryRunServerLevelMixin implements DryRunWorld {
	@Unique
	private int rozbThreads$dryRunId = -1;

	@Override
	public int rozbThreads$dryRunWorld() {
		int id = rozbThreads$dryRunId;
		if (id < 0) {
			id = rozbThreads$dryRunId = DryRun.REC.registerWorld(((ServerLevel) (Object) this).dimension().identifier().toString());
		}
		return id;
	}

	@WrapMethod(method = "tickNonPassenger(Lnet/minecraft/world/entity/Entity;)V", require = 0)
	private void rozbThreads$dryRunEntity(Entity entity, Operation<Void> original) {
		DryRunRecorder r = DryRun.REC;
		if (!r.on) {
			original.call(entity);
			return;
		}
		DryRunRecorder.Frames f = r.enter(rozbThreads$dryRunWorld(), DryRunMc.entityCategory(entity),
			entity.getBlockX() >> 4, entity.getBlockZ() >> 4, DryRunPoint.ENTITY);
		try {
			original.call(entity);
		} finally {
			f.exit();
		}
	}

	@WrapMethod(method = "tickChunk(Lnet/minecraft/world/level/chunk/LevelChunk;I)V", require = 0)
	private void rozbThreads$dryRunChunk(LevelChunk chunk, int randomTickSpeed, Operation<Void> original) {
		DryRunRecorder r = DryRun.REC;
		if (!r.on) {
			original.call(chunk, randomTickSpeed);
			return;
		}
		ChunkPos p = chunk.getPos();
		DryRunRecorder.Frames f = r.enter(rozbThreads$dryRunWorld(), DryRunCategory.CHUNK.ordinal(), p.x(), p.z(),
			DryRunPoint.CHUNK);
		try {
			original.call(chunk, randomTickSpeed);
		} finally {
			f.exit();
		}
	}

	@WrapOperation(method = "tickBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;)V", require = 0,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/block/state/BlockState;tick("
			+ "Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)V"))
	private void rozbThreads$dryRunBlockTick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random,
			Operation<Void> original) {
		DryRunRecorder r = DryRun.REC;
		if (!r.on) {
			original.call(state, level, pos, random);
			return;
		}
		DryRunRecorder.Frames f = r.enter(rozbThreads$dryRunWorld(), DryRunCategory.BLOCK_TICK.ordinal(), pos.getX() >> 4,
			pos.getZ() >> 4, DryRunPoint.BLOCK_TICK);
		try {
			original.call(state, level, pos, random);
		} finally {
			f.exit();
		}
	}

	@WrapOperation(method = "tickFluid(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/material/Fluid;)V", require = 0,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/material/FluidState;tick("
			+ "Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)V"))
	private void rozbThreads$dryRunFluidTick(FluidState state, ServerLevel level, BlockPos pos, BlockState block,
			Operation<Void> original) {
		DryRunRecorder r = DryRun.REC;
		if (!r.on) {
			original.call(state, level, pos, block);
			return;
		}
		DryRunRecorder.Frames f = r.enter(rozbThreads$dryRunWorld(), DryRunCategory.FLUID_TICK.ordinal(), pos.getX() >> 4,
			pos.getZ() >> 4, DryRunPoint.FLUID_TICK);
		try {
			original.call(state, level, pos, block);
		} finally {
			f.exit();
		}
	}

	@WrapMethod(method = "doBlockEvent(Lnet/minecraft/world/level/BlockEventData;)Z", require = 0)
	private boolean rozbThreads$dryRunBlockEvent(BlockEventData event, Operation<Boolean> original) {
		DryRunRecorder r = DryRun.REC;
		if (!r.on) return original.call(event);
		BlockPos pos = event.pos();
		DryRunRecorder.Frames f = r.enter(rozbThreads$dryRunWorld(), DryRunCategory.BLOCK_EVENT.ordinal(), pos.getX() >> 4,
			pos.getZ() >> 4, DryRunPoint.BLOCK_EVENT);
		try {
			return original.call(event);
		} finally {
			f.exit();
		}
	}

	// ---------- фазы тика мира ----------

	@WrapMethod(method = "tick(Ljava/util/function/BooleanSupplier;)V", require = 0)
	private void rozbThreads$dryRunWorldTick(BooleanSupplier hasTime, Operation<Void> original) {
		DryRunRecorder r = DryRun.REC;
		if (!r.on) {
			original.call(hasTime);
			return;
		}
		int w = rozbThreads$dryRunWorld();
		r.worldStart(w);
		long t = r.now();
		int ph = r.phaseEnter(DryRunRecorder.PHASE_WORLD);
		try {
			original.call(hasTime);
		} finally {
			r.phaseExit(ph);
			r.phase(w, DryRunPoint.WORLD_TICK, r.now() - t);
		}
	}

	@WrapOperation(method = "tick(Ljava/util/function/BooleanSupplier;)V", require = 0,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/ticks/LevelTicks;tick(JILjava/util/function/BiConsumer;)V",
			ordinal = 0))
	private void rozbThreads$dryRunBlockTicks(LevelTicks<?> ticks, long time, int max, BiConsumer<?, ?> runner,
			Operation<Void> original) {
		rozbThreads$phase(DryRunPoint.BLOCK_TICKS, original, ticks, time, max, runner);
	}

	@WrapOperation(method = "tick(Ljava/util/function/BooleanSupplier;)V", require = 0,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/ticks/LevelTicks;tick(JILjava/util/function/BiConsumer;)V",
			ordinal = 1))
	private void rozbThreads$dryRunFluidTicks(LevelTicks<?> ticks, long time, int max, BiConsumer<?, ?> runner,
			Operation<Void> original) {
		rozbThreads$phase(DryRunPoint.FLUID_TICKS, original, ticks, time, max, runner);
	}

	@Unique
	private void rozbThreads$phase(DryRunPoint p, Operation<Void> original, Object... args) {
		DryRunRecorder r = DryRun.REC;
		if (!r.on) {
			original.call(args);
			return;
		}
		long t = r.now();
		try {
			original.call(args);
		} finally {
			r.phase(rozbThreads$dryRunWorld(), p, r.now() - t);
		}
	}

	@WrapMethod(method = "runBlockEvents()V", require = 0)
	private void rozbThreads$dryRunBlockEvents(Operation<Void> original) {
		DryRunRecorder r = DryRun.REC;
		if (!r.on) {
			original.call();
			return;
		}
		long t = r.now();
		try {
			original.call();
		} finally {
			r.phase(rozbThreads$dryRunWorld(), DryRunPoint.BLOCK_EVENTS, r.now() - t);
		}
	}

	@Inject(method = "tick(Ljava/util/function/BooleanSupplier;)V", require = 0,
		at = @At(value = "INVOKE_STRING", target = "Lnet/minecraft/util/profiling/ProfilerFiller;push(Ljava/lang/String;)V",
			args = "ldc=entities"))
	private void rozbThreads$dryRunEntitiesMark(BooleanSupplier hasTime, CallbackInfo ci) {
		DryRunRecorder r = DryRun.REC;
		if (r.on) r.entitiesMark(rozbThreads$dryRunWorld());
	}
}
