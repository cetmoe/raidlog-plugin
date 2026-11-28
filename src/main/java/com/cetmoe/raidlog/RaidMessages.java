package com.cetmoe.raidlog;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.annotation.Nullable;
import lombok.Value;

/**
 * Parses the game's end-of-raid chat messages. Messages are passed in with
 * their colour tags already removed.
 */
final class RaidMessages
{
	private static final String TIME = "(?<time>\\d+(?::\\d{1,2}){1,2}(?:\\.\\d+)?)";

	// "Congratulations - your raid is complete!" followed (after a <br>) by
	// "Team size: 3 players Duration: 25:13.20 ..."
	static final String COX_COMPLETE = "Congratulations - your raid is complete!";
	private static final Pattern COX_DURATION = Pattern.compile("Duration: ?" + TIME);

	// The whole raid, downtime included, like CoX's Duration. The game also
	// sends the challenge time (rooms only) as "... completion time:".
	private static final Pattern TOB_TOTAL = Pattern.compile("Theatre of Blood(?:: (?<mode>\\w+) Mode)? total completion time: ?" + TIME, Pattern.CASE_INSENSITIVE);
	private static final Pattern TOA_TOTAL = Pattern.compile("Tombs of Amascut(?:: \\w+ Mode)? total completion time: ?" + TIME, Pattern.CASE_INSENSITIVE);
	private static final Pattern TFA_TOTAL = Pattern.compile("The Fractured Archive: Total completion time: ?" + TIME, Pattern.CASE_INSENSITIVE);

	// "Wave 'The Maiden of Sugadinis' (Hard Mode) complete! ..."
	private static final Pattern TOB_WAVE_MODE = Pattern.compile("Wave '.+?' \\((?<mode>\\w+) Mode\\) complete", Pattern.CASE_INSENSITIVE);
	// "Your completed Theatre of Blood: Hard Mode count is: 12."
	// "Your completed Chambers of Xeric Challenge Mode count is: 3."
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
		/**
		 * ToB's mode, when the message names one.
		 */
		@Nullable
		String mode;
	}

	/**
	 * The raid this message says just finished, and how long it took; null
	 * for any other message.
	 */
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

	/**
	 * The mode a raid message names: ToB's wave and kill count messages, and
	 * the CoX kill count message ("challenge" for Challenge Mode). Null when
	 * the message names none.
	 */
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
				// Entry Mode was called Story Mode before.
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

	/**
	 * Whole seconds in "m:ss", "h:mm:ss" or either with hundredths
	 * ("25:13.20"), rounded to the nearest second and at least 1; null if it
	 * isn't a time.
	 */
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
			double seconds = Double.parseDouble(parts[parts.length - 1]);
			long minutes = Long.parseLong(parts[parts.length - 2]);
			long hours = parts.length == 3 ? Long.parseLong(parts[0]) : 0;
			long total = Math.round(hours * 3600 + minutes * 60 + seconds);
			return Math.max(total, 1);
		}
		catch (NumberFormatException e)
		{
			return null;
		}
	}
}
