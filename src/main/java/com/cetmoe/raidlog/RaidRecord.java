package com.cetmoe.raidlog;

import com.google.gson.annotations.SerializedName;
import java.util.List;
import lombok.Builder;
import lombok.Value;

/**
 * A finished raid as the Raidlog server's POST /api/plugin/raids takes it.
 * Null fields are left out of the JSON: the server treats them as unknown.
 */
@Value
@Builder
public class RaidRecord
{
	String raid;
	/**
	 * When the raid finished, as an ISO-8601 instant.
	 */
	@SerializedName("completed_at")
	String completedAt;
	@SerializedName("duration_seconds")
	Long durationSeconds;
	@SerializedName("team_size")
	Integer teamSize;
	/**
	 * cox: normal or challenge; tob: entry, normal or hard. Null for the others.
	 */
	String mode;
	/**
	 * The whole team's points: cox from the game, toa and tfa from another plugin.
	 */
	@SerializedName("team_points")
	Integer teamPoints;
	@SerializedName("raid_level")
	Integer raidLevel;
	List<String> party;

	int deaths;
	/**
	 * Your points: cox from the game, toa and tfa from another plugin.
	 */
	Integer points;
}
