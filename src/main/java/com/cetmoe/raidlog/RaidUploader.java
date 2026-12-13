package com.cetmoe.raidlog;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.annotation.Nullable;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ChatMessageType;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.chat.ChatColorType;
import net.runelite.client.chat.ChatMessageBuilder;
import net.runelite.client.chat.ChatMessageManager;
import net.runelite.client.chat.QueuedMessage;
import net.runelite.client.util.Filepath;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Saves finished raids to file and sends them to the Raidlog server.
 * <p>
 * Each raid is appended to raids.jsonl and, when uploading is on, put in the
 * outbox before it is sent. It leaves the outbox once the server takes it (or
 * rejects it for good), so a raid finished without a connection, or while the
 * server is down, is sent by a later retry: every few minutes, and when the
 * plugin starts or its server settings change. Sending a raid again is safe:
 * the server recognises a raid it already has by its id.
 * <p>
 * Disk IO runs on the executor and requests on OkHttp's threads.
 */
@Slf4j
@Singleton
class RaidUploader
{
	private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
	private static final long RETRY_PERIOD_SECONDS = 5 * 60;

	private final OkHttpClient http;
	private final Gson gson;
	private final RaidlogConfig config;
	private final RaidStore store;
	private final ChatMessageManager chatMessageManager;
	private final ClientThread clientThread;
	private final ScheduledExecutorService executor;

	/**
	 * Ids of the raids being sent right now, so a retry doesn't send one twice
	 * at once.
	 */
	private final Set<String> inFlight = ConcurrentHashMap.newKeySet();
	private ScheduledFuture<?> retryTask;

	@Getter
	private volatile ConnectionStatus status = ConnectionStatus.OFF;
	@Getter
	@Nullable
	private volatile UploadResult lastUpload;
	@Setter
	@Nullable
	private volatile Runnable listener;
	private final AtomicInteger checks = new AtomicInteger();

	@Inject
	RaidUploader(OkHttpClient http, Gson gson, RaidlogConfig config, RaidStore store, ChatMessageManager chatMessageManager, ClientThread clientThread, ScheduledExecutorService executor)
	{
		this.http = http;
		this.gson = gson;
		this.config = config;
		this.store = store;
		this.chatMessageManager = chatMessageManager;
		this.clientThread = clientThread;
		this.executor = executor;
	}

	/**
	 * Starts retrying the outbox, now and every few minutes.
	 */
	synchronized void startUp(Callable<Filepath> directory)
	{
		store.setDirectory(directory);
		retryTask = executor.scheduleWithFixedDelay(() ->
		{
			// An exception would cancel the schedule for good.
			try
			{
				sendPending();
			}
			catch (RuntimeException e)
			{
				log.warn("raidlog retry failed", e);
			}
		}, 0, RETRY_PERIOD_SECONDS, TimeUnit.SECONDS);
	}

	synchronized void shutDown()
	{
		if (retryTask != null)
		{
			retryTask.cancel(false);
			retryTask = null;
		}
	}

	/**
	 * Saves a finished raid and, when uploading is on, uploads it.
	 */
	void submit(RaidRecord record)
	{
		executor.execute(() ->
		{
			try
			{
				store.append(record);
			}
			catch (IOException | RuntimeException e)
			{
				log.warn("raidlog could not save {} to {}", record.getRaid(), RaidStore.LOG_FILE, e);
				chat("Raidlog: could not save " + nameOf(record.getRaid()) + " to file: " + e.getMessage());
			}

			if (!config.uploadEnabled())
			{
				return;
			}
			// Other players' names stay in the saved file only; they are never uploaded.
			RaidRecord body = record.toBuilder().party(null).build();
			RaidStore.Pending pending = new RaidStore.Pending(record.getId(), record.getRaid(), gson.toJson(body));
			try
			{
				store.enqueue(pending.getId(), pending.getJson());
			}
			catch (IOException | RuntimeException e)
			{
				// Still worth sending; it just won't be retried after a restart.
				log.warn("raidlog could not add {} to the outbox", record.getRaid(), e);
			}

			HttpUrl url = endpoint("api/plugin/raids");
			String token = config.apiToken().trim();
			if (url == null || token.isEmpty())
			{
				chat("Raidlog: " + nameOf(record.getRaid()) + " is saved; set the server URL and API token in the plugin settings to upload it.");
				return;
			}
			send(pending, url, token, true);
		});
	}

