package com.cetmoe.raidlog;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * What is known about the raid the player is in: snapshotted when it starts,
 * updated while it runs, and completed by the end-of-raid message.
 */
@Getter
@RequiredArgsConstructor
class RaidSession
{
	private final RaidKind raid;
	private final Instant startedAt;

	/**
	 * The most players seen in the party: someone who leaves or dies stays
	 * counted.
	 */
	private int teamSize;
	private final Set<String> party = new LinkedHashSet<>();
	private String player;
	private Integer raidLevel;
	private String mode;
	private int deaths;

	private Instant completedAt;
	private long durationSeconds;
	private Integer teamPoints;
	private Integer points;

	/**
	 * Set once the record has been handed to the uploader, so a raid is never
	 * sent twice.
	 */
	private boolean uploaded;

	void seeTeam(int size, Iterable<String> names)
	{
		teamSize = Math.max(teamSize, size);
		for (String n : names)
		{
			party.add(n);
		}
		teamSize = Math.max(teamSize, party.size());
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

	void complete(Instant at, long durationSeconds)
	{
		this.completedAt = at;
		this.durationSeconds = durationSeconds;
	}

	void setPoints(int teamPoints, int points)
	{
		this.teamPoints = teamPoints;
		this.points = points;
	}

	boolean hasPoints()
	{
		return points != null;
	}

	void markUploaded()
	{
		uploaded = true;
	}

	/**
	 * The finished raid, party names included.
	 */
	RaidRecord toRecord(String id)
	{
		String mode = this.mode;
		if (mode == null && (raid == RaidKind.COX || raid == RaidKind.TOB))
		{
			// Challenge Mode and Hard/Entry Mode always announce themselves.
			mode = "normal";
		}
		return RaidRecord.builder()
			.id(id)
			.player(player)
			.raid(raid.getApiName())
			.completedAt(DateTimeFormatter.ISO_INSTANT.format(completedAt))
			.durationSeconds(durationSeconds)
			.teamSize(Math.max(teamSize, 1))
			.mode(mode)
			.teamPoints(teamPoints)
			// Level 0 (no invocations) is a real level; the varbit reads 0 then too.
			.raidLevel(raid == RaidKind.TOA ? (raidLevel == null ? Integer.valueOf(0) : raidLevel) : null)
			.party(party.isEmpty() ? null : new ArrayList<>(party))
			.deaths(deaths)
			.points(points)
			.build();
	}
}
