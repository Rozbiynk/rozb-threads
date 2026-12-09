package pw.rozb.mc.threads.mixin.autosave;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.serialization.Dynamic;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.apache.commons.io.function.IORunnable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pw.rozb.mc.threads.save.AsyncSave;

import java.nio.file.Path;
import java.nio.file.attribute.FileAttribute;
import java.util.function.Consumer;

/**
 * Фоновая запись метаданных мира ({@code level.dat} / {@code level.dat_old}) во время планового автосохранения
 * ({@code autosave.asyncFiles}) и защитные барьеры перед чтением, бэкапом, правкой и закрытием сессии мира.
 */
@Mixin(LevelStorageSource.LevelStorageAccess.class)
public abstract class AutosaveLevelStorageMixin implements AsyncSave.LevelStorageHook {
	@WrapMethod(method = "saveLevelData(Lnet/minecraft/nbt/CompoundTag;)V", require = 1)
	private void rozbThreads$wrapSaveLevel(CompoundTag tag, Operation<Void> original) {
		if (!AsyncSave.shouldOffload()) AsyncSave.drain();
		try {
			original.call(tag);
		} finally {
			AsyncSave.clearCapture();
		}
	}

	@WrapOperation(method = "saveLevelData(Lnet/minecraft/nbt/CompoundTag;)V",
		at = @At(value = "INVOKE",
			target = "Ljava/nio/file/Files;createTempFile(Ljava/nio/file/Path;Ljava/lang/String;Ljava/lang/String;[Ljava/nio/file/attribute/FileAttribute;)Ljava/nio/file/Path;"),
		require = 1)
	private Path rozbThreads$deferTempFile(Path dir, String prefix, String suffix, FileAttribute<?>[] attrs,
			Operation<Path> original) {
		if (AsyncSave.shouldOffload()) return AsyncSave.beginCapture(dir, prefix, suffix);
		return original.call(dir, prefix, suffix, attrs);
	}

	@WrapOperation(method = "saveLevelData(Lnet/minecraft/nbt/CompoundTag;)V",
		at = @At(value = "INVOKE",
			target = "Lnet/minecraft/nbt/NbtIo;writeCompressed(Lnet/minecraft/nbt/CompoundTag;Ljava/nio/file/Path;)V"),
		require = 1)
	private void rozbThreads$captureNbt(CompoundTag tag, Path path, Operation<Void> original) {
		if (AsyncSave.captureTag(path, tag)) return;
		original.call(tag, path);
	}

	@WrapOperation(method = "saveLevelData(Lnet/minecraft/nbt/CompoundTag;)V",
		at = @At(value = "INVOKE",
			target = "Lnet/minecraft/util/Util;safeReplaceFile(Ljava/nio/file/Path;Ljava/nio/file/Path;Ljava/nio/file/Path;)V"),
		require = 1)
	private void rozbThreads$enqueueReplace(Path target, Path temp, Path backup, Operation<Void> original) {
		if (AsyncSave.finishCapture(temp, target, backup, true, false)) return;
		original.call(target, temp, backup);
	}

	@Inject(method = "close()V", at = @At("HEAD"), require = 1)
	private void rozbThreads$closeBarrier(CallbackInfo ci) {
		AsyncSave.drain();
	}

	@Inject(method = "makeWorldBackup()J", at = @At("HEAD"), require = 1)
	private void rozbThreads$backupBarrier(CallbackInfoReturnable<Long> cir) {
		AsyncSave.drain();
	}

	@Inject(method = "getUnfixedDataTag(Z)Lcom/mojang/serialization/Dynamic;", at = @At("HEAD"), require = 1)
	private void rozbThreads$readBarrier(boolean old, CallbackInfoReturnable<Dynamic<?>> cir) {
		AsyncSave.drain();
	}

	@Inject(method = "modifyLevelDataWithoutDatafix(Ljava/util/function/Consumer;)V", at = @At("HEAD"), require = 1)
	private void rozbThreads$modifyBarrier(Consumer<CompoundTag> edit, CallbackInfo ci) {
		AsyncSave.drain();
	}

	@Inject(method = "deleteLevel()V", at = @At("HEAD"), require = 1)
	private void rozbThreads$deleteBarrier(CallbackInfo ci) {
		AsyncSave.drain();
	}

	@Inject(method = "restoreLevelDataFromOld()Z", at = @At("HEAD"), require = 1)
	private void rozbThreads$restoreBarrier(CallbackInfoReturnable<Boolean> cir) {
		AsyncSave.drain();
	}

	@Inject(method = "releaseTemporarilyAndRun(Lorg/apache/commons/io/function/IORunnable;)V", at = @At("HEAD"), require = 1)
	private void rozbThreads$releaseBarrier(IORunnable runnable, CallbackInfo ci) {
		AsyncSave.drain();
	}
}
