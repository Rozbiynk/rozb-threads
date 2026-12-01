package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.NaturalSpawner;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import pw.rozb.mc.threads.area.AreaChunks;

/**
 * 26.3: {@code NaturalSpawner.createState} сам берёт сущности у мира ({@code level.getAllEntities()}), список больше не
 * приходит параметром. Счёт мобов по областям внутри ванильного обхода ({@code AreaChunks.Counting}) подставляет здесь
 * свою обёртку, а параллельный счёт узнаёт, какой список обходит ваниль (C2ME notickvd оборачивает этот же вызов фильтром
 * по дальности симуляции). Приоритет выше, чем у C2ME: наша обёртка — внешняя и получает уже отфильтрованный список.
 * Нет точки (метод переписан другим модом) — счёт идёт вторым обходом, как и раньше при несошедшейся сумме.
 */
@Mixin(value = NaturalSpawner.class, priority = 2000)
public abstract class AreaCreateStateEntitiesMixin {
	@WrapOperation(method = "createState", require = 0,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;getAllEntities()Ljava/lang/Iterable;"))
	private static Iterable<Entity> rozbThreads$createStateEntities(ServerLevel level, Operation<Iterable<Entity>> original) {
		return AreaChunks.createStateEntities(original.call(level));
	}
}
