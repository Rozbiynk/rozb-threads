package pw.rozb.mc.threads.debugreport;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Тексты для отладочной отправки: очистка сообщений от того, что отправлять нельзя (имена в кавычках, UUID, адреса,
 * координаты), и сжатый стек. Чистая Java.
 *
 * <p>Сообщение исключения может нести что угодно: {@code Entity.toString} — имя игрока или питомца в кавычках и
 * координаты. Поэтому из сообщения уходят строки в кавычках, UUID, адреса IP и все числа длиннее одной цифры (одна
 * цифра остаётся: «шаг 0», «замок 3×3»); место — только индексом области в отдельных полях события.
 */
public final class DebugText {
	public static final int MAX_MSG = 300;
	public static final int MAX_FRAMES = 30;
	public static final int MAX_FRAME = 200;
	/** Строки static (brand, MOTD) — не длиннее. */
	public static final int MAX_STATIC = 512;

	private static final Pattern QUOTED = Pattern.compile("'[^']*'|\"[^\"]*\"|«[^»]*»");
	private static final Pattern UUID = Pattern.compile("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
	private static final Pattern IPV6 = Pattern.compile("(?i)\\b(?:[0-9a-f]{1,4}:){2,7}[0-9a-f]{0,4}\\b");
	private static final Pattern IPV4 = Pattern.compile("\\b\\d{1,3}(?:\\.\\d{1,3}){3}(?::\\d+)?\\b");
	private static final Pattern NUMBER = Pattern.compile("\\d+[.,]\\d+|\\d{2,}");
	private static final Pattern SPACES = Pattern.compile("\\s+");
	private static final Pattern FORMAT = Pattern.compile("§.?", Pattern.DOTALL);

	private DebugText() {
	}

	/** Сообщение без имён, UUID, адресов и координат, в одну строку, не длиннее {@link #MAX_MSG}. */
	public static String scrub(String s) {
		if (s == null || s.isEmpty()) return "";
		String t = QUOTED.matcher(s).replaceAll("'…'");
		t = UUID.matcher(t).replaceAll("<uuid>");
		t = IPV4.matcher(t).replaceAll("<ip>");
		t = IPV6.matcher(t).replaceAll("<ip>");
		t = NUMBER.matcher(t).replaceAll("#");
		t = SPACES.matcher(t).replaceAll(" ").strip();
		return clip(t, MAX_MSG);
	}

	/** Обрезать до {@code max} знаков (с «…» на конце, если обрезано); {@code null} — пустая строка. */
	public static String clip(String s, int max) {
		if (s == null) return "";
		return s.length() <= max ? s : s.substring(0, max - 1) + "…";
	}

	/** MOTD без кодов форматирования {@code §x}. */
	public static String plain(String motd) {
		return motd == null ? "" : FORMAT.matcher(motd).replaceAll("");
	}

	/**
	 * Исключение одной строкой: классы по цепочке причин и очищенное сообщение самой глубокой причины с сообщением.
	 * {@code IllegalStateException ← NullPointerException: …}.
	 */
	public static String throwable(Throwable t) {
		if (t == null) return "";
		StringBuilder sb = new StringBuilder();
		String msg = null;
		int depth = 0;
		for (Throwable c = t; c != null && depth < 8; c = c.getCause() == c ? null : c.getCause(), depth++) {
			if (depth > 0) sb.append(" ← ");
			sb.append(c.getClass().getSimpleName().isEmpty() ? c.getClass().getName() : c.getClass().getSimpleName());
			if (c.getMessage() != null && !c.getMessage().isBlank()) msg = c.getMessage();
		}
		if (msg != null) sb.append(": ").append(scrub(msg));
		return clip(sb.toString(), MAX_MSG);
	}

	/**
	 * Сжатый стек: до {@link #MAX_FRAMES} кадров вида {@code n.m.w.e.Mob.tick:123} (пакеты — первыми буквами), без
	 * кадров самой отладочной отправки и учёта нарушений сверху; повтор одного кадра подряд — одной строкой «×N». У
	 * причины — строка «caused by Класс» и её верхние кадры, пока есть место.
	 */
	public static List<String> stack(Throwable t) {
		List<String> out = new ArrayList<>();
		if (t == null) return out;
		frames(t.getStackTrace(), out, true);
		Throwable c = t.getCause();
		for (int depth = 0; c != null && c != t && depth < 4 && out.size() < MAX_FRAMES - 1; depth++, c = c.getCause()) {
			out.add("caused by " + c.getClass().getName());
			frames(c.getStackTrace(), out, false);
		}
		return out;
	}

	/** Сжатый стек из готовых кадров (стек потока, который снят не исключением). */
	public static List<String> stack(StackTraceElement[] frames) {
		List<String> out = new ArrayList<>();
		if (frames != null) frames(frames, out, true);
		return out;
	}

	/**
	 * Кадры из текстового отчёта о стеках (строки {@code \tat …}, как у таймаута фазы областей): только сами кадры, без
	 * остальных строк отчёта; до {@link #MAX_FRAMES}.
	 */
	public static List<String> stackFromReport(String report) {
		List<String> out = new ArrayList<>();
		if (report == null) return out;
		for (String line : report.split("\n")) {
			String l = line.strip();
			if (!l.startsWith("at ")) {
				// заголовок потока — только имя потока (номер области в отчёте есть, но место отправляем отдельными полями)
				if (!l.isEmpty() && l.startsWith("rozb-threads-") && out.size() < MAX_FRAMES) out.add("thread " + scrub(l.split(" ")[0]));
				continue;
			}
			if (out.size() >= MAX_FRAMES) break;
			out.add(clip(compactText(l.substring(3)), MAX_FRAME));
		}
		return out;
	}

	private static void frames(StackTraceElement[] fs, List<String> out, boolean skipOwn) {
		int i = 0;
		if (skipOwn) {
			while (i < fs.length && (own(fs[i].getClassName())
				|| fs[i].getClassName().equals("java.lang.Thread") && fs[i].getMethodName().equals("getStackTrace"))) i++;
			if (i == fs.length) i = 0;
		}
		String prev = null;
		int repeat = 0;
		for (; i < fs.length; i++) {
			String f = frame(fs[i]);
			if (f.equals(prev)) {
				repeat++;
				continue;
			}
			if (repeat > 0) {
				if (out.size() >= MAX_FRAMES) return;
				out.add("×" + (repeat + 1));
				repeat = 0;
			}
			if (out.size() >= MAX_FRAMES) return;
			out.add(f);
			prev = f;
		}
		if (repeat > 0 && out.size() < MAX_FRAMES) out.add("×" + (repeat + 1));
	}

	/** Кадры учёта нарушений и самой отправки — не о том, где случилось. */
	private static boolean own(String cls) {
		return cls.equals("pw.rozb.mc.threads.debugreport.DebugReporter") || cls.equals("pw.rozb.mc.threads.debugreport.DebugText")
			|| cls.equals("pw.rozb.mc.threads.ViolationLog")
			|| cls.equals("pw.rozb.mc.threads.area.AreaViolations");
	}

	static String frame(StackTraceElement e) {
		String s = abbreviate(e.getClassName()) + "." + e.getMethodName() + (e.getLineNumber() >= 0 ? ":" + e.getLineNumber() : "");
		return clip(s, MAX_FRAME);
	}

	/** {@code net.minecraft.world.entity.Mob} → {@code n.m.w.e.Mob}. */
	static String abbreviate(String cls) {
		int last = cls.lastIndexOf('.');
		if (last < 0) return cls;
		StringBuilder sb = new StringBuilder();
		int start = 0;
		while (start < last) {
			int dot = cls.indexOf('.', start);
			if (dot < 0 || dot > last) break;
			if (dot > start) sb.append(cls.charAt(start));
			sb.append('.');
			start = dot + 1;
		}
		return sb.append(cls, last + 1, cls.length()).toString();
	}

	/** Кадр из текста {@code a.b.C.m(C.java:12)} → {@code a.b.C.m:12} с сокращёнными пакетами. */
	static String compactText(String s) {
		int paren = s.indexOf('(');
		String head = paren < 0 ? s : s.substring(0, paren);
		// модуль перед кадром: «java.base/java.lang.Thread.run»
		int slash = head.lastIndexOf('/');
		if (slash >= 0) head = head.substring(slash + 1);
		String line = "";
		if (paren >= 0) {
			int colon = s.lastIndexOf(':');
			int close = s.lastIndexOf(')');
			if (colon > paren && close > colon) line = ":" + s.substring(colon + 1, close);
		}
		int dot = head.lastIndexOf('.');
		if (dot < 0) return head + line;
		return abbreviate(head.substring(0, dot)) + "." + head.substring(dot + 1) + line;
	}
}
