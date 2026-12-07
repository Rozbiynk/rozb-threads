package pw.rozb.mc.threads.mixin.autosave;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Util;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import pw.rozb.mc.threads.save.SpreadSave;

/**
 * Пошаговый замер внутри {@code ServerLevel.save} во время {@code MinecraftServer.autoSave}: разделяет
 * {@code saveLevelData}, {@code chunkSource.save} и {@code entityManager.autoSave} для события {@code autosave} в
 * {@code debugReport}. Вне {@code autoSave} ({@code /save-all}, остановка) — одно чтение volatile-флага.
 */
@Mixin(ServerLevel.class)
public abstract class AutosaveLevelMixin {
	@WrapOperation(method = "save",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;saveLevelData(Z)V"), require = 1)
	private void rozbThreads$timeLevelData(ServerLevel level, boolean flush, Operation<Void> original) {
		if (!SpreadSave.inAutoSave()) {
			original.call(level, flush);
			return;
		}
		long t = Util.getNanos();
		try {
			original.call(level, flush);
		} finally {
			SpreadSave.addLevelDataNanos(Util.getNanos() - t);
		}
	}

	@WrapOperation(method = "save",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerChunkCache;save(Z)V"), require = 1)
	private void rozbThreads$timeChunkSave(ServerChunkCache chunks, boolean flush, Operation<Void> original) {
		if (!SpreadSave.inAutoSave()) {
			original.call(chunks, flush);
			return;
		}
		long t = Util.getNanos();
		try {
			original.call(chunks, flush);
		} finally {
			SpreadSave.addChunkSaveNanos(Util.getNanos() - t);
		}
	}

	@WrapOperation(method = "save",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/entity/PersistentEntitySectionManager;autoSave()V"),
		require = 1)
	private void rozbThreads$timeEntitiesAutoSave(PersistentEntitySectionManager<Entity> mgr, Operation<Void> original) {
		if (!SpreadSave.inAutoSave()) {
			original.call(mgr);
			return;
		}
		long t = Util.getNanos();
		try {
			original.call(mgr);
		} finally {
			SpreadSave.addEntitiesNanos(Util.getNanos() - t);
		}
	}
}
