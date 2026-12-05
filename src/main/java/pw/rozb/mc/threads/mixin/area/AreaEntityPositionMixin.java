package pw.rozb.mc.threads.mixin.area;

import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityInLevelCallback;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.area.AreaGrid;
import pw.rozb.mc.threads.area.AreaPhase;
import pw.rozb.mc.threads.area.AreaRuntime;
import pw.rozb.mc.threads.area.AreaSpawn;
import pw.rozb.mc.threads.area.AreaViolations;

/**
 * Этап 2.2, точка проверки нарушений 4 : поток области ставит сущность в чанк
 * за пределами своего замка 3×3 — её секция, трекер и соседи там принадлежат другому потоку. Законные дальние
 * перемещения (телепорт питомца к владельцу) идут через барьер и сюда не попадают.
 *
 * <p>Здесь же — отметка для {@link AreaSpawn}: поток области сдвинул игрока (в фазе чанков такое делает разве что
 * высохшая грядка, и то по высоте), значит, раскладка игроков по клеткам могла устареть.
 */
@Mixin(Entity.class)
public abstract class AreaEntityPositionMixin {
	@Shadow
	private EntityInLevelCallback levelCallback;

	@Inject(method = "setPosRaw(DDD)V", at = @At("HEAD"), require = 1)
	private void rozbThreads$checkLock(double x, double y, double z, CallbackInfo ci) {
		if (!(Thread.currentThread() instanceof AreaPhase.Worker w) || !w.inWork()) return;
		// сущность ещё не в мире (конструктор ставит её в 0,0,0, потом её переносят на место) — замок её не касается
		if (levelCallback == EntityInLevelCallback.NULL) return;
		// игрок сдвинут потоком области по x или z: раскладка игроков для спавна устарела
		Entity self = (Entity) (Object) this;
		if (self instanceof ServerPlayer && (x != self.getX() || z != self.getZ())) AreaSpawn.playerMoved();
		int cx = SectionPos.blockToSectionCoord(x), cz = SectionPos.blockToSectionCoord(z);
		if (!AreaGrid.owns(w.area(), cx, cz, AreaRuntime.areaSize())) AreaViolations.chunk(w, cx, cz, "перемещение сущности "
			+ self.getType().toShortString());
	}
}
