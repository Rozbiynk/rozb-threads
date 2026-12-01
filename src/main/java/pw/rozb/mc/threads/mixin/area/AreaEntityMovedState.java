package pw.rozb.mc.threads.mixin.area;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.area.AreaMoved;
import pw.rozb.mc.threads.area.AreaMovedEntity;

import java.util.List;
import java.util.Set;

/**
 * Этап 2.2: место конца прошлого тика сущности, место до телепорта и состояние переноса ({@link AreaMovedEntity}).
 * Место пишет тот, кто тикал сущность, читает главный поток при раскладке; между ними барьер фазы.
 *
 * <p>Телепорт ваниль делает тремя методами: {@code snapTo} (команда без мира, высадка, телепорт питомца, случайный
 * телепорт эндермена и хоруса), {@code absSnapTo} и {@code teleportSetPosition} ({@code /tp}, жемчуг, переход в том же
 * мире). Перед ними запоминается место, если сущность уже тикала: телепорт посреди своего тика иначе не был бы виден —
 * место конца тика уже новое. Обычное движение ({@code move}, {@code setPos}) сюда не заходит.
 */
@Mixin(Entity.class)
public abstract class AreaEntityMovedState implements AreaMovedEntity {
	@Shadow
	@Final
	private List<?> finalMovementsThisTick;

	@Unique
	private double rozbThreads$tickedX = Double.NaN;
	@Unique
	private double rozbThreads$tickedZ = Double.NaN;
	@Unique
	private double rozbThreads$jumpX = Double.NaN;
	@Unique
	private double rozbThreads$jumpZ = Double.NaN;
	@Unique
	private Object rozbThreads$moved;

	@Override
	public double rozbThreads$tickedX() {
		return rozbThreads$tickedX;
	}

	@Override
	public double rozbThreads$tickedZ() {
		return rozbThreads$tickedZ;
	}

	@Override
	public void rozbThreads$ticked(double x, double z) {
		if (rozbThreads$jumpX == rozbThreads$jumpX) {
			// посреди тика был телепорт: раскладка сравнит место до него с новым
			rozbThreads$tickedX = rozbThreads$jumpX;
			rozbThreads$tickedZ = rozbThreads$jumpZ;
			rozbThreads$jumpX = Double.NaN;
			return;
		}
		rozbThreads$tickedX = x;
		rozbThreads$tickedZ = z;
	}

	@Override
	public void rozbThreads$jumpSeen() {
		rozbThreads$jumpX = Double.NaN;
	}

	/** Место до первого телепорта с прошлой раскладки; новая сущность (тика не было) — не телепорт, а появление. */
	@Unique
	private void rozbThreads$jump() {
		if (rozbThreads$jumpX != rozbThreads$jumpX && rozbThreads$tickedX == rozbThreads$tickedX) {
			Entity self = (Entity) (Object) this;
			rozbThreads$jumpX = self.getX();
			rozbThreads$jumpZ = self.getZ();
		}
	}

	@Inject(method = "snapTo(DDDFF)V", at = @At("HEAD"), require = 1)
	private void rozbThreads$snapTo(double x, double y, double z, float yRot, float xRot, CallbackInfo ci) {
		rozbThreads$jump();
	}

	@Inject(method = "absSnapTo(DDD)V", at = @At("HEAD"), require = 1)
	private void rozbThreads$absSnapTo(double x, double y, double z, CallbackInfo ci) {
		rozbThreads$jump();
	}

	@Inject(method = "teleportSetPosition(Lnet/minecraft/world/entity/PositionMoveRotation;Lnet/minecraft/world/entity/PositionMoveRotation;Ljava/util/Set;)V",
		at = @At("HEAD"), require = 1)
	private void rozbThreads$teleport(PositionMoveRotation current, PositionMoveRotation destination, Set<Relative> relatives, CallbackInfo ci) {
		rozbThreads$jump();
	}

	@Override
	public Object rozbThreads$moved() {
		return rozbThreads$moved;
	}

	@Override
	public void rozbThreads$moved(Object snapshot) {
		rozbThreads$moved = snapshot;
	}

	@Override
	public boolean rozbThreads$movementsInLock(long area, int areaSizeChunks, int margin) {
		for (Object o : finalMovementsThisTick) {
			AreaEntityMovementAccess m = (AreaEntityMovementAccess) o;
			if (!rozbThreads$in(area, m.rozbThreads$from(), areaSizeChunks, margin)
				|| !rozbThreads$in(area, m.rozbThreads$to(), areaSizeChunks, margin)) {
				return false;
			}
		}
		return true;
	}

	@Unique
	private static boolean rozbThreads$in(long area, Vec3 p, int size, int margin) {
		return AreaMoved.inLock(area, p.x, p.z, size, margin);
	}
}
