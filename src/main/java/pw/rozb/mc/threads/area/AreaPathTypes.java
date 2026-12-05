package pw.rozb.mc.threads.area;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.PathTypeCache;

import java.util.Iterator;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Кэш типов пути мира по областям : в поле
 * {@code ServerLevel.pathTypesByPosCache} стоит этот наследник. Ванильный кэш — два массива «позиция» и «тип» без
 * защиты: два потока, пишущие в одну ячейку, оставляли позицию одного и тип другого. Здесь у каждой области свой
 * ванильный кэш, выбирается он по позиции блока. Позицию читает и меняет только поток, который держит её в замке 3×3,
 * а такие потоки одновременно не работают — значит, у каждого кэша в любой момент один поток. Сам расчёт остаётся
 * ванильным {@code PathTypeCache} (со вставками Lithium в {@code WalkNodeEvaluator}).
 *
 * <p>Кэш области заводится при первом расчёте в ней и выбрасывается главным потоком вне фазы, если за период к нему не
 * обращались ({@link #tick}).
 */
public final class AreaPathTypes extends PathTypeCache {
	/** Период уборки в тиках мира. */
	static final int SWEEP_PERIOD = 1200;
	private static final int FRONT = 64;

	private static final class Cell {
		final long area;
		final PathTypeCache cache = new PathTypeCache();
		/** Обращались с прошлой уборки. Гонка записи безвредна: пишется только {@code true}, сбрасывает главный вне фазы. */
		boolean used = true;

		Cell(long area) {
			this.area = area;
		}
	}

	private final ConcurrentHashMap<Long, Cell> cells = new ConcurrentHashMap<>();
	/** Последние области без поиска в карте; ячейка неизменяема по ключу, поэтому гонка записи ссылок безвредна. */
	private final Cell[] front = new Cell[FRONT];
	private int ticks;

	private static int slot(long area) {
		return (AreaGrid.x(area) * 31 + AreaGrid.z(area)) & (FRONT - 1);
	}

	private Cell cell(BlockPos pos, boolean create) {
		long area = AreaGrid.ofChunk(pos.getX() >> 4, pos.getZ() >> 4, AreaRuntime.areaSize());
		int slot = slot(area);
		Cell c = front[slot];
		if (c == null || c.area != area) {
			c = create ? cells.computeIfAbsent(area, Cell::new) : cells.get(area);
			if (c == null) return null;
			front[slot] = c;
		}
		if (!c.used) c.used = true;
		return c;
	}

	@Override
	public PathType getOrCompute(BlockGetter level, BlockPos pos) {
		return cell(pos, true).cache.getOrCompute(level, pos);
	}

	@Override
	public void invalidate(BlockPos pos) {
		Cell c = cell(pos, false);
		if (c != null) c.cache.invalidate(pos);
	}

	/** Раз в тик мира, главный поток вне фазы: раз в период выбросить кэши областей, к которым не обращались. */
	public void tick() {
		if (++ticks < SWEEP_PERIOD) return;
		ticks = 0;
		sweep();
	}

	void sweep() {
		for (Iterator<Cell> it = cells.values().iterator(); it.hasNext();) {
			Cell c = it.next();
			if (c.used) {
				c.used = false;
				continue;
			}
			it.remove();
			int slot = slot(c.area);
			if (front[slot] == c) front[slot] = null;
		}
	}

	int size() {
		return cells.size();
	}
}