	/**
	 * Sends the raids in the outbox, on the executor.
	 */
	void retryNow()
	{
		executor.execute(this::sendPending);
	}

	private void sendPending()
	{
		if (!config.uploadEnabled())
		{
			return;
		}
		HttpUrl url = endpoint("api/plugin/raids");
		String token = config.apiToken().trim();
		if (url == null || token.isEmpty())
		{
			return;
		}
		List<RaidStore.Pending> pending;
		try
		{
			pending = store.pending();
		}
		catch (IOException | RuntimeException e)
		{
			log.warn("raidlog could not read the outbox", e);
			return;
		}
		for (RaidStore.Pending p : pending)
		{
			send(p, url, token, false);
		}
	}

	void checkConnection(boolean announce)
	{
		check(announce, false);
	}

	void heartbeat()
	{
		check(false, true);
	}

	private void check(boolean announce, boolean quiet)
	{
		int check = checks.incrementAndGet();
		if (!config.uploadEnabled())
		{
			setStatus(ConnectionStatus.OFF);
			return;
		}
		HttpUrl url = endpoint("api/plugin/me");
		String token = config.apiToken().trim();
		if (url == null || token.isEmpty())
		{
			setStatus(ConnectionStatus.NOT_SET_UP);
			return;
		}
		if (!quiet)
		{
			setStatus(new ConnectionStatus(ConnectionStatus.State.CHECKING, null, url.host()));
		}
		Request request = new Request.Builder().url(url).header("Authorization", "Bearer " + token).get().build();
		http.newCall(request).enqueue(new Callback()
		{
			@Override
			public void onFailure(Call call, IOException e)
			{
				log.debug("raidlog connection check failed", e);
				if (check != checks.get())
				{
					return;
				}
				setStatus(new ConnectionStatus(ConnectionStatus.State.UNREACHABLE, null, "Could not reach " + url.host() + "."));
				if (announce)
				{
					chat("Raidlog: could not reach " + url.host() + ".");
				}
			}

			@Override
			public void onResponse(Call call, Response response)
			{
				try (ResponseBody body = response.body())
				{
					if (check != checks.get())
					{
						return;
					}
					JsonObject json = parse(body);
					if (response.isSuccessful() && json != null && json.has("username"))
					{
						String username = json.get("username").getAsString();
						setStatus(new ConnectionStatus(ConnectionStatus.State.CONNECTED, username, url.host()));
						if (announce)
						{
							chat("Raidlog: connected to " + url.host() + " as " + username + ".");
						}
						return;
					}
					String error = errorMessage(response, json);
					boolean refused = response.code() == 401 || response.code() == 403;
					setStatus(new ConnectionStatus(
						refused ? ConnectionStatus.State.REJECTED : ConnectionStatus.State.UNREACHABLE,
						null,
						refused ? "The server refused the token: " + error + "." : url.host() + " answered: " + error + "."));
					if (announce)
					{
						chat("Raidlog: " + url.host() + (refused ? " refused the token: " : " answered: ") + error);
					}
				}
			}
		});
	}

	private void setStatus(ConnectionStatus status)
	{
		if (status.equals(this.status))
		{
			return;
		}
		this.status = status;
		notifyListener();
	}

	private void setLastUpload(String name, @Nullable String error)
	{
		lastUpload = new UploadResult(name, error == null, error, Instant.now());
		notifyListener();
	}

	private void notifyListener()
	{
		Runnable l = listener;
		if (l != null)
		{
			l.run();
		}
	}

