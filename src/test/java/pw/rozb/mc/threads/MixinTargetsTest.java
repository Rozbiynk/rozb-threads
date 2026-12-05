package pw.rozb.mc.threads;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Сверка всех миксинов мода с байткодом игры той версии, под которую собран вариант (тест идёт и в {@code :threads} —
 * 26.3, и в {@code :mc-26.2}; классы игры и VMP — на пути классов теста). У миксинов мода {@code require = 0}
 * (по умолчанию в конфиге) и конфиг необязательный: вставка, чья точка не нашлась, при старте молча не встаёт — так в
 * 26.3 пропала памятка списка мобов ({@code NaturalSpawner.mobsAt} потерял параметр биома, а цель была записана под
 * 26.2). Здесь каждая цель проверяется так, как её ищет Mixin: метод по селектору, вызов и поле — по владельцу, имени и
 * дескриптору, номер вхождения ({@code ordinal}) — что столько вхождений есть; параметры обработчика
 * {@code @WrapOperation} и {@code @Redirect} — под сигнатуру вызова; {@code @Shadow}, {@code @Accessor},
 * {@code @Invoker}, {@code @Overwrite} — что член класса есть. Классы чужих модов, которых нет на пути классов (Lithium,
 * Carpet, C2ME, Axiom…), и методы, которые добавляют чужие миксины ({@code remap = false}), не проверяются.
 */
class MixinTargetsTest {
	private static final String MIXIN = "Lorg/spongepowered/asm/mixin/Mixin;";
	private static final String PSEUDO = "Lorg/spongepowered/asm/mixin/Pseudo;";
	private static final String SHADOW = "Lorg/spongepowered/asm/mixin/Shadow;";
	private static final String OVERWRITE = "Lorg/spongepowered/asm/mixin/Overwrite;";
	private static final String ACCESSOR = "Lorg/spongepowered/asm/mixin/gen/Accessor;";
	private static final String INVOKER = "Lorg/spongepowered/asm/mixin/gen/Invoker;";
	private static final String WRAP_OPERATION = "Lcom/llamalad7/mixinextras/injector/wrapoperation/WrapOperation;";
	private static final String REDIRECT = "Lorg/spongepowered/asm/mixin/injection/Redirect;";
	private static final String OPERATION = "Lcom/llamalad7/mixinextras/injector/wrapoperation/Operation;";
	/** Инжекторы: у всех есть {@code method}, у большинства — {@code at}. */
	private static final Set<String> INJECTORS = Set.of(
		"Lorg/spongepowered/asm/mixin/injection/Inject;",
		REDIRECT,
		"Lorg/spongepowered/asm/mixin/injection/ModifyArg;",
		"Lorg/spongepowered/asm/mixin/injection/ModifyArgs;",
		"Lorg/spongepowered/asm/mixin/injection/ModifyVariable;",
		"Lorg/spongepowered/asm/mixin/injection/ModifyConstant;",
		WRAP_OPERATION,
		"Lcom/llamalad7/mixinextras/injector/wrapmethod/WrapMethod;",
		"Lcom/llamalad7/mixinextras/injector/ModifyExpressionValue;",
		"Lcom/llamalad7/mixinextras/injector/ModifyReturnValue;",
		"Lcom/llamalad7/mixinextras/injector/v2/WrapWithCondition;",
		"Lcom/llamalad7/mixinextras/injector/WrapWithCondition;",
		"Lcom/llamalad7/mixinextras/injector/ModifyReceiver;");

	private final ClassLoader loader = MixinTargetsTest.class.getClassLoader();
	private final Map<String, ClassNode> cache = new HashMap<>();
	/** Проверено целей (для самопроверки теста: он не должен пройти, ничего не проверив). */
	private int checked;
	private final List<String> skipped = new ArrayList<>();

