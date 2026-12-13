package com.cetmoe.raidlog;

import com.google.gson.annotations.SerializedName;
import java.util.List;
import lombok.Builder;
import lombok.Value;

/**
 * A finished raid in the Raidlog raid format (docs/raid.schema.json): the
 * line written to raids.jsonl and the body POSTed to a server. Null fields
 * are left out of the JSON and mean unknown.
 */
@Value
@Builder(toBuilder = true)
public class RaidRecord
{
	public static final String FORMAT = "raidlog-raid";
	public static final int VERSION = 1;

	@Builder.Default
	String format = FORMAT;
	@Builder.Default
	int version = VERSION;
	/**
	 * A random UUID made when the raid finished. It stays the same for every
	 * upload attempt, so a server can recognise a raid it already has.
	 */
	String id;
	/**
	 * The same for every party member's upload of one raid: raid, world, team
	 * size and completion time in seconds, e.g. "toa:302:4:1834". Not unique
	 * on its own; a server should match it only among raids that finished
	 * close together.
	 */
	@SerializedName("raid_key")
	String raidKey;
	/**
	 * The name of the player who logged the raid.
	 */
	String player;

	String raid;
	/**
	 * cox: normal or challenge; tob: entry, normal or hard. Null for the others.
	 */
	String mode;
	/**
	 * toa only.
	 */
	@SerializedName("raid_level")
	Integer raidLevel;
	/**
	 * When the raid finished, as an ISO-8601 instant.
	 */
	@SerializedName("completed_at")
	String completedAt;
	@SerializedName("duration_seconds")
	Long durationSeconds;
	@SerializedName("team_size")
	Integer teamSize;
	List<String> party;

	/**
	 * The player's deaths.
	 */
	int deaths;
	/**
	 * The player's points: cox from the game, toa and tfa from another plugin.
	 */
	Integer points;
	/**
	 * The whole team's points: cox from the game, toa and tfa from another plugin.
	 */
	@SerializedName("team_points")
	Integer teamPoints;
	/**
	 * Unique item ids in the reward chest, when it was opened before the raid
	 * was logged.
	 */
	@SerializedName("chest_item_ids")
	List<Integer> chestItemIds;
}
