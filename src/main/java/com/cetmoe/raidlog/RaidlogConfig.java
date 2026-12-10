package com.cetmoe.raidlog;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;

@ConfigGroup(RaidlogConfig.GROUP)
public interface RaidlogConfig extends Config
{
	String GROUP = "raidlog";

	@ConfigItem(
		keyName = "uploadEnabled",
		name = "Upload raids",
		description = "Send each finished raid to your Raidlog server",
		warning = "This feature submits your IP address to a 3rd-party server not controlled or verified by RuneLite developers",
		position = 1
	)
	default boolean uploadEnabled()
	{
		return false;
	}

	@ConfigItem(
		keyName = "serverUrl",
		name = "Server URL",
		description = "Address of your Raidlog server, e.g. https://raids.cetmoe.dev",
		position = 2
	)
	default String serverUrl()
	{
		return "https://raids.cetmoe.dev";
	}

	@ConfigItem(
		keyName = "apiToken",
		name = "API token",
		description = "Create one on the Raidlog site under Plugin",
		secret = true,
		position = 3
	)
	default String apiToken()
	{
		return "";
	}

	@ConfigItem(
		keyName = "sendPartyNames",
		name = "Send party names",
		description = "Include your raid party's names, so the server can tell apart raids that finished at the same time and merge your party's uploads into one raid",
		position = 4
	)
	default boolean sendPartyNames()
	{
		return true;
	}

	@ConfigItem(
		keyName = "chatMessages",
		name = "Chat messages",
		description = "Say in the chatbox when a raid is logged or an upload fails",
		position = 5
	)
	default boolean chatMessages()
	{
		return true;
	}
}