	@Test
	void everyMixinTargetExistsInThisMinecraft() throws IOException {
		List<String> problems = new ArrayList<>();
		List<String> mixins = mixins();
		assertTrue(mixins.size() > 50, "список миксинов не прочитан");
		for (String mixin : mixins) {
			if (ThreadsMixinPlugin.notForThisVersion(mixin)) {
				skipped.add(mixin + " (не для этой версии)");
				continue;
			}
			checkMixin(mixin, problems);
		}
		System.out.println("MixinTargetsTest: проверено целей " + checked + ", пропущено " + skipped.size() + ": " + skipped);
		assertTrue(checked > 200, "проверено слишком мало целей: " + checked);
		assertEquals(List.of(), problems, "цели миксинов, которых нет в игре этой версии");
	}

	/** Точка, ради которой тест появился: оба вызова {@code mobsAt} — под дескриптором этой версии. */
	@Test
	void mobsAtTargetMatchesThisVersion() {
		ClassNode spawner = node("net/minecraft/world/level/NaturalSpawner");
		assertTrue(ThreadsMixinPlugin.calls(spawner, ThreadsMixinPlugin.RANDOM_MOB_AT, ThreadsMixinPlugin.RANDOM_MOB_AT_DESC,
			McTargets.MOBS_AT));
		assertTrue(ThreadsMixinPlugin.calls(spawner, ThreadsMixinPlugin.CAN_SPAWN_MOB_AT, ThreadsMixinPlugin.CAN_SPAWN_MOB_AT_DESC,
			McTargets.MOBS_AT));
		assertTrue(ThreadsMixinPlugin.calls(spawner, ThreadsMixinPlugin.SPAWN_POSITION, ThreadsMixinPlugin.SPAWN_POSITION_DESC,
			ThreadsMixinPlugin.GET_NEAREST_PLAYER));
		// та же цель под другим дескриптором (другая версия игры) — точки нет: проверка по одному имени её бы пропустила
		String other = McTargets.MOBS_AT.contains("Holder;")
			? McTargets.MOBS_AT.replace("Lnet/minecraft/core/Holder;", "")
			: McTargets.MOBS_AT.replace(")Lnet/minecraft/util/random/WeightedList;", "Lnet/minecraft/core/Holder;)Lnet/minecraft/util/random/WeightedList;");
		assertFalse(ThreadsMixinPlugin.calls(spawner, ThreadsMixinPlugin.RANDOM_MOB_AT, ThreadsMixinPlugin.RANDOM_MOB_AT_DESC, other));
		assertFalse(ThreadsMixinPlugin.calls(spawner, ThreadsMixinPlugin.CAN_SPAWN_MOB_AT, ThreadsMixinPlugin.CAN_SPAWN_MOB_AT_DESC, other));
	}

	/** Полные цели в проверках {@code ThreadsMixinPlugin} совпадают с игрой (иначе он ложно писал бы «не встала»). */
	@Test
	void pluginCallChecksMatchThisVersion() {
		ClassNode chunkCache = node("net/minecraft/server/level/ServerChunkCache");
		assertTrue(ThreadsMixinPlugin.calls(chunkCache, ThreadsMixinPlugin.TICK_CHUNKS, ThreadsMixinPlugin.TICK_CHUNKS_DESC,
			ThreadsMixinPlugin.CREATE_STATE_CALL));
		ClassNode mobCounts = node("net/minecraft/world/level/LocalMobCapCalculator$MobCounts");
		assertTrue(ThreadsMixinPlugin.calls(mobCounts, ThreadsMixinPlugin.MOB_COUNTS_CAN_SPAWN, ThreadsMixinPlugin.MOB_COUNTS_CAN_SPAWN_DESC,
			ThreadsMixinPlugin.MAX_INSTANCES));
		ClassNode listener = node("net/minecraft/server/network/ServerCommonPacketListenerImpl");
		assertTrue(ThreadsMixinPlugin.calls(listener, ThreadsMixinPlugin.SEND, ThreadsMixinPlugin.SEND_DESC, ThreadsMixinPlugin.IS_SAME_THREAD));
		for (var e : ThreadsMixinPlugin.DRY_RUN.entrySet()) {
			String target = targetOf(e.getKey());
			ClassNode cls = node(target);
			for (String[] p : e.getValue()) {
				boolean ok = p.length == 3 ? ThreadsMixinPlugin.has(cls, p[1], p[2]) : ThreadsMixinPlugin.calls(cls, p[1], p[2], p[3]);
				assertTrue(ok, "сухой прогон " + p[0] + ": нет в " + target);
			}
		}
		ClassNode vmp = cache("com/ishland/vmp/common/playerwatching/NearbyEntityTracking");
		if (vmp != null) {
			assertTrue(ThreadsMixinPlugin.calls(vmp, ThreadsMixinPlugin.HANDLE_TRACKER, ThreadsMixinPlugin.HANDLE_TRACKER_DESC,
				ThreadsMixinPlugin.IN_TICKING_RANGE));
			assertTrue(ThreadsMixinPlugin.calls(vmp, ThreadsMixinPlugin.TICK_STAGING, "()V", ThreadsMixinPlugin.IN_TICKING_RANGE));
			assertTrue(ThreadsMixinPlugin.calls(vmp, ThreadsMixinPlugin.TICK_STAGING, "()V", ThreadsMixinPlugin.SET_TRACKED_SECTION));
			assertTrue(ThreadsMixinPlugin.has(vmp, ThreadsMixinPlugin.TRACKER_TICK, ThreadsMixinPlugin.TRACKER_TICK_DESC));
		}
	}

