package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.redstone.CollectingNeighborUpdater;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import pw.rozb.mc.threads.area.AreaBarrier;
import pw.rozb.mc.threads.area.AreaNeighborChains;
import pw.rozb.mc.threads.area.AreaPhase;
import pw.rozb.mc.threads.area.AreaRuntime;

/**
 * Этап 2.2: соседские обновления — на поток, а не на мир (как у ShreddedPaper). У ванильного
 * {@code CollectingNeighborUpdater} стек цепочки один на мир; два потока областей, меняющие блоки одновременно,
 * испортили бы его. Поток области получает свой экземпляр: цепочка выполняется целиком внутри его вызова.
 *
 * <p>Длина цепочки ванилью не ограничена (линия энергорельсов в BUD-состоянии гаснет вся сразу). Обновление, до края
 * замка которого меньше запаса {@link AreaNeighborChains#MARGIN_BLOCKS}, поток области не исполняет: оно уходит на
 * барьер, и главный поток доигрывает его в очереди мира со всем, что оно породит. Дальняя часть цепочки срабатывает в
 * том же тике, но после остальных сущностей областей.
 */
@Mixin(CollectingNeighborUpdater.class)
public abstract class AreaNeighborUpdaterMixin {
	@Shadow
	@Final
	private Level level;
	@Shadow
	@Final
	private int maxChainedNeighborUpdates;

	/** Экземпляр потока области: создан этим миксином, дальше не делится. */
	@Unique
	private boolean rozbThreads$ofThread;
	@Unique
	private ThreadLocal<CollectingNeighborUpdater> rozbThreads$perThread;

	@WrapMethod(method = "addAndRun", require = 1)
	private void rozbThreads$perThread(BlockPos pos, CollectingNeighborUpdater.NeighborUpdates update, Operation<Void> original) {
		if (rozbThreads$ofThread) {
			// очередь потока области: обновление у края замка уходит на барьер вместе со всем, что оно породит
			AreaPhase.Worker w = AreaPhase.currentWorker();
			if (w != null && w.inWork() && !AreaNeighborChains.fits(w.area(), pos.getX(), pos.getZ(), AreaRuntime.areaSize())) {
				AreaNeighborChains.deferred();
				BlockPos at = pos.immutable();
				AreaBarrier.blocks(() -> ((AreaNeighborUpdaterAccess) ((AreaLevelNeighborUpdaterAccess) level).rozbThreads$neighborUpdater())
					.rozbThreads$addAndRun(at, update));
				return;
			}
			original.call(pos, update);
			return;
		}
		if (!AreaBarrier.worker()) {
			original.call(pos, update);
			return;
		}
		ThreadLocal<CollectingNeighborUpdater> local = rozbThreads$perThread;
		if (local == null) {
			synchronized (this) {
				local = rozbThreads$perThread;
				if (local == null) rozbThreads$perThread = local = new ThreadLocal<>();
			}
		}
		CollectingNeighborUpdater mine = local.get();
		if (mine == null) {
			mine = new CollectingNeighborUpdater(level, maxChainedNeighborUpdates);
			((AreaNeighborUpdaterMixin) (Object) mine).rozbThreads$ofThread = true;
			local.set(mine);
		}
		((AreaNeighborUpdaterAccess) mine).rozbThreads$addAndRun(pos, update);
	}
}
