package com.cetmoe.raidlog;

import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class RaidMessagesTest
{
	private static void assertCompletion(String message, RaidKind raid, long seconds, String mode)
	{
		RaidMessages.Completion c = RaidMessages.parseCompletion(message);
		assertEquals(message, raid, c.getRaid());
		assertEquals(message, seconds, c.getDurationSeconds());
		assertEquals(message, mode, c.getMode());
	}

	@Test
	public void completions()
	{
		assertCompletion("Congratulations - your raid is complete! Team size: 3 players Duration: 25:13 Personal best: 24:01", RaidKind.COX, 1513, null);
		assertCompletion("Congratulations - your raid is complete! Team size: Solo Duration:1:02:03.60 (new personal best)", RaidKind.COX, 3723, null);
		assertCompletion("Theatre of Blood total completion time: 18:42.00 (new personal best)", RaidKind.TOB, 1122, null);
		assertCompletion("Theatre of Blood: Hard Mode total completion time: 21:03", RaidKind.TOB, 1263, "hard");
		assertCompletion("Theatre of Blood: Story Mode total completion time: 9:59", RaidKind.TOB, 599, "entry");
		assertCompletion("Tombs of Amascut: Expert Mode total completion time: 25:11.40", RaidKind.TOA, 1511, null);
		assertCompletion("Tombs of Amascut total completion time: 30:00", RaidKind.TOA, 1800, null);
		assertCompletion("The Fractured Archive: Total completion time: 12:34", RaidKind.TFA, 754, null);
	}

	@Test
	public void otherMessagesAreNotCompletions()
	{
		assertNull(RaidMessages.parseCompletion("Congratulations - your raid is complete!"));
		assertNull(RaidMessages.parseCompletion("Challenge complete: The Wardens. Duration: 3:12"));
		assertNull(RaidMessages.parseCompletion("You enter the Tombs of Amascut..."));
	}

	@Test
	public void modes()
	{
		assertEquals("challenge", RaidMessages.parseMode(RaidKind.COX, "Your completed Chambers of Xeric Challenge Mode count is: 12."));
		assertEquals("normal", RaidMessages.parseMode(RaidKind.COX, "Your completed Chambers of Xeric count is: 300."));
		assertEquals("hard", RaidMessages.parseMode(RaidKind.TOB, "Your completed Theatre of Blood: Hard Mode count is: 5."));
		assertEquals("entry", RaidMessages.parseMode(RaidKind.TOB, "Your completed Theatre of Blood: Entry Mode count is: 1."));
		assertEquals("normal", RaidMessages.parseMode(RaidKind.TOB, "Wave 'The Maiden of Sugadinti' (Normal Mode) complete! Duration: 1:10"));
		assertNull("another raid's kill count", RaidMessages.parseMode(RaidKind.COX, "Your completed Theatre of Blood count is: 5."));
		assertNull(RaidMessages.parseMode(RaidKind.TOA, "Your completed Tombs of Amascut count is: 5."));
	}

	@Test
	public void durations()
	{
		assertEquals(Long.valueOf(75), RaidMessages.parseDuration("1:15.60"));
		assertEquals(Long.valueOf(3723), RaidMessages.parseDuration("1:02:03"));
		assertNull(RaidMessages.parseDuration("75"));
	}
}
