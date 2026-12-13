package com.cetmoe.raidlog;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.annotation.Nullable;
import lombok.Value;

final class RaidMessages
{
	private static final String TIME = "(?<time>\\d+(?::\\d{1,2}){1,2}(?:\\.\\d+)?)";

	static final String COX_COMPLETE = "Congratulations - your raid is complete!";
	private static final Pattern COX_DURATION = Pattern.compile("Duration: ?" + TIME);

	private static final Pattern TOB_TOTAL = Pattern.compile("Theatre of Blood(?:: (?<mode>\\w+) Mode)? total completion time: ?" + TIME, Pattern.CASE_INSENSITIVE);
	private static final Pattern TOA_TOTAL = Pattern.compile("Tombs of Amascut(?:: \\w+ Mode)? total completion time: ?" + TIME, Pattern.CASE_INSENSITIVE);
	private static final Pattern TFA_TOTAL = Pattern.compile("The Fractured Archive: Total completion time: ?" + TIME, Pattern.CASE_INSENSITIVE);

	private static final Pattern TOB_WAVE_MODE = Pattern.compile("Wave '.+?' \\((?<mode>\\w+) Mode\\) complete", Pattern.CASE_INSENSITIVE);
	private static final Pattern KC = Pattern.compile("Your completed (?<raid>.+?) count is", Pattern.CASE_INSENSITIVE);

	static final String TOA_ENTER = "You enter the Tombs of Amascut";

	private RaidMessages()
	{
	}

	@Value
	static class Completion
	{
		RaidKind raid;
		long durationSeconds;
		@Nullable
		String mode;
	}

	@Nullable
	static Completion parseCompletion(String message)
	{
		if (message.startsWith(COX_COMPLETE))
		{
			Matcher m = COX_DURATION.matcher(message);
			Long d = m.find() ? parseDuration(m.group("time")) : null;
			return d == null ? null : new Completion(RaidKind.COX, d, null);
		}
		Matcher m = TOB_TOTAL.matcher(message);
		if (m.find())
		{
			Long d = parseDuration(m.group("time"));
			return d == null ? null : new Completion(RaidKind.TOB, d, tobMode(m.group("mode")));
		}
		m = TOA_TOTAL.matcher(message);
		if (m.find())
		{
			Long d = parseDuration(m.group("time"));
			return d == null ? null : new Completion(RaidKind.TOA, d, null);
		}
		m = TFA_TOTAL.matcher(message);
		if (m.find())
		{
			Long d = parseDuration(m.group("time"));
			return d == null ? null : new Completion(RaidKind.TFA, d, null);
		}
		return null;
	}

	@Nullable
	static String parseMode(RaidKind raid, String message)
	{
		if (raid == RaidKind.TOB)
		{
			Matcher m = TOB_WAVE_MODE.matcher(message);
			if (m.find())
			{
				return tobMode(m.group("mode"));
			}
		}
		Matcher m = KC.matcher(message);
		if (!m.find())
		{
			return null;
		}
		String name = m.group("raid").toLowerCase();
		switch (raid)
		{
			case COX:
				if (!name.startsWith("chambers of xeric"))
				{
					return null;
				}
				return name.contains("challenge mode") ? "challenge" : "normal";
			case TOB:
				if (!name.startsWith("theatre of blood"))
				{
					return null;
				}
				if (name.contains("hard mode"))
				{
					return "hard";
				}
				return name.contains("entry mode") || name.contains("story mode") ? "entry" : "normal";
			default:
				return null;
		}
	}

	@Nullable
	private static String tobMode(@Nullable String mode)
	{
		if (mode == null)
		{
			return null;
		}
		switch (mode.toLowerCase())
		{
			case "hard":
				return "hard";
			case "entry":
			case "story":
				return "entry";
			case "normal":
				return "normal";
			default:
				return null;
		}
	}

	@Nullable
	static Long parseDuration(String s)
	{
		String[] parts = s.split(":");
		if (parts.length < 2 || parts.length > 3)
		{
			return null;
		}
		try
		{
			// Whole seconds, fraction dropped, so a player with precise timing on
			// (25:31.80) gets the same number as one with it off (25:31).
			long seconds = (long) Double.parseDouble(parts[parts.length - 1]);
			long minutes = Long.parseLong(parts[parts.length - 2]);
			long hours = parts.length == 3 ? Long.parseLong(parts[0]) : 0;
			long total = hours * 3600 + minutes * 60 + seconds;
			return Math.max(total, 1);
		}
		catch (NumberFormatException e)
		{
			return null;
		}
	}
}
