package com.cetmoe.raidlog;

import com.google.inject.Provides;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import javax.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.events.ActorDeath;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.events.WidgetLoaded;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.VarClientID;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.events.PluginMessage;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.util.ImageUtil;
import net.runelite.client.util.Text;

/**
 * Records each raid the player finishes (CoX, ToB, ToA and The Fractured
 * Archive), saves it to raids.jsonl in the plugin's data directory and
 * uploads it to a Raidlog server.
 * <p>
 * A raid's lifecycle, as other raid plugins track it:
 * <ul>
 * <li>Start: the player has been inside a raid for a couple of ticks. Team
 * size, party and raid level are read then and on every tick after.</li>
 * <li>End: the game's end-of-raid message gives the duration; CoX points are
 * read from the game at that moment. ToA personal points come from the game when
 * the raid ends; the game never sends the ToA team total. TFA points come from
 * the Fractured Archive plugin, which broadcasts them when the raid ends, so
 * the upload waits a few ticks for them.</li>
 * <li>Reset: on leaving the raid (after a few ticks outside, to ride out
 * loading between rooms), hopping or logging out. A finished raid not yet
 * uploaded is uploaded first.</li>
 * </ul>
 * A finished raid is saved as a draft at once and again as points and chest
 * items arrive, so a crash or turning the plugin off can't lose it; drafts
 * left over are logged when the plugin next starts. A raid first seen after
 * it began (plugin turned on or logged in mid-raid) is marked partial.
 */
@Slf4j
@PluginDescriptor(
	name = "Raidlog",
	description = "Logs your raids (points, team size, duration) to file and to your Raidlog site",
	internalName = "raidlog",
	tags = {"raids", "cox", "tob", "toa", "tfa", "points", "log", "tracker"}
)
public class RaidlogPlugin extends Plugin
{
	private static final int ENTER_TICKS = 2;
	private static final int LEAVE_TICKS = 5;
	private static final int UPLOAD_CAP_TICKS = 1000;

	private static final long HEARTBEAT_MINUTES = 5;

	private static final String POINTS_EVENT = "raidCompletedPoints";
	private static final String TFA_NAMESPACE = "the-fractured-archive";

	private static final int[] TOB_SLOTS = {
		VarbitID.TOB_CLIENT_P0, VarbitID.TOB_CLIENT_P1, VarbitID.TOB_CLIENT_P2, VarbitID.TOB_CLIENT_P3, VarbitID.TOB_CLIENT_P4,
	};
	private static final int[] TOB_NAMES = {
		VarClientID.TOB_CLIENT_NAME0, VarClientID.TOB_CLIENT_NAME1, VarClientID.TOB_CLIENT_NAME2, VarClientID.TOB_CLIENT_NAME3, VarClientID.TOB_CLIENT_NAME4,
	};
	private static final int[] TOA_SLOTS = {
		VarbitID.TOA_CLIENT_P0, VarbitID.TOA_CLIENT_P1, VarbitID.TOA_CLIENT_P2, VarbitID.TOA_CLIENT_P3,
		VarbitID.TOA_CLIENT_P4, VarbitID.TOA_CLIENT_P5, VarbitID.TOA_CLIENT_P6, VarbitID.TOA_CLIENT_P7,
	};
	private static final int[] TOA_NAMES = {
		VarClientID.TOA_CLIENT_NAME0, VarClientID.TOA_CLIENT_NAME1, VarClientID.TOA_CLIENT_NAME2, VarClientID.TOA_CLIENT_NAME3,
		VarClientID.TOA_CLIENT_NAME4, VarClientID.TOA_CLIENT_NAME5, VarClientID.TOA_CLIENT_NAME6, VarClientID.TOA_CLIENT_NAME7,
	};
	private static final int[] TFA_SLOTS = {
		VarbitID.TFA_CLIENT_P0, VarbitID.TFA_CLIENT_P1, VarbitID.TFA_CLIENT_P2, VarbitID.TFA_CLIENT_P3,
		VarbitID.TFA_CLIENT_P4, VarbitID.TFA_CLIENT_P5, VarbitID.TFA_CLIENT_P6, VarbitID.TFA_CLIENT_P7,
	};
	private static final int[] TFA_NAMES = {
		VarClientID.TFA_CLIENT_NAME0, VarClientID.TFA_CLIENT_NAME1, VarClientID.TFA_CLIENT_NAME2, VarClientID.TFA_CLIENT_NAME3,
		VarClientID.TFA_CLIENT_NAME4, VarClientID.TFA_CLIENT_NAME5, VarClientID.TFA_CLIENT_NAME6, VarClientID.TFA_CLIENT_NAME7,
	};

