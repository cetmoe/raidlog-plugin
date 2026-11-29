package com.cetmoe.raidlog;

import com.google.inject.Provides;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.events.ActorDeath;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.gameval.InterfaceID;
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
 * read from the game at that moment. ToA and TFA points come from the Tombs of
 * Amascut and Fractured Archive plugins, which broadcast them when the raid
 * ends, so the upload waits a few ticks for them.</li>
 * <li>Reset: on leaving the raid (after a few ticks outside, to ride out
 * loading between rooms), hopping or logging out. A finished raid not yet
 * uploaded is uploaded first.</li>
 * </ul>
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
	/**
	 * Ticks inside a raid before it counts as entered.
	 */
	private static final int ENTER_TICKS = 2;
	/**
	 * Ticks outside before the raid counts as left: moving between rooms
	 * briefly looks like being outside.
	 */
	private static final int LEAVE_TICKS = 5;
	/**
	 * Ticks after the end-of-raid message to wait for the kill count message
	 * (which names the mode) and other plugins' points.
	 */
	private static final int UPLOAD_DELAY_TICKS = 5;

	private static final String POINTS_EVENT = "raidCompletedPoints";
	private static final String TOA_NAMESPACE = "tombs-of-amascut";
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

	private RaidSession session;
	/**
	 * The raid the player appears to be in but hasn't been for ENTER_TICKS
	 * yet, and for how long.
	 */
	private RaidKind entering;
	private int enteringTicks;
	private int absentTicks;
	private int completedTick;
	/**
	 * Check the server connection at the next login, so the result shows in
	 * chat.
	 */
	private boolean checkConnectionOnLogin;

	@Provides
	RaidlogConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(RaidlogConfig.class);
	}

	@Override
	protected void startUp()
	{
		reset();
		uploader.startUp(this::getPluginDirectory);
		checkConnectionOnLogin = true;
		if (client.getGameState() == GameState.LOGGED_IN)
		{
			checkConnection();
		}
	}

	@Override
	protected void shutDown()
	{
		uploadIfFinished();
		reset();
		uploader.shutDown();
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
			&& (session.hasPoints() || client.getTickCount() - completedTick >= UPLOAD_DELAY_TICKS))
		{
			upload();
		}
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
			// A new ToA raid; the last one's values (the raid level varbit
			// among them) don't carry over.
			endSession();
			return;
		}

		RaidMessages.Completion completion = RaidMessages.parseCompletion(message);
		if (completion != null)
		{
			complete(completion);
			return;
		}

		if (session != null && !session.isUploaded())
		{
			session.setMode(RaidMessages.parseMode(session.getRaid(), message));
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

	/**
	 * Points from the Tombs of Amascut and The Fractured Archive plugins, sent
	 * when a raid ends.
	 */
	@Subscribe
	public void onPluginMessage(PluginMessage event)
	{
		if (!POINTS_EVENT.equals(event.getName()))
		{
			return;
		}
		RaidKind kind;
		switch (event.getNamespace())
		{
			case TOA_NAMESPACE:
				kind = RaidKind.TOA;
				break;
			case TFA_NAMESPACE:
				kind = RaidKind.TFA;
				break;
			default:
				return;
		}
		Map<String, Object> data = event.getData();
		Object total = data.get("totalPoints");
		Object personal = data.get("personalPoints");
		if (session == null || session.getRaid() != kind || session.isUploaded()
			|| !(total instanceof Number) || !(personal instanceof Number))
		{
			log.debug("ignoring {} points (session {})", kind, session == null ? null : session.getRaid());
			return;
		}
		session.setPoints(((Number) total).intValue(), ((Number) personal).intValue());
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged event)
	{
		switch (event.getGameState())
		{
			case LOGIN_SCREEN:
			case HOPPING:
			case CONNECTION_LOST:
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
				uploader.retryNow();
				if (client.getGameState() == GameState.LOGGED_IN)
				{
					checkConnection();
				}
				else
				{
					checkConnectionOnLogin = true;
				}
				break;
			default:
				break;
		}
	}

	private void checkConnection()
	{
		checkConnectionOnLogin = false;
		if (config.uploadEnabled())
		{
			uploader.checkConnection();
		}
	}

	/**
	 * The raid the player is inside right now, or null.
	 */
	private RaidKind currentRaid()
	{
		if (client.getVarbitValue(VarbitID.RAIDS_CLIENT_INDUNGEON) == 1)
		{
			return RaidKind.COX;
		}
		// 0 = no party, 1 = in a party outside, 2 = inside, 3 = dead and spectating.
		if (client.getVarbitValue(VarbitID.TOB_CLIENT_PARTYSTATUS) >= 2)
		{
			return RaidKind.TOB;
		}
		if (visible(InterfaceID.ToaHud.RAID_STATE))
		{
			return RaidKind.TOA;
		}
		// Spectate mode 2 is a third party watching, not in the raid.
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
		absentTicks = 0;
		observe(session);
	}

	/**
	 * Reads the team and raid level, which the game keeps up to date during
	 * the raid.
	 */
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

	/**
	 * Reads the party from its slots: slot i's health orb varbit (0 when the
	 * slot is empty) and name. A name only counts when its slot is filled, so
	 * names left over from an earlier party are ignored.
	 */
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
			// The end message came before the raid was noticed (e.g. the plugin
			// was turned on at the very end); log what can still be read.
			uploadIfFinished();
			startSession(completion.getRaid());
		}
		if (session.isCompleted())
		{
			return;
		}
		observe(session);
		session.complete(Instant.now(), completion.getDurationSeconds());
		session.setMode(completion.getMode());
		if (completion.getRaid() == RaidKind.COX)
		{
			session.setPoints(
				client.getVarbitValue(VarbitID.RAIDS_CLIENT_PARTYSCORE),
				client.getVarpValue(VarPlayerID.RAIDS_PLAYERSCORE));
		}
		completedTick = client.getTickCount();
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
		uploader.submit(session.toRecord(UUID.randomUUID().toString()));
	}
}