	@Test
	void callsComparesFullDescriptor() {
		ClassNode cls = new ClassNode();
		cls.name = "T";
		MethodNode m = new MethodNode(Opcodes.ACC_STATIC, "m", "()V", null, null);
		m.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "a/B", "c", "(I)V", false));
		cls.methods.add(m);
		assertTrue(ThreadsMixinPlugin.calls(cls, "m", "()V", "La/B;c(I)V"));
		assertFalse(ThreadsMixinPlugin.calls(cls, "m", "()V", "La/B;c(J)V"));
		assertFalse(ThreadsMixinPlugin.calls(cls, "m", "()V", "La/C;c(I)V"));
		assertFalse(ThreadsMixinPlugin.calls(cls, "m", "(I)V", "La/B;c(I)V"));
	}

	private void checkMixin(String mixin, List<String> problems) throws IOException {
		ClassNode mx = cache(mixin.replace('.', '/'));
		if (mx == null) {
			problems.add(mixin + ": класса миксина нет");
			return;
		}
		AnnotationNode m = annotation(mx.invisibleAnnotations, MIXIN);
		if (m == null) {
			problems.add(mixin + ": нет @Mixin");
			return;
		}
		boolean pseudo = annotation(mx.invisibleAnnotations, PSEUDO) != null;
		List<String> targets = new ArrayList<>();
		for (Object t : list(value(m, "value"))) targets.add(((Type) t).getInternalName());
		for (Object t : list(value(m, "targets"))) targets.add(((String) t).replace('.', '/'));
		for (String target : targets) {
			ClassNode cls = cache(target);
			if (cls == null) {
				// чужой мод вне пути классов теста; класс игры обязан быть
				if (!pseudo && target.startsWith("net/minecraft/")) problems.add(mixin + ": нет класса " + target);
				else skipped.add(mixin + " → " + target.substring(target.lastIndexOf('/') + 1));
				continue;
			}
			String where = mixin.substring(mixin.lastIndexOf('.') + 1) + " → " + target.substring(target.lastIndexOf('/') + 1);
			for (MethodNode h : mx.methods) checkMember(where, cls, h, problems);
			for (FieldNode f : mx.fields) {
				AnnotationNode s = annotation(f.invisibleAnnotations, SHADOW);
				if (s == null || Boolean.FALSE.equals(value(s, "remap"))) continue;
				String prefix = (String) value(s, "prefix");
				String name = strip(f.name, prefix == null ? "shadow$" : prefix);
				checked++;
				if (field(cls, name, f.desc) == null) problems.add(where + ": @Shadow поля " + name + " " + f.desc + " нет");
			}
		}
	}

	private void checkMember(String where, ClassNode cls, MethodNode h, List<String> problems) {
		List<AnnotationNode> all = new ArrayList<>();
		if (h.invisibleAnnotations != null) all.addAll(h.invisibleAnnotations);
		if (h.visibleAnnotations != null) all.addAll(h.visibleAnnotations);
		for (AnnotationNode a : all) {
			boolean remap = !Boolean.FALSE.equals(value(a, "remap"));
			if (a.desc.equals(SHADOW) || a.desc.equals(OVERWRITE)) {
				if (!remap) continue;
				String prefix = (String) value(a, "prefix");
				String name = a.desc.equals(SHADOW) ? strip(h.name, prefix == null ? "shadow$" : prefix) : h.name;
				checked++;
				if (methodInHierarchy(cls, name, h.desc) == null) {
					problems.add(where + ": " + (a.desc.equals(SHADOW) ? "@Shadow" : "@Overwrite") + " метода " + name + h.desc + " нет");
				}
			} else if (a.desc.equals(ACCESSOR)) {
				checked++;
				String name = (String) value(a, "value");
				List<String> names = name != null ? List.of(name) : memberNames(h.name, "get", "is", "set");
				if (names.stream().noneMatch(n -> hasField(cls, n))) problems.add(where + ": @Accessor " + h.name + " — поля " + names + " нет");
			} else if (a.desc.equals(INVOKER)) {
				checked++;
				String name = (String) value(a, "value");
				List<String> names = name != null ? List.of(name) : memberNames(h.name, "call", "invoke", "new", "create");
				Type t = Type.getMethodType(h.desc);
				boolean ok = names.stream().anyMatch(n -> {
					if (n.equals("<init>") || h.name.startsWith("new") || h.name.startsWith("create")) {
						if (method(cls, "<init>", Type.getMethodDescriptor(Type.VOID_TYPE, t.getArgumentTypes())) != null) return true;
					}
					return cls.methods.stream().anyMatch(mm -> mm.name.equals(n) && mm.desc.equals(h.desc));
				});
				if (!ok) problems.add(where + ": @Invoker " + h.name + h.desc + " — метода " + names + " нет");
			} else if (INJECTORS.contains(a.desc)) {
				for (Object sel : list(value(a, "method"))) checkInjector(where, cls, h, a, (String) sel, remap, problems);
			}
		}
	}

	private void checkInjector(String where, ClassNode cls, MethodNode h, AnnotationNode a, String selector, boolean remap,
			List<String> problems) {
		String sel = selector;
		if (sel.startsWith("L") && sel.indexOf(';') > 0 && sel.indexOf(';') < (sel.contains("(") ? sel.indexOf('(') : sel.length())) {
			sel = sel.substring(sel.indexOf(';') + 1);
		}
		// «имя*» — все перегрузки с этим именем
		if (sel.endsWith("*")) sel = sel.substring(0, sel.length() - 1);
		int paren = sel.indexOf('(');
		String name = paren < 0 ? sel : sel.substring(0, paren);
		String desc = paren < 0 ? null : sel.substring(paren);
		List<MethodNode> found = new ArrayList<>();
		for (MethodNode mm : cls.methods) {
			if (!mm.name.equals(name)) continue;
			if (desc != null && !(desc.contains(")") ? mm.desc.equals(desc) : mm.desc.startsWith(desc))) continue;
			found.add(mm);
		}
		String what = where + ": " + h.name + " → " + selector;
		checked++;
		if (found.isEmpty()) {
			// метод добавляет чужой миксин (Carpet, Lithium) — его в байткоде игры нет
			if (remap) problems.add(what + " — метода нет");
			return;
		}
		List<AnnotationNode> ats = new ArrayList<>();
		Object at = value(a, "at");
		if (at instanceof AnnotationNode n) ats.add(n);
		else for (Object o : list(at)) ats.add((AnnotationNode) o);
		for (AnnotationNode at1 : ats) checkAt(what, found, h, a, at1, problems);
	}

	private void checkAt(String what, List<MethodNode> methods, MethodNode h, AnnotationNode injector, AnnotationNode at,
			List<String> problems) {
		String kind = (String) value(at, "value");
		String target = (String) value(at, "target");
		Integer ordinal = (Integer) value(at, "ordinal");
		boolean sliced = value(injector, "slice") != null || value(at, "slice") != null;
		if (kind == null || target == null || target.isEmpty()) return;
		int matches = 0;
		AbstractInsnNode first = null;
		switch (kind) {
			case "INVOKE", "INVOKE_ASSIGN", "INVOKE_STRING" -> {
				String[] ref = memberRef(target);
				for (MethodNode m : methods) for (AbstractInsnNode i : m.instructions) {
					if (i instanceof MethodInsnNode c && (ref[0] == null || c.owner.equals(ref[0])) && c.name.equals(ref[1])
						&& (ref[2] == null || c.desc.equals(ref[2]))) {
						if (first == null) first = c;
						matches++;
					}
				}
			}
			case "FIELD" -> {
				String[] ref = memberRef(target);
				Integer opcode = (Integer) value(at, "opcode");
				for (MethodNode m : methods) for (AbstractInsnNode i : m.instructions) {
					if (i instanceof FieldInsnNode f && (ref[0] == null || f.owner.equals(ref[0])) && f.name.equals(ref[1])
						&& (ref[2] == null || f.desc.equals(ref[2])) && (opcode == null || f.getOpcode() == opcode)) {
						matches++;
					}
				}
			}
			case "NEW" -> {
				String type = target.startsWith("L") && target.endsWith(";") ? target.substring(1, target.length() - 1) : target;
				for (MethodNode m : methods) for (AbstractInsnNode i : m.instructions) {
					if (i instanceof TypeInsnNode t && t.getOpcode() == Opcodes.NEW && t.desc.equals(type)) matches++;
				}
			}
			default -> {
				return;
			}
		}
		checked++;
		if (matches == 0) {
			problems.add(what + " — нет " + kind + " " + target);
			return;
		}
		if (ordinal != null && ordinal >= 0 && !sliced && matches <= ordinal) {
			problems.add(what + " — " + kind + " " + target + ": вхождений " + matches + ", а ordinal " + ordinal);
		}
		if (first instanceof MethodInsnNode call) checkHandler(what, h, injector, call, problems);
	}

	/** Параметры обработчика {@code @WrapOperation}/{@code @Redirect} вызова: получатель, аргументы вызова, затем свои. */
	private static void checkHandler(String what, MethodNode h, AnnotationNode injector, MethodInsnNode call, List<String> problems) {
		boolean wrap = injector.desc.equals(WRAP_OPERATION);
		if (!wrap && !injector.desc.equals(REDIRECT)) return;
		List<Type> expected = new ArrayList<>();
		if (call.getOpcode() != Opcodes.INVOKESTATIC) expected.add(Type.getObjectType(call.owner));
		expected.addAll(Arrays.asList(Type.getArgumentTypes(call.desc)));
		if (wrap) expected.add(Type.getType(OPERATION));
		List<Type> actual = Arrays.asList(Type.getArgumentTypes(h.desc));
		boolean ok = actual.size() >= expected.size() && actual.subList(0, expected.size()).equals(expected)
			&& Type.getReturnType(h.desc).equals(Type.getReturnType(call.desc));
		if (!ok) problems.add(what + " — обработчик " + h.desc + " не под вызов " + call.owner + "." + call.name + call.desc);
	}

	/** {@code Lвладелец;имя(дескриптор)} или {@code Lвладелец;имя:тип} → [владелец, имя, дескриптор]; части может не быть. */
	private static String[] memberRef(String target) {
		String owner = null, rest = target;
		int semi = target.indexOf(';');
		if (target.startsWith("L") && semi > 0) {
			owner = target.substring(1, semi);
			rest = target.substring(semi + 1);
		}
		int paren = rest.indexOf('('), colon = rest.indexOf(':');
		if (paren >= 0) return new String[]{owner, rest.substring(0, paren), rest.substring(paren)};
		if (colon >= 0) return new String[]{owner, rest.substring(0, colon), rest.substring(colon + 1)};
		return new String[]{owner, rest, null};
	}

	private static List<String> memberNames(String method, String... prefixes) {
		for (String p : prefixes) {
			if (method.startsWith(p) && method.length() > p.length()) {
				String raw = method.substring(p.length());
				// rozbThreads$ и прочие префиксы своих имён Mixin не снимает — имя после приставки целиком
				return List.of(Character.toLowerCase(raw.charAt(0)) + raw.substring(1), raw);
			}
		}
		return List.of(method);
	}

	private static String strip(String name, String prefix) {
		return name.startsWith(prefix) ? name.substring(prefix.length()) : name;
	}

	private boolean hasField(ClassNode cls, String name) {
		return cls.fields.stream().anyMatch(f -> f.name.equals(name));
	}

	private static FieldNode field(ClassNode cls, String name, String desc) {
		for (FieldNode f : cls.fields) if (f.name.equals(name) && f.desc.equals(desc)) return f;
		return null;
	}

	private static MethodNode method(ClassNode cls, String name, String desc) {
		for (MethodNode m : cls.methods) if (m.name.equals(name) && m.desc.equals(desc)) return m;
		return null;
	}

	private MethodNode methodInHierarchy(ClassNode cls, String name, String desc) {
		for (ClassNode c = cls; c != null; c = c.superName == null ? null : cache(c.superName)) {
			MethodNode m = method(c, name, desc);
			if (m != null) return m;
		}
		return null;
	}

	private String targetOf(String mixin) {
		ClassNode mx = cache(mixin.replace('.', '/'));
		AnnotationNode m = annotation(mx.invisibleAnnotations, MIXIN);
		for (Object t : list(value(m, "value"))) return ((Type) t).getInternalName();
		for (Object t : list(value(m, "targets"))) return ((String) t).replace('.', '/');
		throw new AssertionError("у " + mixin + " нет цели");
	}

	private ClassNode node(String internal) {
		ClassNode n = cache(internal);
		assertTrue(n != null, "нет класса " + internal);
		return n;
	}

	private ClassNode cache(String internal) {
		return cache.computeIfAbsent(internal, k -> {
			try (InputStream in = loader.getResourceAsStream(k + ".class")) {
				if (in == null) return null;
				ClassNode n = new ClassNode();
				new ClassReader(in.readAllBytes()).accept(n, ClassReader.SKIP_FRAMES);
				return n;
			} catch (IOException e) {
				throw new RuntimeException(e);
			}
		});
	}

	private List<String> mixins() throws IOException {
		String json;
		try (InputStream in = loader.getResourceAsStream("rozb_threads.mixins.json")) {
			json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		Matcher pkg = Pattern.compile("\"package\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
		assertTrue(pkg.find());
		Matcher arr = Pattern.compile("\"mixins\"\\s*:\\s*\\[([^\\]]*)]").matcher(json);
		assertTrue(arr.find());
		List<String> out = new ArrayList<>();
		Matcher s = Pattern.compile("\"([^\"]+)\"").matcher(arr.group(1));
		while (s.find()) out.add(pkg.group(1) + "." + s.group(1));
		return out;
	}

	private static AnnotationNode annotation(List<AnnotationNode> list, String desc) {
		if (list == null) return null;
		for (AnnotationNode a : list) if (a.desc.equals(desc)) return a;
		return null;
	}

	private static Object value(AnnotationNode a, String name) {
		if (a.values == null) return null;
		for (int i = 0; i + 1 < a.values.size(); i += 2) if (name.equals(a.values.get(i))) return a.values.get(i + 1);
		return null;
	}

	private static List<?> list(Object v) {
		if (v == null) return List.of();
		return v instanceof List<?> l ? l : List.of(v);
	}
}