	/**
	 * Sends one raid. A fresh raid (just finished, not a retry) reports a
	 * failure in chat; a retry only reports success.
	 */
	private void send(RaidStore.Pending pending, HttpUrl url, String token, boolean fresh)
	{
		if (!inFlight.add(pending.getId()))
		{
			return;
		}
		String name = nameOf(pending.getRaid());
		Request request = new Request.Builder()
			.url(url)
			.header("Authorization", "Bearer " + token)
			.post(RequestBody.create(JSON, pending.getJson()))
			.build();
		http.newCall(request).enqueue(new Callback()
		{
			@Override
			public void onFailure(Call call, IOException e)
			{
				inFlight.remove(pending.getId());
				log.debug("raidlog upload of {} failed", pending.getId(), e);
				if (fresh)
				{
					setLastUpload(name, "could not reach " + url.host() + ". It is saved and will be retried.");
					chat("Raidlog: could not reach " + url.host() + "; " + name + " is saved and will be uploaded later.");
				}
			}

			@Override
			public void onResponse(Call call, Response response)
			{
				try (ResponseBody body = response.body())
				{
					int code = response.code();
					if (response.isSuccessful())
					{
						log.debug("raidlog upload of {} done: {}", pending.getId(), code);
						removeFromOutbox(pending);
						setLastUpload(name, null);
						chat("Raidlog: " + name + " logged.");
						return;
					}
					String error = errorMessage(response, parse(body));
					if (code == 401 || code == 403)
					{
						setStatus(new ConnectionStatus(ConnectionStatus.State.REJECTED, null, "The server refused the token: " + error + "."));
					}
					if (code >= 500 || code == 429 || code == 401 || code == 403)
					{
						// The server is down or busy, or the token is wrong: the
						// raid may go through later, once that is fixed.
						log.debug("raidlog upload of {} not taken yet: {}", pending.getId(), error);
						if (fresh)
						{
							setLastUpload(name, error + ". It is saved and will be retried.");
							chat("Raidlog: " + name + " was not logged yet: " + error + ". It is saved and will be retried.");
						}
					}
					else
					{
						// The server refused the raid itself; sending it again
						// won't help. It stays in raids.jsonl.
						log.warn("raidlog rejected {}: {}", pending.getId(), error);
						removeFromOutbox(pending);
						setLastUpload(name, error);
						chat("Raidlog: " + name + " was not logged: " + error);
					}
				}
				finally
				{
					inFlight.remove(pending.getId());
				}
			}
		});
	}

	private void removeFromOutbox(RaidStore.Pending pending)
	{
		try
		{
			store.remove(pending.getId());
		}
		catch (IOException | RuntimeException e)
		{
			log.warn("raidlog could not remove {} from the outbox", pending.getId(), e);
		}
	}

	/**
	 * The server URL from the config with path appended; null when the URL
	 * isn't a valid http(s) URL.
	 */
	@Nullable
	private HttpUrl endpoint(String path)
	{
		String base = config.serverUrl().trim();
		if (!base.endsWith("/"))
		{
			base += "/";
		}
		HttpUrl url = HttpUrl.parse(base);
		return url == null ? null : url.resolve(path);
	}

	@Nullable
	private JsonObject parse(@Nullable ResponseBody body)
	{
		if (body == null)
		{
			return null;
		}
		try
		{
			return gson.fromJson(body.charStream(), JsonObject.class);
		}
		catch (JsonParseException | IllegalStateException e)
		{
			return null;
		}
	}

	private static String errorMessage(Response response, @Nullable JsonObject json)
	{
		if (json != null && json.has("error"))
		{
			return json.get("error").getAsString();
		}
		return "HTTP " + response.code();
	}

	private static String nameOf(String raid)
	{
		for (RaidKind kind : RaidKind.values())
		{
			if (kind.getApiName().equals(raid))
			{
				return kind.getDisplayName();
			}
		}
		return raid;
	}

	private void chat(String message)
	{
		if (!config.chatMessages())
		{
			return;
		}
		String formatted = new ChatMessageBuilder()
			.append(ChatColorType.HIGHLIGHT)
			.append(message)
			.build();
		clientThread.invokeLater(() -> chatMessageManager.queue(QueuedMessage.builder()
			.type(ChatMessageType.GAMEMESSAGE)
			.runeLiteFormattedMessage(formatted)
			.build()));
	}
}
