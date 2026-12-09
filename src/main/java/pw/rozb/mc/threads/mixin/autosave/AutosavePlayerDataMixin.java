package pw.rozb.mc.threads.mixin.autosave;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.storage.PlayerDataStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pw.rozb.mc.threads.save.AsyncSave;

import java.nio.file.Path;
import java.nio.file.attribute.FileAttribute;
import java.util.Optional;

/**
 * Фоновая запись файлов игроков ({@code PlayerDataStorage.save}) во время планового автосохранения
 * ({@code autosave.asyncFiles}): исходный метод {@code save} выполняется целиком (все {@code @Inject} других модов
 * сохраняются), а сжатие GZIP и {@code Util.safeReplaceFile} уходят в очередь {@link AsyncSave}.
 */
@Mixin(PlayerDataStorage.class)
public abstract class AutosavePlayerDataMixin implements AsyncSave.PlayerDataHook {
	@WrapMethod(method = "save", require = 1)
	private void rozbThreads$wrapSave(Player player, Operation<Void> original) {
		if (!AsyncSave.shouldOffload()) AsyncSave.drain();
		try {
			original.call(player);
		} finally {
			AsyncSave.clearCapture();
		}
	}

	@WrapOperation(method = "save",
		at = @At(value = "INVOKE",
			target = "Ljava/nio/file/Files;createTempFile(Ljava/nio/file/Path;Ljava/lang/String;Ljava/lang/String;[Ljava/nio/file/attribute/FileAttribute;)Ljava/nio/file/Path;"),
		require = 1)
	private Path rozbThreads$deferTempFile(Path dir, String prefix, String suffix, FileAttribute<?>[] attrs,
			Operation<Path> original) {
		if (AsyncSave.shouldOffload()) return AsyncSave.beginCapture(dir, prefix, suffix);
		return original.call(dir, prefix, suffix, attrs);
	}

	@WrapOperation(method = "save",
		at = @At(value = "INVOKE",
			target = "Lnet/minecraft/nbt/NbtIo;writeCompressed(Lnet/minecraft/nbt/CompoundTag;Ljava/nio/file/Path;)V"),
		require = 1)
	private void rozbThreads$captureNbt(CompoundTag tag, Path path, Operation<Void> original) {
		if (AsyncSave.captureTag(path, tag)) return;
		original.call(tag, path);
	}

	@WrapOperation(method = "save",
		at = @At(value = "INVOKE",
			target = "Lnet/minecraft/util/Util;safeReplaceFile(Ljava/nio/file/Path;Ljava/nio/file/Path;Ljava/nio/file/Path;)V"),
		require = 1)
	private void rozbThreads$enqueueReplace(Path target, Path temp, Path backup, Operation<Void> original) {
		if (AsyncSave.finishCapture(temp, target, backup, false, true)) return;
		original.call(target, temp, backup);
	}

	@Inject(method = "load(Lnet/minecraft/server/players/NameAndId;)Ljava/util/Optional;", at = @At("HEAD"), require = 1)
	private void rozbThreads$loadBarrier(NameAndId id, CallbackInfoReturnable<Optional<CompoundTag>> cir) {
		AsyncSave.drain();
	}

	@Inject(method = "backup(Lnet/minecraft/server/players/NameAndId;Ljava/lang/String;)V", at = @At("HEAD"), require = 1)
	private void rozbThreads$backupBarrier(NameAndId id, String suffix, CallbackInfo ci) {
		AsyncSave.drain();
	}
}
