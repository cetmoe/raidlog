package com.cetmoe.raidlog;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class RaidSessionTest
{
	private static RaidSession finished(RaidKind raid)
	{
		RaidSession s = new RaidSession(raid, Instant.parse("2026-11-29T18:00:00Z"));
		s.complete("id", Instant.parse("2026-11-29T18:30:00Z"), 1800, 302);
		return s;
	}

	@Test
	public void unknownRaidLevelIsLeftOut()
	{
		assertNull(finished(RaidKind.TOA).toRecord().getRaidLevel());
	}

	@Test
	public void raidLevelZeroIsKept()
	{
		RaidSession s = finished(RaidKind.TOA);
		s.setRaidLevel(0);
		assertEquals(Integer.valueOf(0), s.toRecord().getRaidLevel());
	}

	@Test
	public void teamSizeIsTheMostPlayersAtOnce()
	{
		RaidSession s = finished(RaidKind.TOB);
		s.seeTeam(2, Arrays.asList("A", "B"));
		s.seeTeam(2, Arrays.asList("A", "C"));
		assertEquals(Integer.valueOf(2), s.toRecord().getTeamSize());
		assertEquals(3, s.toRecord().getParty().size());
	}

	@Test
	public void teamSizeIsAtLeastTheLoggingPlayer()
	{
		RaidSession s = finished(RaidKind.COX);
		s.seeTeam(0, Collections.emptyList());
		assertEquals(Integer.valueOf(1), s.toRecord().getTeamSize());
	}

	@Test
	public void partialIsOnlySetWhenMarked()
	{
		RaidSession s = finished(RaidKind.TOA);
		assertNull(s.toRecord().getPartial());
		s.markPartial();
		assertTrue(s.toRecord().getPartial());
	}

	@Test
	public void coxAndTobModeDefaultToNormal()
	{
		assertEquals("normal", finished(RaidKind.COX).toRecord().getMode());
		assertEquals("normal", finished(RaidKind.TOB).toRecord().getMode());
		assertNull(finished(RaidKind.TOA).toRecord().getMode());
	}

	@Test
	public void toaPointsHaveNoTeamTotal()
	{
		RaidSession s = finished(RaidKind.TOA);
		s.setPoints(null, 21000);
		assertEquals(Integer.valueOf(21000), s.toRecord().getPoints());
		assertNull(s.toRecord().getTeamPoints());
	}
}
