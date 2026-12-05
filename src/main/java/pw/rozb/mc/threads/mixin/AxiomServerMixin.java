package pw.rozb.mc.threads.mixin;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pw.rozb.mc.threads.AxiomPerms;

/**
 * Кэш прав Axiom (этап 0, п. 0.8), логика — в {@link AxiomPerms}. Цель — чужой мод, поэтому {@code @Pseudo} и имя
 * строкой: нет Axiom — миксин молча пропускается, в сводке «Axiom не найден». Типы Axiom при сборке не нужны:
 * результат {@code calculatePermissions} ({@code AxiomPermissionSet}) проходит как {@code Object}, приведение к типу
 * делает код, который Mixin вставляет в сам метод.
 *
 * <p>{@code calculatePermissions} — закрытый статический метод, который Axiom зовёт через свой кэш на тик
 * ({@code getPermissions}); {@code lambda$register$0} — его обработчик {@code END_SERVER_TICK} (обход всех игроков),
 * здесь только замер времени. Всё с {@code require = 0}: другая версия Axiom без этих методов сервер не роняет, а
 * {@code ThreadsMixinPlugin} отмечает «не применился».
 */
@Pseudo
@Mixin(targets = "com.moulberry.axiom.AxiomServer")
public abstract class AxiomServerMixin {
	@Inject(method = "calculatePermissions(Lnet/minecraft/server/level/ServerPlayer;)"
		+ "Lcom/moulberry/axiom/restrictions/AxiomPermissionSet;", at = @At("HEAD"), cancellable = true, require = 0)
	private static void rozbThreads$axiomPermHead(ServerPlayer player, CallbackInfoReturnable<Object> cir) {
		AxiomPerms.head(player, cir);
	}

	@Inject(method = "calculatePermissions(Lnet/minecraft/server/level/ServerPlayer;)"
		+ "Lcom/moulberry/axiom/restrictions/AxiomPermissionSet;", at = @At("RETURN"), require = 0)
	private static void rozbThreads$axiomPermReturn(ServerPlayer player, CallbackInfoReturnable<Object> cir) {
		AxiomPerms.ret(player, cir);
	}

	@Inject(method = "lambda$register$0(Lnet/minecraft/server/MinecraftServer;)V", at = @At("HEAD"), require = 0)
	private static void rozbThreads$axiomTickHead(MinecraftServer server, CallbackInfo ci) {
		AxiomPerms.tickHead();
	}

	@Inject(method = "lambda$register$0(Lnet/minecraft/server/MinecraftServer;)V", at = @At("RETURN"), require = 0)
	private static void rozbThreads$axiomTickReturn(MinecraftServer server, CallbackInfo ci) {
		AxiomPerms.tickReturn();
	}
}
