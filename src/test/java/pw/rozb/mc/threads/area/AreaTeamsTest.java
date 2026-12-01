package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class AreaTeamsTest {
	/** Табло в миниатюре: команды по имени и команда держателя. */
	private final Map<String, Object> teams = new HashMap<>();
	private final Map<String, Object> byPlayer = new HashMap<>();

	private Runnable add(String player, Object team, String name) {
		return AreaTeams.addLater(teams::get, name, team, () -> byPlayer.put(player, team));
	}

	@Test
	void addRunsWhileTeamExists() {
		Object red = new Object();
		teams.put("red", red);
		Runnable later = add("zombie", red, "red");
		later.run();
		assertEquals(red, byPlayer.get("zombie"));
	}

	@Test
	void addSkipsRemovedTeam() {
		Object red = new Object();
		teams.put("red", red);
		Runnable later = add("zombie", red, "red");
		// до барьера команду удалили командой в точке безопасности
		teams.remove("red");
		later.run();
		assertNull(byPlayer.get("zombie"));
	}

	@Test
	void addSkipsTeamRecreatedUnderSameName() {
		Object red = new Object();
		teams.put("red", red);
		Runnable later = add("zombie", red, "red");
		teams.put("red", new Object());
		later.run();
		assertNull(byPlayer.get("zombie"));
	}

	@Test
	void removeRunsOnlyWhileHolderInTeam() {
		Object red = new Object(), blue = new Object();
		byPlayer.put("zombie", red);
		Runnable later = AreaTeams.removeLater(byPlayer::get, "zombie", red, () -> byPlayer.remove("zombie"));
		// до барьера держатель перешёл в другую команду
		byPlayer.put("zombie", blue);
		later.run();
		assertEquals(blue, byPlayer.get("zombie"));
		byPlayer.put("zombie", red);
		later.run();
		assertNull(byPlayer.get("zombie"));
	}
}
