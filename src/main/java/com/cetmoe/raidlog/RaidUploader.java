package com.cetmoe.raidlog;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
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
 * A raid is saved as a draft the moment it finishes. When it is logged it is
 * appended to raids.jsonl and, when uploading is on, put in the outbox before
 * it is sent; then the draft goes. Drafts left by a crash are logged when the
 * plugin next starts. A raid leaves the outbox once the server takes it, or
 * moves to rejected/ if the server refuses it as invalid, so a raid finished
 * without a connection, or while the server is down, is sent by a later retry:
 * every few minutes, and when the plugin starts or its server settings change.
 * A retry only sends raids meant for the server and account now set up.
 * Sending a raid again is safe: the server recognises a raid it already has.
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
	private final Set<Call> calls = ConcurrentHashMap.newKeySet();
	private ScheduledFuture<?> retryTask;
	private volatile boolean running;
	/**
	 * Bumped on shutdown and settings changes; answers to older requests
	 * don't touch the status, chat or outbox.
	 */
	private final AtomicInteger generation = new AtomicInteger();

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
		running = true;
		generation.incrementAndGet();
		store.setDirectory(directory);
		executor.execute(this::recoverDrafts);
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
		running = false;
		generation.incrementAndGet();
		checks.incrementAndGet();
		if (retryTask != null)
		{
			retryTask.cancel(false);
			retryTask = null;
		}
		// The outbox still has them; they go when the plugin next starts.
		for (Call call : calls)
		{
			call.cancel();
		}
		calls.clear();
	}

	/**
	 * Saves a finished raid that may still get points or chest items, so a
	 * crash before it is logged can't lose it.
	 */
	void saveDraft(RaidRecord record)
	{
		executor.execute(() ->
		{
			try
			{
				store.saveDraft(record);
			}
			catch (IOException | RuntimeException e)
			{
				log.warn("raidlog could not save a draft of {}", record.getRaid(), e);
			}
		});
	}

	/**
	 * Logs a finished raid: saves it to file and, when uploading is on,
	 * uploads it.
	 */
	void submit(RaidRecord record)
	{
		executor.execute(() -> logRaid(record, true));
	}

	private void recoverDrafts()
	{
		List<RaidRecord> drafts;
		try
		{
			drafts = store.drafts();
		}
		catch (IOException | RuntimeException e)
		{
			log.warn("raidlog could not read the drafts", e);
			return;
		}
		for (RaidRecord draft : drafts)
		{
			log.debug("raidlog logging {} {} left from an earlier session", draft.getRaid(), draft.getId());
			logRaid(draft, false);
		}
	}

	/**
	 * On the executor. A fresh raid (just finished) reports problems in chat.
	 */
	private void logRaid(RaidRecord record, boolean fresh)
	{
		String name = nameOf(record.getRaid());
		boolean saved = false;
		try
		{
			store.append(record);
			saved = true;
		}
		catch (IOException | RuntimeException e)
		{
			log.warn("raidlog could not save {} to {}", record.getRaid(), RaidStore.LOG_FILE, e);
			chat("Raidlog: could not save " + name + " to file: " + e.getMessage());
		}

		if (!config.uploadEnabled())
		{
			if (saved)
			{
				removeDraft(record);
			}
			return;
		}
		// Never upload other players' names.
		RaidRecord body = record.toBuilder().party(null).build();
		RaidStore.Pending pending = new RaidStore.Pending(record.getId(), record.getRaid(), gson.toJson(body), serverKey(), currentAccount());
		try
		{
			store.enqueue(pending);
			if (saved)
			{
				removeDraft(record);
			}
		}
		catch (IOException | RuntimeException e)
		{
			// Still worth sending; the draft stays, so it is tried again after a restart.
			log.warn("raidlog could not add {} to the outbox", record.getRaid(), e);
		}

		if (!running)
		{
			return;
		}
		HttpUrl url = endpoint("api/plugin/raids");
		String token = config.apiToken().trim();
		if (url == null || token.isEmpty())
		{
			if (fresh)
			{
				chat("Raidlog: " + name + " is saved; set an https server URL and API token in the plugin settings to upload it.");
			}
			return;
		}
		send(pending, url, token, fresh);
	}

	private void removeDraft(RaidRecord record)
	{
		try
		{
			store.removeDraft(record.getId());
		}
		catch (IOException | RuntimeException e)
		{
			log.warn("raidlog could not remove the draft of {}", record.getId(), e);
		}
	}

	/**
	 * Sends the raids in the outbox, on the executor.
	 */
	void retryNow()
	{
		executor.execute(this::sendPending);
	}

	/**
	 * The server settings changed: ignore answers to requests made with the
	 * old ones, and retry with the new ones.
	 */
	void settingsChanged()
	{
		generation.incrementAndGet();
		retryNow();
	}

	private void sendPending()
	{
		if (!running || !config.uploadEnabled())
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
		String server = serverKey();
		String account = currentAccount();
		for (RaidStore.Pending p : pending)
		{
			// A raid waits for the server and account it was meant for; an
			// unknown account waits for the connection check.
			if ((p.getServer() != null && !p.getServer().equals(server))
				|| (p.getAccount() != null && !p.getAccount().equals(account)))
			{
				log.debug("raidlog holding {} for {} / {}", p.getId(), p.getServer(), p.getAccount());
				continue;
			}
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
			boolean insecure = url == null && HttpUrl.parse(config.serverUrl().trim()) != null;
			setStatus(insecure
				? new ConnectionStatus(ConnectionStatus.State.NOT_SET_UP, null, "The server URL must start with https://.")
				: ConnectionStatus.NOT_SET_UP);
			return;
		}
		if (!quiet)
		{
			setStatus(new ConnectionStatus(ConnectionStatus.State.CHECKING, null, url.host()));
		}
		Request request = new Request.Builder().url(url).header("Authorization", "Bearer " + token).get().build();
		Call checkCall = http.newCall(request);
		calls.add(checkCall);
		checkCall.enqueue(new Callback()
		{
			@Override
			public void onFailure(Call call, IOException e)
			{
				calls.remove(call);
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
				calls.remove(call);
				try (ResponseBody body = response.body())
				{
					if (check != checks.get())
					{
						return;
					}
					JsonObject json = parse(body);
					String username = string(json, "username");
					if (response.isSuccessful() && username != null)
					{
						if (setStatus(new ConnectionStatus(ConnectionStatus.State.CONNECTED, username, url.host())))
						{
							// Raids held for this account can go now.
							retryNow();
						}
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

	private boolean setStatus(ConnectionStatus status)
	{
		if (status.equals(this.status))
		{
			return false;
		}
		this.status = status;
		notifyListener();
		return true;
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
		int gen = generation.get();
		Request request = new Request.Builder()
			.url(url)
			.header("Authorization", "Bearer " + token)
			.post(RequestBody.create(JSON, pending.getJson()))
			.build();
		Call upload = http.newCall(request);
		calls.add(upload);
		upload.enqueue(new Callback()
		{
			@Override
			public void onFailure(Call call, IOException e)
			{
				calls.remove(call);
				inFlight.remove(pending.getId());
				log.debug("raidlog upload of {} failed", pending.getId(), e);
				if (gen == generation.get() && fresh)
				{
					setLastUpload(name, "could not reach " + url.host() + ". It is saved and will be retried.");
					chat("Raidlog: could not reach " + url.host() + "; " + name + " is saved and will be uploaded later.");
				}
			}

			@Override
			public void onResponse(Call call, Response response)
			{
				calls.remove(call);
				try (ResponseBody body = response.body())
				{
					int code = response.code();
					boolean current = gen == generation.get();
					if (response.isSuccessful())
					{
						log.debug("raidlog upload of {} done: {}", pending.getId(), code);
						removeFromOutbox(pending);
						if (current)
						{
							setLastUpload(name, null);
							chat("Raidlog: " + name + " logged.");
						}
						return;
					}
					String error = errorMessage(response, parse(body));
					if (!current)
					{
						// Sent with settings since changed; the outbox keeps it.
						log.debug("raidlog ignoring stale answer for {}: {}", pending.getId(), error);
						return;
					}
					if (code == 401 || code == 403)
					{
						setStatus(new ConnectionStatus(ConnectionStatus.State.REJECTED, null, "The server refused the token: " + error + "."));
					}
					if (isRefusal(code))
					{
						// The server refused the raid itself; sending it again
						// won't help. It stays in raids.jsonl and rejected/.
						log.warn("raidlog rejected {}: {}", pending.getId(), error);
						rejectFromOutbox(pending);
						setLastUpload(name, error);
						chat("Raidlog: " + name + " was not logged: " + error);
					}
					else
					{
						// Down, busy, wrong token or wrong URL: the raid may go
						// through later, once that is fixed.
						log.debug("raidlog upload of {} not taken yet: {}", pending.getId(), error);
						if (fresh)
						{
							setLastUpload(name, error + ". It is saved and will be retried.");
							chat("Raidlog: " + name + " was not logged yet: " + error + ". It is saved and will be retried.");
						}
					}
				}
				finally
				{
					inFlight.remove(pending.getId());
				}
			}
		});
	}

	/**
	 * Whether an HTTP status means the server refused the raid itself, so
	 * sending it again won't help. Anything else is retried.
	 */
	static boolean isRefusal(int code)
	{
		return code == 400 || code == 413 || code == 422;
	}

	private void rejectFromOutbox(RaidStore.Pending pending)
	{
		try
		{
			store.reject(pending.getId());
		}
		catch (IOException | RuntimeException e)
		{
			log.warn("raidlog could not move {} to rejected", pending.getId(), e);
		}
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

	@Nullable
	private HttpUrl endpoint(String path)
	{
		return endpoint(config.serverUrl(), path);
	}

	/**
	 * The server URL with path appended; null when it isn't a valid https
	 * URL. Plain http, which would send the token in the clear, is only
	 * allowed to this computer.
	 */
	@Nullable
	static HttpUrl endpoint(String server, String path)
	{
		String base = server.trim();
		if (!base.endsWith("/"))
		{
			base += "/";
		}
		HttpUrl url = HttpUrl.parse(base);
		if (url == null || (!url.isHttps() && !isLocal(url.host())))
		{
			return null;
		}
		return url.resolve(path);
	}

	private static boolean isLocal(String host)
	{
		return host.equals("localhost") || host.equals("127.0.0.1") || host.equals("::1");
	}

	/**
	 * The server raids are sent to now, for matching outbox entries.
	 */
	@Nullable
	private String serverKey()
	{
		HttpUrl url = endpoint("");
		return url == null ? null : url.toString();
	}

	/**
	 * The Raidlog account the token belongs to, when the last check found it.
	 */
	@Nullable
	private String currentAccount()
	{
		ConnectionStatus s = status;
		return s.getState() == ConnectionStatus.State.CONNECTED ? s.getUsername() : null;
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
		catch (JsonParseException | IllegalStateException | ClassCastException e)
		{
			return null;
		}
	}

	private static String errorMessage(Response response, @Nullable JsonObject json)
	{
		String error = string(json, "error");
		return error != null ? error : "HTTP " + response.code();
	}

	/**
	 * A string field of a server answer; null when missing or not a string.
	 */
	@Nullable
	static String string(@Nullable JsonObject json, String key)
	{
		if (json == null)
		{
			return null;
		}
		JsonElement e = json.get(key);
		return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString() : null;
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
