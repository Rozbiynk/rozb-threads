package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AreaStartupCheckTest {
	/** Пустой класс; аннотацию {@code @MixinMerged} в исходнике не поставить ({@code @Target({})}), поэтому класс — из ASM. */
	private static Class<?> scoreboard(String name, String... merged) {
		ClassWriter w = new ClassWriter(0);
		String internal = "pw/rozb/mc/threads/area/gen/" + name;
		w.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, internal, null, "java/lang/Object", null);
		for (int i = 0; i < merged.length; i += 2) {
			MethodVisitor m = w.visitMethod(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC, merged[i + 1], "()V", null, null);
			AnnotationVisitor a = m.visitAnnotation("Lorg/spongepowered/asm/mixin/transformer/meta/MixinMerged;", true);
			a.visit("mixin", merged[i]);
			a.visit("priority", 1000);
			a.visitEnd();
			m.visitCode();
			m.visitInsn(Opcodes.RETURN);
			m.visitMaxs(0, 0);
			m.visitEnd();
		}
		w.visitEnd();
		byte[] bytes = w.toByteArray();
		return new ClassLoader(AreaStartupCheckTest.class.getClassLoader()) {
			Class<?> define() {
				return defineClass(internal.replace('/', '.'), bytes, 0, bytes.length);
			}
		}.define();
	}

	@Test
	void teamsHandlersFound() {
		Class<?> c = scoreboard("Full",
			AreaStartupCheck.TEAMS, "wrapMethod$zza000$rozbThreads$addLater",
			AreaStartupCheck.TEAMS, "wrapMethod$zza001$rozbThreads$removeLater",
			"some.other.Mixin", "handler$zzb000$other");
		assertEquals(List.of(), AreaStartupCheck.problems(Object.class, Object.class, c));
	}

	@Test
	void missingTeamsHandlerIsProblem() {
		// один обработчик вшит, второй — нет; чужой миксин с тем же именем метода не в счёт
		Class<?> c = scoreboard("Half",
			AreaStartupCheck.TEAMS, "wrapMethod$zza000$rozbThreads$addLater",
			"some.other.Mixin", "rozbThreads$removeLater");
		List<String> problems = AreaStartupCheck.problems(Object.class, Object.class, c);
		assertEquals(1, problems.size(), problems.toString());
		assertTrue(problems.get(0).contains("rozbThreads$removeLater"), problems.get(0));
		assertTrue(!problems.get(0).contains("addLater"), problems.get(0));
	}

	@Test
	void unmixedScoreboardIsProblem() {
		List<String> problems = AreaStartupCheck.problems(Object.class, Object.class, Object.class);
		assertEquals(1, problems.size(), problems.toString());
		assertTrue(problems.get(0).contains("AreaTeamsMixin"), problems.get(0));
	}

	@Test
	void spawnSpeedupsChecked() {
		Class<?> full = scoreboard("Spawner",
			AreaStartupCheck.SPAWN, "wrapOperation$zza000$rozbThreads$nearestByGrid",
			AreaStartupCheck.SPAWN, "wrapOperation$zza001$rozbThreads$rememberMobs",
			AreaStartupCheck.SPAWN, "wrapOperation$zza002$rozbThreads$recallMobs");
		assertEquals(List.of(), AreaStartupCheck.speedups(full));
		// миксин отвалился целиком — в классе нет ни одного обработчика; чужой миксин с тем же именем не в счёт
		Class<?> none = scoreboard("BareSpawner", "some.other.Mixin", "rozbThreads$rememberMobs");
		assertEquals(List.of("rozbThreads$nearestByGrid", "rozbThreads$rememberMobs", "rozbThreads$recallMobs"),
			AreaStartupCheck.speedups(none));
	}

	@Test
	void neighborUpdaterChecked() {
		Class<?> full = scoreboard("Teams",
			AreaStartupCheck.TEAMS, "wrapMethod$zza000$rozbThreads$addLater",
			AreaStartupCheck.TEAMS, "wrapMethod$zza001$rozbThreads$removeLater");
		Class<?> neighbors = scoreboard("Neighbors", AreaStartupCheck.NEIGHBORS, "wrapMethod$zza000$rozbThreads$perThread");
		assertEquals(List.of(), AreaStartupCheck.problems(Object.class, Object.class, full, neighbors, List.of()));
		// миксин с полем @Shadow отвалился целиком: в классе нет его обработчика
		List<String> problems = AreaStartupCheck.problems(Object.class, Object.class, full, Object.class, List.of());
		assertEquals(1, problems.size(), problems.toString());
		assertTrue(problems.get(0).contains("AreaNeighborUpdaterMixin"), problems.get(0));
	}

	@Test
	void accessorsChecked() {
		assertEquals(List.of(), AreaStartupCheck.missing(List.of(
			new AreaStartupCheck.Accessor("java.util.ArrayList", java.util.List.class),
			new AreaStartupCheck.Accessor("java.util.HashMap", java.util.Map.class))));
		List<String> lost = AreaStartupCheck.missing(List.of(
			new AreaStartupCheck.Accessor("java.util.ArrayList", java.util.List.class),
			new AreaStartupCheck.Accessor("java.util.ArrayList", java.util.Map.class),
			new AreaStartupCheck.Accessor("no.such.Klass", java.util.List.class)));
		assertEquals(2, lost.size(), lost.toString());
		assertTrue(lost.get(0).contains("Map") && lost.get(0).contains("ArrayList"), lost.get(0));
		assertTrue(lost.get(1).contains("no.such.Klass"), lost.get(1));
	}

	@Test
	void lostAccessorIsProblem() {
		Class<?> full = scoreboard("Teams2",
			AreaStartupCheck.TEAMS, "wrapMethod$zza000$rozbThreads$addLater",
			AreaStartupCheck.TEAMS, "wrapMethod$zza001$rozbThreads$removeLater");
		List<String> problems = AreaStartupCheck.problems(Object.class, Object.class, full, null,
			List.of(new AreaStartupCheck.Accessor("java.lang.Object", Runnable.class)));
		assertEquals(1, problems.size(), problems.toString());
		assertTrue(problems.get(0).contains("Runnable"), problems.get(0));
	}
}
