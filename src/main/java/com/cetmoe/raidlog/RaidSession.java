package com.cetmoe.raidlog;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
class RaidSession
{
	private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm").withZone(ZoneOffset.UTC);

	private final RaidKind raid;
	private final Instant startedAt;

	private int teamSize;
	private final Set<String> party = new LinkedHashSet<>();
	private String player;
	private Integer raidLevel;
	private String mode;
	private int deaths;
	private boolean partial;

	private String id;
	private Instant completedAt;
	private long durationSeconds;
	private int world;
	private Integer teamPoints;
	private Integer points;
	private Boolean pointsAccurate;
	private List<Integer> chestItemIds;

	private boolean uploaded;

	void seeTeam(int size, Iterable<String> names)
	{
		// Most players at once, not every name seen.
		teamSize = Math.max(teamSize, size);
		for (String n : names)
		{
			party.add(n);
		}
	}

	void markPartial()
	{
		partial = true;
	}

	void setPlayer(String name)
	{
		if (name != null && !name.isEmpty())
		{
			player = name;
		}
	}

	void setRaidLevel(int level)
	{
		if (level >= 0)
		{
			raidLevel = level;
		}
	}

	void setMode(String mode)
	{
		if (mode != null)
		{
			this.mode = mode;
		}
	}

	void addDeath()
	{
		deaths++;
	}

	boolean isCompleted()
	{
		return completedAt != null;
	}

	void complete(String id, Instant at, long durationSeconds, int world)
	{
		this.id = id;
		this.completedAt = at;
		this.durationSeconds = durationSeconds;
		this.world = world;
	}

	/**
	 * The same for every party member.
	 */
	String raidKey()
	{
		Instant minute = completedAt.plusSeconds(30).truncatedTo(ChronoUnit.MINUTES);
		return raid.getApiName() + ":" + world + ":" + Math.max(teamSize, 1) + ":" + durationSeconds + ":"
			+ MINUTE.format(minute);
	}

	void setPoints(Integer teamPoints, int points)
	{
		this.teamPoints = teamPoints;
		this.points = points;
	}

	void setPointsAccurate(Boolean accurate)
	{
		pointsAccurate = accurate;
	}

	void setChestItems(List<Integer> itemIds)
	{
		chestItemIds = itemIds;
	}

	void markUploaded()
	{
		uploaded = true;
	}

	/**
	 * The finished raid, party names included. Unknown values are left null.
	 */
	RaidRecord toRecord()
	{
		// The kill count message gives cox and tob modes; it's nearly always seen, and a server needs one.
		String mode = this.mode;
		if (mode == null && (raid == RaidKind.COX || raid == RaidKind.TOB))
		{
			mode = "normal";
		}
		return RaidRecord.builder()
			.id(id)
			.raidKey(raidKey())
			.player(player)
			.raid(raid.getApiName())
			.completedAt(DateTimeFormatter.ISO_INSTANT.format(completedAt))
			.durationSeconds(durationSeconds)
			.teamSize(Math.max(teamSize, 1))
			.mode(mode)
			.teamPoints(teamPoints)
			.raidLevel(raid == RaidKind.TOA ? raidLevel : null)
			.party(party.isEmpty() ? null : new ArrayList<>(party))
			.deaths(deaths)
			.partial(partial ? Boolean.TRUE : null)
			.points(points)
			.pointsAccurate(pointsAccurate)
			.chestItemIds(chestItemIds)
			.build();
	}
}
