package pw.rozb.mc.threads.area;

import java.util.ArrayList;

/** Один обход дерева. При наличии игрока не проверяем переносы ни у одного пассажира. */
final class PassengerScan<T> extends ArrayList<T> {
	boolean collect(Iterable<T> passengers, Class<? extends T> player) {
		clear();
		for (T passenger : passengers) {
			if (player.isInstance(passenger)) {
				clear();
				return true;
			}
			add(passenger);
		}
		return false;
	}
}
