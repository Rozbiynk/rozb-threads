package pw.rozb.mc.threads.area;

import java.util.function.Function;

/**
 * Запись в команды табло, отложенная потоком области на барьер ({@code AreaTeamsMixin}). Между записью и барьером
 * главный поток мог исполнить в точке безопасности команду ({@code /team remove}, {@code /team leave}): на барьере
 * запись перепроверяет, что она ещё имеет смысл. Чистая Java — проверяется юнит-тестами.
 */
public final class AreaTeams {
	private AreaTeams() {
	}

	/**
	 * Добавление в команду на барьере: только если команда к барьеру всё ещё та самая в табло. Иначе держатель попал бы
	 * в удалённую команду (ваниль сама этого не проверяет): табло помнило бы его в команде, которой нет.
	 *
	 * @param teamByName команда табло по имени ({@code Scoreboard.getPlayerTeam})
	 */
	public static <T> Runnable addLater(Function<String, T> teamByName, String teamName, T team, Runnable add) {
		return () -> {
			if (teamByName.apply(teamName) == team) add.run();
		};
	}

	/**
	 * Удаление из команды на барьере: только если держатель к барьеру всё ещё в ней (ваниль иначе бросает
	 * {@code IllegalStateException}).
	 *
	 * @param teamOfPlayer команда держателя ({@code Scoreboard.getPlayersTeam})
	 */
	public static <T> Runnable removeLater(Function<String, T> teamOfPlayer, String player, T team, Runnable remove) {
		return () -> {
			if (teamOfPlayer.apply(player) == team) remove.run();
		};
	}
}
