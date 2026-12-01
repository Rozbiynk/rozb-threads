package pw.rozb.mc.threads.mixin.area;

import net.minecraft.core.GlobalPos;
import net.minecraft.world.entity.animal.allay.Allay;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import pw.rozb.mc.threads.area.AllayNoteblock;

/**
 * Этап 2.2: последний известный ответ «на месте ли нотный блок тихони» для {@link AreaAllayNoteblockMixin}. Пишет его
 * главный поток на барьере, читает (и сбрасывает, отдав «нет») поток области, в которой тикает тихоня; фазы разделены
 * барьером, одновременного доступа нет.
 */
@Mixin(Allay.class)
public abstract class AreaAllayNoteblockState implements AllayNoteblock {
	@Unique
	private GlobalPos rozbThreads$noteblockPos;
	@Unique
	private boolean rozbThreads$noteblockThere;
	@Unique
	private long rozbThreads$noteblockAt;
	@Unique
	private boolean rozbThreads$noteblockPending;

	@Override
	public GlobalPos rozbThreads$noteblockPos() {
		return rozbThreads$noteblockPos;
	}

	@Override
	public boolean rozbThreads$noteblockThere() {
		return rozbThreads$noteblockThere;
	}

	@Override
	public long rozbThreads$noteblockAt() {
		return rozbThreads$noteblockAt;
	}

	@Override
	public void rozbThreads$noteblock(GlobalPos pos, boolean there, long at) {
		rozbThreads$noteblockPos = pos;
		rozbThreads$noteblockThere = there;
		rozbThreads$noteblockAt = at;
	}

	@Override
	public boolean rozbThreads$noteblockPending() {
		return rozbThreads$noteblockPending;
	}

	@Override
	public void rozbThreads$noteblockPending(boolean pending) {
		rozbThreads$noteblockPending = pending;
	}
}
