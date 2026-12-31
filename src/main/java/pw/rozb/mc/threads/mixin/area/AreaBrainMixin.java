package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.schedule.Activity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;
import java.util.Map;
import java.util.Set;
import pw.rozb.mc.threads.ForeignMixinGuards;
import pw.rozb.mc.threads.area.BrainFlatSnapshot;

/**
 * Плоский снимок активностей мозга ({@link BrainFlatSnapshot}) вместо вложенных карт:
 * <ul>
 *   <li>{@code startEachNonRunningBehavior}: один раз за тик разворачивает карту приоритетов в плоский массив
 *       {@code [activity, behaviors, ...]} и обходит его, минуя вложенные итераторы и проверки {@code isEmpty};</li>
 *   <li>{@code tickEachRunningBehavior}: подменяет список идущих давлений на сборку из того же снимка — только
 *       поведения со статусом {@code RUNNING}, без промежуточной коллекции ванили.</li>
 * </ul>
 * Снимок сбрасывается при изменении набора давлений ({@code addActivity}, {@code removeAllBehaviors}) и строится
 * лениво — при первом проходе за тик.
 *
 * <p>Несовместим с Lithium ({@code ai.task.launch.BrainMixin}): оба миксина перехватывают один и тот же обход
 * активностей по-разному, поэтому при загруженном Lithium миксин выключается в {@code ThreadsMixinPlugin}.
 */
@Mixin(value = Brain.class, priority = 1100)
public abstract class AreaBrainMixin<E extends LivingEntity> {
	@Shadow
	@Final
	private Map<Integer, Map<Activity, Set<BehaviorControl<? super E>>>> availableBehaviorsByPriority;

	@Shadow
	@Final
	private Set<Activity> activeActivities;

	@Unique
	private volatile Object[] rozbThreads$flatBehaviors;

	@Inject(method = "addActivity(Lnet/minecraft/world/entity/schedule/Activity;Lcom/google/common/collect/ImmutableList;Ljava/util/Set;Ljava/util/Set;)V", at = @At("RETURN"), require = 1)
	private void rozbThreads$invalidateOnAdd(CallbackInfo ci) {
		rozbThreads$flatBehaviors = null;
	}

	@Inject(method = "removeAllBehaviors()V", at = @At("RETURN"), require = 1)
	private void rozbThreads$invalidateOnRemoveAll(CallbackInfo ci) {
		rozbThreads$flatBehaviors = null;
	}

	/**
	 * Плоский снимок активностей за текущий тик: строится лениво и переиспользуется до следующей смены давлений.
	 *
	 * @return массив пар «деятельность — набор давлений», никогда не {@code null}
	 */
	@Unique
	private Object[] rozbThreads$flat() {
		Object[] flat = rozbThreads$flatBehaviors;
		if (flat == null) {
			flat = BrainFlatSnapshot.flatten(availableBehaviorsByPriority);
			rozbThreads$flatBehaviors = flat;
		}
		return flat;
	}

	@WrapMethod(method = "startEachNonRunningBehavior(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;)V", require = 1)
	private void rozbThreads$startFlat(ServerLevel level, E body, Operation<Void> original) {
		if (!ForeignMixinGuards.brainFastPathSafe()) {
			original.call(level, body);
			return;
		}
		Object[] flat = rozbThreads$flat();
		if (flat.length == 0) return;
		long time = level.getGameTime();
		for (int i = 0; i < flat.length; i += 2) {
			if (!activeActivities.contains((Activity) flat[i])) continue;
			for (Object raw : (Object[]) flat[i + 1]) {
				@SuppressWarnings("unchecked")
				BehaviorControl<? super E> behavior = (BehaviorControl<? super E>) raw;
				if (behavior.getStatus() == Behavior.Status.STOPPED) behavior.tryStart(level, body, time);
			}
		}
	}

	@WrapOperation(method = "tickEachRunningBehavior(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/ai/Brain;getRunningBehaviors()Ljava/util/List;"), require = 1)
	private List<BehaviorControl<? super E>> rozbThreads$runningFlat(Brain<E> self, Operation<List<BehaviorControl<? super E>>> original) {
		if (!ForeignMixinGuards.brainFastPathSafe()) return original.call(self);
		Object[] flat = rozbThreads$flat();
		if (flat.length == 0) return List.of();
		ObjectArrayList<BehaviorControl<? super E>> running = new ObjectArrayList<>();
		for (int i = 1; i < flat.length; i += 2) {
			for (Object raw : (Object[]) flat[i]) {
				@SuppressWarnings("unchecked")
				BehaviorControl<? super E> behavior = (BehaviorControl<? super E>) raw;
				if (behavior.getStatus() == Behavior.Status.RUNNING) running.add(behavior);
			}
		}
		return running;
	}
}