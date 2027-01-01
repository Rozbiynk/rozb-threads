package pw.rozb.mc.threads.area;

import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AreaNavigationSetTest {
	private static PathNavigation dummyNav() throws Exception {
		Field f = Unsafe.class.getDeclaredField("theUnsafe");
		f.setAccessible(true);
		Unsafe u = (Unsafe) f.get(null);
		return (PathNavigation) u.allocateInstance(net.minecraft.world.entity.ai.navigation.GroundPathNavigation.class);
	}

	@Test
	void delegatesBulkAndCollectionMethodsToBackingSet() throws Exception {
		AreaNavigationSet set = new AreaNavigationSet();
		PathNavigation a = dummyNav();
		PathNavigation b = dummyNav();
		assertTrue(set.addAll(List.of(a, b)));
		assertFalse(set.addAll(List.of(a, b)));
		assertEquals(2, set.size());

		List<PathNavigation> seen = new ArrayList<>();
		set.forEach(seen::add);
		assertEquals(2, seen.size());
		assertTrue(seen.contains(a) && seen.contains(b));

		List<PathNavigation> fromSpliterator = new ArrayList<>();
		set.spliterator().forEachRemaining(fromSpliterator::add);
		assertEquals(2, fromSpliterator.size());

		ReferenceOpenHashSet<PathNavigation> copy = set.clone();
		assertEquals(2, copy.size());
		assertTrue(copy.contains(a) && copy.contains(b));

		assertNotEquals(0, set.hashCode());
		assertEquals(System.identityHashCode(a) + System.identityHashCode(b), set.hashCode());
	}
}
