package pw.rozb.mc.threads.mixin.area;

import net.minecraft.core.BlockPos;
import net.minecraft.util.random.Weighted;
import net.minecraft.util.random.WeightedList;
import net.minecraft.world.level.BaseSpawner;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.SpawnData;
import net.minecraft.world.level.storage.ValueInput;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.area.AreaRanges;
import pw.rozb.mc.threads.area.AreaSpawnerData;

/**
 * Этап 2.2: дальность спавнера из NBT ({@link AreaRanges}). {@code SpawnRange}
 * (до 32 767) задаёт, на сколько блоков от себя спавнер ставит моба и в какой коробке считает соседей; больше предела —
 * ограничивается при загрузке ({@code BaseSpawner.load}: чтение блок-сущности или вагонетки, {@code /data merge}), в
 * журнал — строка на вид спавнера. Блок-спавнер до этапа 3 тикает главный поток, вагонетка-спавнер — поток области.
 *
 * <p>{@code RequiredPlayerRange} не ограничивается: он только выбирает игроков из списка мира (чтение позиций), блоков и
 * секций за замком не трогает. Абсолютные координаты {@code Pos} в данных спавна предел обходят — такую
 * вагонетку-спавнер тикает главный поток ({@link AreaSpawnerData}, правило в {@code AreaEntities}).
 */
@Mixin(BaseSpawner.class)
public abstract class AreaSpawnerRangeMixin implements AreaSpawnerData {
	@Shadow
	private int spawnRange;
	@Shadow
	private @Nullable SpawnData nextSpawnData;
	@Shadow
	private WeightedList<SpawnData> spawnPotentials;

	@Inject(method = "load", at = @At("TAIL"), require = 1)
	private void rozbThreads$clampSpawnRange(@Nullable Level level, BlockPos pos, ValueInput input, CallbackInfo ci) {
		int clamped = AreaRanges.clampSpawnRange(spawnRange);
		if (clamped == spawnRange) return;
		// вид спавнера — класс, в котором объявлен его безымянный наследник: блок-сущность или вагонетка
		Class<?> owner = getClass().getEnclosingClass();
		// место не пишется: вагонетка грузит спавнер раньше, чем встаёт на своё место
		AreaRanges.spawnRangeClamped(owner != null ? owner.getSimpleName() : getClass().getName(), spawnRange, clamped);
		spawnRange = clamped;
	}

	@Override
	public boolean rozbThreads$absolutePos() {
		if (nextSpawnData != null && nextSpawnData.getEntityToSpawn().contains("Pos")) return true;
		for (Weighted<SpawnData> w : spawnPotentials.unwrap()) if (w.value().getEntityToSpawn().contains("Pos")) return true;
		return false;
	}
}
