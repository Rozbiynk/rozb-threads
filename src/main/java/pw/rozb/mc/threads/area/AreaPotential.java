package pw.rozb.mc.threads.area;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.PotentialCalculator;

/**
 * Заряды спавна области : общая база мира, которую в фазе никто не меняет, плюс добавка
 * самой области — мобы, которых она заспавнила после последнего пересчёта. Ванильный список зарядов — обычный
 * {@code ArrayList}: общий на потоки он дал бы исключение в спавнере.
 */
public final class AreaPotential extends PotentialCalculator {
	private final PotentialCalculator base;

	public AreaPotential(PotentialCalculator base) {
		this.base = base;
	}

	@Override
	public double getPotentialEnergyChange(BlockPos pos, double charge) {
		return base.getPotentialEnergyChange(pos, charge) + super.getPotentialEnergyChange(pos, charge);
	}
}