	@Inject
	private Client client;

	@Inject
	private RaidlogConfig config;

	@Inject
	private RaidUploader uploader;

	@Inject
	private ConfigManager configManager;

	@Inject
	private ClientToolbar clientToolbar;

	@Inject
	private ScheduledExecutorService executor;

	private RaidlogPanel panel;
	private NavigationButton navButton;
	private ScheduledFuture<?> heartbeat;

	private RaidSession session;
	private RaidKind entering;
	private int enteringTicks;
	private int absentTicks;
	private int completedTick;
	private boolean checkConnectionOnLogin;
	// Seen outside a raid since logging in, so a raid entered now is seen from its start.
	private boolean sawOutside;

	@Provides
	RaidlogConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(RaidlogConfig.class);
	}

	@Override
	protected void startUp()
	{
		reset();
		sawOutside = false;
		uploader.startUp(this::getPluginDirectory);

		panel = new RaidlogPanel(config, configManager, uploader);
		uploader.setListener(panel::refresh);
		navButton = NavigationButton.builder()
			.tooltip("Raidlog")
			.icon(ImageUtil.loadImageResource(getClass(), "panel_icon.png"))
			.priority(7)
			.panel(panel)
			.build();
		clientToolbar.addNavigation(navButton);

		checkConnection();
		heartbeat = executor.scheduleWithFixedDelay(uploader::heartbeat, HEARTBEAT_MINUTES, HEARTBEAT_MINUTES, TimeUnit.MINUTES);
	}

	@Override
	protected void shutDown()
	{
		// Runs on the Swing thread, so leave the session alone: its draft is logged on the next start.
		if (heartbeat != null)
		{
			heartbeat.cancel(false);
			heartbeat = null;
		}
		uploader.shutDown();
		uploader.setListener(null);
		clientToolbar.removeNavigation(navButton);
		navButton = null;
		panel = null;
	}

	private void reset()
	{
		session = null;
		entering = null;
		enteringTicks = 0;
		absentTicks = 0;
	}

	@Subscribe
	public void onGameTick(GameTick e)
	{
		RaidKind here = currentRaid();
		if (here == null)
		{
			sawOutside = true;
		}

		if (session != null)
		{
			if (here == session.getRaid())
			{
				absentTicks = 0;
				observe(session);
			}
			else if (++absentTicks >= LEAVE_TICKS)
			{
				log.debug("left {}", session.getRaid());
				endSession();
			}
		}

		if (session == null)
		{
			if (here != null && here == entering)
			{
				if (++enteringTicks >= ENTER_TICKS)
				{
					startSession(here);
				}
			}
			else
			{
				entering = here;
				enteringTicks = here == null ? 0 : 1;
			}
		}

		if (session != null && session.isCompleted() && !session.isUploaded()
			&& client.getTickCount() - completedTick >= UPLOAD_CAP_TICKS)
		{
			upload();
		}
	}

	@Subscribe
	public void onWidgetLoaded(WidgetLoaded event)
	{
		RaidKind raid;
		int inventoryId;
		switch (event.getGroupId())
		{
			case InterfaceID.RAIDS_REWARDS:
				raid = RaidKind.COX;
				inventoryId = InventoryID.RAIDS_REWARDS;
				break;
			case InterfaceID.TOB_CHESTS:
				raid = RaidKind.TOB;
				inventoryId = InventoryID.TOB_CHESTS;
				break;
			case InterfaceID.TOA_CHESTS:
				raid = RaidKind.TOA;
				inventoryId = InventoryID.TOA_CHESTS;
				break;
			case InterfaceID.TFA_CHESTS:
				raid = RaidKind.TFA;
				inventoryId = InventoryID.TFA_CHESTS;
				break;
			default:
				return;
		}
		if (session == null || session.getRaid() != raid || !session.isCompleted() || session.isUploaded())
		{
			return;
		}
		ItemContainer chest = client.getItemContainer(inventoryId);
		if (chest == null)
		{
			return;
		}
		List<Integer> ids = new ArrayList<>();
		for (Item item : chest.getItems())
		{
			if (item.getId() > 0 && !ids.contains(item.getId()))
			{
				ids.add(item.getId());
			}
		}
		log.debug("{} chest: {}", raid, ids);
		session.setChestItems(ids);
		saveDraft();
	}

	@Subscribe
	public void onChatMessage(ChatMessage event)
	{
		ChatMessageType type = event.getType();
		if (type != ChatMessageType.GAMEMESSAGE && type != ChatMessageType.FRIENDSCHATNOTIFICATION)
		{
			return;
		}
		String message = Text.removeTags(event.getMessage());

		if (message.startsWith(RaidMessages.TOA_ENTER))
		{
			endSession();
			return;
		}

		RaidMessages.Completion completion = RaidMessages.parseCompletion(message);
		if (completion != null)
		{
			complete(completion);
			return;
		}

		String mode = session == null || session.isUploaded() ? null : RaidMessages.parseMode(session.getRaid(), message);
		if (mode != null && !mode.equals(session.getMode()))
		{
			session.setMode(mode);
			saveDraft();
		}
	}

	@Subscribe
	public void onActorDeath(ActorDeath event)
	{
		if (session != null && !session.isCompleted() && event.getActor() == client.getLocalPlayer())
		{
			session.addDeath();
		}
	}

	@Subscribe
	public void onPluginMessage(PluginMessage event)
	{
		if (!POINTS_EVENT.equals(event.getName()) || !TFA_NAMESPACE.equals(event.getNamespace()))
		{
			return;
		}
		Map<String, Object> data = event.getData();
		Object total = data.get("totalPoints");
		Object personal = data.get("personalPoints");
		Object accurate = data.get("accurate");
		if (session == null || session.getRaid() != RaidKind.TFA || session.isUploaded()
			|| !(total instanceof Number) || !(personal instanceof Number))
		{
			log.debug("ignoring tfa points (session {})", session == null ? null : session.getRaid());
			return;
		}
		session.setPoints(((Number) total).intValue(), ((Number) personal).intValue());
		session.setPointsAccurate(accurate instanceof Boolean ? (Boolean) accurate : null);
		saveDraft();
	}

	@Subscribe
	public void onVarbitChanged(VarbitChanged event)
	{
		// the game sends toa personal points once, at the end of the raid
		if (event.getVarpId() != VarPlayerID.TOA_PERSONAL_CONTRIBUTION || event.getValue() <= 0
			|| session == null || session.getRaid() != RaidKind.TOA || session.isUploaded())
		{
			return;
		}
		session.setPoints(null, event.getValue());
		saveDraft();
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged event)
	{
		switch (event.getGameState())
		{
			case LOGIN_SCREEN:
				// A different account may log in next.
				checkConnectionOnLogin = true;
				sawOutside = false;
				endSession();
				break;
			case CONNECTION_LOST:
				sawOutside = false;
				endSession();
				break;
			case HOPPING:
				endSession();
				break;
			case LOGGED_IN:
				if (checkConnectionOnLogin)
				{
					checkConnection();
				}
				break;
			default:
				break;
		}
	}

	@Subscribe
	public void onConfigChanged(ConfigChanged event)
	{
		if (!RaidlogConfig.GROUP.equals(event.getGroup()))
		{
			return;
		}
		switch (event.getKey())
		{
			case "uploadEnabled":
			case "serverUrl":
			case "apiToken":
				uploader.settingsChanged();
				checkConnection();
				break;
			default:
				break;
		}
	}

	private void checkConnection()
	{
		boolean loggedIn = client.getGameState() == GameState.LOGGED_IN;
		checkConnectionOnLogin = !loggedIn;
		uploader.checkConnection(loggedIn);
	}

	private RaidKind currentRaid()
	{
		if (client.getVarbitValue(VarbitID.RAIDS_CLIENT_INDUNGEON) == 1)
		{
			return RaidKind.COX;
		}
		if (client.getVarbitValue(VarbitID.TOB_CLIENT_PARTYSTATUS) >= 2)
		{
			return RaidKind.TOB;
		}
		if (visible(InterfaceID.ToaHud.RAID_STATE))
		{
			return RaidKind.TOA;
		}
		if (visible(InterfaceID.TfaHud.UNIVERSE) && client.getVarbitValue(VarbitID.TFA_CLIENT_SPECTATE_MODE) < 2)
		{
			return RaidKind.TFA;
		}
		return null;
	}

	private boolean visible(int componentId)
	{
		Widget w = client.getWidget(componentId);
		return w != null && !w.isHidden();
	}

	private void startSession(RaidKind raid)
	{
		log.debug("entered {}", raid);
		session = new RaidSession(raid, Instant.now());
		if (!sawOutside)
		{
			session.markPartial();
		}
		absentTicks = 0;
		observe(session);
	}

	private void observe(RaidSession s)
	{
		if (client.getLocalPlayer() != null)
		{
			s.setPlayer(client.getLocalPlayer().getName());
		}
		switch (s.getRaid())
		{
			case COX:
				s.seeTeam(client.getVarbitValue(VarbitID.RAIDS_CLIENT_PARTYSIZE), new ArrayList<>());
				break;
			case TOB:
				seeParty(s, TOB_SLOTS, TOB_NAMES);
				break;
			case TOA:
				seeParty(s, TOA_SLOTS, TOA_NAMES);
				s.setRaidLevel(client.getVarbitValue(VarbitID.TOA_CLIENT_RAID_LEVEL));
				break;
			case TFA:
				seeParty(s, TFA_SLOTS, TFA_NAMES);
				break;
		}
	}

	private void seeParty(RaidSession s, int[] orbVarbits, int[] nameVarcs)
	{
		int size = 0;
		List<String> names = new ArrayList<>();
		for (int i = 0; i < orbVarbits.length; i++)
		{
			if (client.getVarbitValue(orbVarbits[i]) == 0)
			{
				continue;
			}
			size++;
			String name = client.getVarcStrValue(nameVarcs[i]);
			if (name != null)
			{
				name = Text.removeTags(name).trim();
				if (!name.isEmpty())
				{
					names.add(name);
				}
			}
		}
		s.seeTeam(size, names);
	}

	private void complete(RaidMessages.Completion completion)
	{
		if (session == null || session.getRaid() != completion.getRaid())
		{
			uploadIfFinished();
			startSession(completion.getRaid());
			// Only seen at its end.
			session.markPartial();
		}
		if (session.isCompleted())
		{
			return;
		}
		observe(session);
		session.complete(UUID.randomUUID().toString(), Instant.now(), completion.getDurationSeconds(), client.getWorld());
		session.setMode(completion.getMode());
		if (completion.getRaid() == RaidKind.COX)
		{
			session.setPoints(
				client.getVarbitValue(VarbitID.RAIDS_CLIENT_PARTYSCORE),
				client.getVarpValue(VarPlayerID.RAIDS_PLAYERSCORE));
		}
		completedTick = client.getTickCount();
		saveDraft();
		log.debug("{} complete in {}s", completion.getRaid(), completion.getDurationSeconds());
	}

	private void endSession()
	{
		uploadIfFinished();
		reset();
	}

	private void uploadIfFinished()
	{
		if (session != null && session.isCompleted() && !session.isUploaded())
		{
			upload();
		}
	}

	private void upload()
	{
		session.markUploaded();
		uploader.submit(session.toRecord());
	}

	private void saveDraft()
	{
		if (session != null && session.isCompleted() && !session.isUploaded())
		{
			uploader.saveDraft(session.toRecord());
		}
	}
}
