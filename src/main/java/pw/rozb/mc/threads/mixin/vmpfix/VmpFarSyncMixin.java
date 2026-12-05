package pw.rozb.mc.threads.mixin.vmpfix;

import com.ishland.vmp.mixins.access.IThreadedAnvilChunkStorageEntityTracker;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ChunkMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import pw.rozb.mc.threads.vmpfix.FarSyncCheck;

/**
 * Исправление {@code fixes.vmpFarSync} в самом трекере VMP ({@code NearbyEntityTracking}, 0.2.0+beta.7.236/238; разбор —
 * , «Б»). Условие «тикать трекер» у VMP — только «чанк в зоне тика сущностей»; здесь к нему
 * добавляется «или вне зоны, есть зрители и позиция у клиентов отстала» ({@link FarSyncCheck}), с {@code needsSync}:
 * <ul>
 * <li>{@code handleTracker} (трекеры зоны, первая встреча за тик): {@code inEntityTickingRange || markIfDue};</li>
 * <li>{@code tickStaging}, секция не сменилась: то же;</li>
 * <li>{@code tickStaging}, секция сменилась (VMP тикает трекер и так, но без {@code needsSync} позиция уходит раз из
 * {@code updateInterval}): после {@code setTrackedSection}, если новая секция вне зоны, — {@code markIfDue}.</li>
 * </ul>
 * В зоне поведение VMP не меняется. Фаза трекера rozb-threads повторяет то же условие у себя ({@code TrackerPhase}),
 * этот миксин работает там, где тикает сам VMP: этап трекера выключен, исходный путь после отказа и {@code tick0} при
 * уходе игрока. Без VMP пропускается ({@code @Pseudo}, {@code VmpFixes.apply}).
 */
@Pseudo
@Mixin(targets = "com.ishland.vmp.common.playerwatching.NearbyEntityTracking")
public abstract class VmpFarSyncMixin {
	@Shadow
	private ChunkMap.DistanceManager ticketManager;

	@WrapOperation(method = "handleTracker", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/server/level/ChunkMap$DistanceManager;inEntityTickingRange(J)Z"), require = 0)
	private boolean rozbThreads$farSyncZone(ChunkMap.DistanceManager dm, long pos, Operation<Boolean> original,
			@Local(argsOnly = true) ChunkMap.TrackedEntity tracker) {
		return original.call(dm, pos) || FarSyncCheck.markIfDue(tracker);
	}

	@WrapOperation(method = "tickStaging", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/server/level/ChunkMap$DistanceManager;inEntityTickingRange(J)Z"), require = 0)
	private boolean rozbThreads$farSyncStaged(ChunkMap.DistanceManager dm, long pos, Operation<Boolean> original,
			@Local ChunkMap.TrackedEntity tracker) {
		return original.call(dm, pos) || FarSyncCheck.markIfDue(tracker);
	}

	@WrapOperation(method = "tickStaging", at = @At(value = "INVOKE",
		target = "Lcom/ishland/vmp/mixins/access/IThreadedAnvilChunkStorageEntityTracker;setTrackedSection(Lnet/minecraft/core/SectionPos;)V"),
		require = 0)
	private void rozbThreads$farSyncStagedMoved(IThreadedAnvilChunkStorageEntityTracker tracker, SectionPos section,
			Operation<Void> original) {
		original.call(tracker, section);
		// дальше VMP тикает трекер безусловно (секция сменилась); вне зоны — с needsSync, если позиция отстала
		if (!ticketManager.inEntityTickingRange(section.chunk().pack())) {
			FarSyncCheck.markIfDue((ChunkMap.TrackedEntity) (Object) tracker);
		}
	}
}
