package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.allay.AllayAi;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import pw.rozb.mc.threads.area.AllayNoteblock;
import pw.rozb.mc.threads.area.AreaBarrier;
import pw.rozb.mc.threads.area.AreaGrid;
import pw.rozb.mc.threads.area.AreaPhase;
import pw.rozb.mc.threads.area.AreaRuntime;

/**
 * Этап 2.2: тихоня с предметом проверяет, на месте ли полюбившийся нотный блок, — читает блок до 1024 блоков от себя
 * . Если его чанк вне замка 3×3 области, чтение делает главный поток на барьере,
 * а поток области берёт последний известный ответ по этой позиции; ответа ещё нет — считается, что блок на месте.
 * Ответ «нет» в ванили стирает память о блоке, поэтому без проверки его не дают: тихоня летит к блоку, и не позже
 * следующей проверки после барьера получает настоящий ответ. «Нет» отдаётся один раз и только с прошлого барьера
 * ({@link AllayNoteblock#gone}), более старый ответ — снова проверка. Отличие от ванили — запаздывание на одну проверку.
 */
@Mixin(AllayAi.class)
public abstract class AreaAllayNoteblockMixin {
	@WrapOperation(method = "shouldDepositItemsAtLikedNoteblock", require = 1, at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/Level;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"))
	private static BlockState rozbThreads$farNoteblock(Level level, BlockPos pos, Operation<BlockState> original,
		@Local(argsOnly = true) LivingEntity allay, @Local(argsOnly = true) GlobalPos noteblock) {
		if (!(Thread.currentThread() instanceof AreaPhase.Worker w) || !w.inWork() || AreaGrid.owns(w.area(),
			SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ()), AreaRuntime.areaSize())
			|| !(allay instanceof AllayNoteblock state)) {
			return original.call(level, pos);
		}
		boolean same = noteblock.equals(state.rozbThreads$noteblockPos());
		if (AllayNoteblock.gone(same, state.rozbThreads$noteblockThere(), state.rozbThreads$noteblockAt(), level.getGameTime())) {
			// ваниль следом стирает память о блоке: ответ израсходован. Иначе после «сломали и поставили в ту же точку»
			// тихоня снова полюбит блок и получит старое «нет»
			state.rozbThreads$noteblock(null, false, 0);
			return Blocks.AIR.defaultBlockState();
		}
		if (!state.rozbThreads$noteblockPending()) {
			state.rozbThreads$noteblockPending(true);
			AreaBarrier.world(() -> {
				state.rozbThreads$noteblockPending(false);
				if (allay.isRemoved()) return;
				Level now = allay.level();
				state.rozbThreads$noteblock(noteblock, now.dimension() == noteblock.dimension()
					&& now.getBlockState(noteblock.pos()).is(Blocks.NOTE_BLOCK), now.getGameTime());
			});
		}
		return Blocks.NOTE_BLOCK.defaultBlockState();
	}
}
