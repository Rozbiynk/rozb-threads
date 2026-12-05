package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.redstone.Orientation;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import pw.rozb.mc.threads.area.AreaBarrier;
import pw.rozb.mc.threads.area.AreaNeighborChains;
import pw.rozb.mc.threads.area.AreaPhase;
import pw.rozb.mc.threads.area.AreaRuntime;

import java.lang.reflect.Method;

/**
 * Этап 2.2, Alternate Current: обработчик проводов — один на мир, со своим графом узлов и очередями (
 * «Блоки»). Нажимные плиты, нити и мишени дёргают провод прямо из тика сущности, то есть из потоков разных областей.
 * Поток области получает свой обработчик того же мира (как у ShreddedPaper): сеть обсчитывается целиком внутри его
 * вызова. Без Alternate Current миксин не ставится; тип обработчика при сборке неизвестен, поэтому вызовы чужого
 * экземпляра — через отражение.
 *
 * <p>Свои обновления соседей AC делает своим {@code InstantNeighborUpdater}, мимо проверки края замка в
 * {@code AreaNeighborUpdaterMixin}: сеть провода у края дотянулась бы в замок соседней области. Поэтому каждый вход в
 * обработчик из потока области (и вложенный — он тоже идёт через обработчик мира) проверяется целиком: провод ближе
 * {@link AreaNeighborChains#WIRE_MARGIN_BLOCKS} к краю замка — вызов уходит на барьер, в очередь последствий записи
 * блоков, и главный поток исполняет его обработчиком мира с состоянием блока на тот момент. Провод на барьере уже не
 * провод — обновлять нечего (ваниль на чужое обновление тоже ничего не сделала бы).
 */
@Pseudo
@Mixin(targets = "alternate.current.wire.WireHandler", remap = false)
public abstract class AreaAlternateCurrentMixin {
	@Shadow
	@Final
	private ServerLevel level;

	/** Экземпляр потока области: создан этим миксином, дальше не делится. */
	@Unique
	private boolean rozbThreads$ofThread;
	@Unique
	private ThreadLocal<Object> rozbThreads$perThread;
	@Unique
	private static volatile Method rozbThreads$updated, rozbThreads$added, rozbThreads$removed;

	/** Обработчик этого потока области; {@code null} — вызов идёт своим путём (не поток области или уже свой экземпляр). */
	@Unique
	private Object rozbThreads$mine() throws ReflectiveOperationException {
		if (rozbThreads$ofThread || !AreaBarrier.worker()) return null;
		ThreadLocal<Object> local = rozbThreads$perThread;
		if (local == null) {
			synchronized (this) {
				local = rozbThreads$perThread;
				if (local == null) rozbThreads$perThread = local = new ThreadLocal<>();
			}
		}
		Object mine = local.get();
		if (mine == null) {
			Class<?> type = getClass();
			if (rozbThreads$updated == null) {
				rozbThreads$added = type.getMethod("onWireAdded", BlockPos.class, BlockState.class);
				rozbThreads$removed = type.getMethod("onWireRemoved", BlockPos.class, BlockState.class);
				rozbThreads$updated = type.getMethod("onWireUpdated", BlockPos.class, BlockState.class, Orientation.class);
			}
			LevelStorageSource.LevelStorageAccess storage = ((AreaServerStorageAccess) level.getServer()).rozbThreads$storage();
			mine = type.getConstructor(ServerLevel.class, LevelStorageSource.LevelStorageAccess.class).newInstance(level, storage);
			((AreaAlternateCurrentMixin) mine).rozbThreads$ofThread = true;
			local.set(mine);
		}
		return mine;
	}

	/** Вход в обработчик из потока области у края замка: вызов уходит на барьер. */
	@Unique
	private boolean rozbThreads$far(BlockPos pos) {
		if (rozbThreads$ofThread) return false;
		AreaPhase.Worker w = AreaPhase.currentWorker();
		if (w == null || AreaNeighborChains.wireFits(w.area(), pos.getX(), pos.getZ(), AreaRuntime.areaSize())) return false;
		AreaNeighborChains.deferred();
		return true;
	}

	@Unique
	private static Object rozbThreads$call(Method m, Object target, Object... args) {
		try {
			return m.invoke(target, args);
		} catch (java.lang.reflect.InvocationTargetException e) {
			if (e.getCause() instanceof RuntimeException r) throw r;
			if (e.getCause() instanceof Error err) throw err;
			throw new IllegalStateException(e.getCause());
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException(e);
		}
	}

	@WrapMethod(method = "onWireUpdated", require = 1)
	private boolean rozbThreads$updatedPerThread(BlockPos pos, BlockState state, Orientation orientation, Operation<Boolean> original) {
		if (rozbThreads$far(pos)) {
			BlockPos at = pos.immutable();
			AreaBarrier.blocks(() -> {
				BlockState now = level.getBlockState(at);
				if (now.is(Blocks.REDSTONE_WIRE)) original.call(at, now, orientation);
			});
			// провод обновит барьер: ванильный neighborChanged (проверка опоры) не нужен — AC делает его сам
			return true;
		}
		Object mine;
		try {
			mine = rozbThreads$mine();
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("rozb-threads: обработчик проводов потока области не создан", e);
		}
		if (mine == null) return original.call(pos, state, orientation);
		return (Boolean) rozbThreads$call(rozbThreads$updated, mine, pos, state, orientation);
	}

	@WrapMethod(method = "onWireAdded", require = 1)
	private void rozbThreads$addedPerThread(BlockPos pos, BlockState state, Operation<Void> original) {
		if (rozbThreads$far(pos)) {
			BlockPos at = pos.immutable();
			AreaBarrier.blocks(() -> {
				BlockState now = level.getBlockState(at);
				if (now.is(Blocks.REDSTONE_WIRE)) original.call(at, now);
			});
			return;
		}
		Object mine;
		try {
			mine = rozbThreads$mine();
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("rozb-threads: обработчик проводов потока области не создан", e);
		}
		if (mine == null) original.call(pos, state);
		else rozbThreads$call(rozbThreads$added, mine, pos, state);
	}

	@WrapMethod(method = "onWireRemoved", require = 1)
	private void rozbThreads$removedPerThread(BlockPos pos, BlockState state, Operation<Void> original) {
		if (rozbThreads$far(pos)) {
			// состояние — снятого провода, как у вызова; поставленный на его место провод придёт своим onWireAdded следом
			BlockPos at = pos.immutable();
			AreaBarrier.blocks(() -> original.call(at, state));
			return;
		}
		Object mine;
		try {
			mine = rozbThreads$mine();
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("rozb-threads: обработчик проводов потока области не создан", e);
		}
		if (mine == null) original.call(pos, state);
		else rozbThreads$call(rozbThreads$removed, mine, pos, state);
	}
}
