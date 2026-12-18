package com.cetmoe.raidlog;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.annotation.Nullable;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.Value;
import lombok.extern.slf4j.Slf4j;
import net.runelite.client.util.Filepath;

/**
 * The plugin's files, in its plugin data directory:
 * <ul>
 * <li>raids.jsonl: every finished raid, one JSON object per line, whether or
 * not it was uploaded.</li>
 * <li>drafts/&lt;id&gt;.json: a finished raid not yet logged, saved the moment
 * it ends so a crash can't lose it.</li>
 * <li>outbox/&lt;id&gt;.json: the upload of each raid the server hasn't taken
 * yet, kept until it does, so raids finished offline are uploaded later.</li>
 * <li>rejected/&lt;id&gt;.json: uploads the server refused as invalid; move one
 * back to outbox/ to send it again.</li>
 * </ul>
 * Does disk IO: never call it on the client thread.
 */
@Slf4j
@Singleton
class RaidStore
{
	static final String LOG_FILE = "raids.jsonl";
	private static final String DRAFTS = "drafts";
	private static final String OUTBOX = "outbox";
	private static final String REJECTED = "rejected";
	private static final String EXTENSION = ".json";

	private final Gson gson;

	private Callable<Filepath> directorySource;
	private Filepath directory;

	@Inject
	RaidStore(Gson gson)
	{
		this.gson = gson;
	}

	/**
	 * Sets where the files go; the directory is only looked up (and created)
	 * on first use.
	 */
	synchronized void setDirectory(Callable<Filepath> source)
	{
		directorySource = source;
		directory = null;
	}

	/**
	 * Appends the raid to raids.jsonl.
	 */
	synchronized void append(RaidRecord record) throws IOException
	{
		directory().joinSegment(LOG_FILE)
			.write(gson.toJson(record) + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
	}

	/**
	 * Saves a finished raid until {@link #removeDraft} is called, replacing
	 * any earlier draft of it.
	 */
	synchronized void saveDraft(RaidRecord record) throws IOException
	{
		writeAtomically(folder(DRAFTS), record.getId(), gson.toJson(record));
	}

	synchronized void removeDraft(String id) throws IOException
	{
		folder(DRAFTS).joinSegment(id + EXTENSION).deleteIfExists();
	}

	/**
	 * The saved drafts. A file that can't be read is skipped (and left in place).
	 */
	synchronized List<RaidRecord> drafts() throws IOException
	{
		List<RaidRecord> drafts = new ArrayList<>();
		for (Filepath file : files(folder(DRAFTS)))
		{
			try (Reader reader = file.openReader())
			{
				RaidRecord record = gson.fromJson(reader, RaidRecord.class);
				if (record == null || record.getId() == null || !file.getFileName().equals(record.getId() + EXTENSION))
				{
					log.warn("raidlog: skipping draft {}: not a raid", file.getFileName());
					continue;
				}
				drafts.add(record);
			}
			catch (JsonParseException | IllegalStateException | UnsupportedOperationException | ClassCastException e)
			{
				log.warn("raidlog: skipping draft {}", file.getFileName(), e);
			}
		}
		return drafts;
	}

	/**
	 * Keeps an upload until {@link #remove} or {@link #reject} is called.
	 */
	synchronized void enqueue(Pending pending) throws IOException
	{
		JsonObject entry = new JsonObject();
		if (pending.getServer() != null)
		{
			entry.addProperty("server", pending.getServer());
		}
		if (pending.getAccount() != null)
		{
			entry.addProperty("account", pending.getAccount());
		}
		entry.add("body", gson.fromJson(pending.getJson(), JsonObject.class));
		writeAtomically(outbox(), pending.getId(), gson.toJson(entry));
	}

	synchronized void remove(String id) throws IOException
	{
		outbox().joinSegment(id + EXTENSION).deleteIfExists();
	}

	/**
	 * Moves an upload the server refused out of the outbox, into rejected/.
	 */
	synchronized void reject(String id) throws IOException
	{
		Filepath file = outbox().joinSegment(id + EXTENSION);
		if (file.isFile())
		{
			file.moveTo(folder(REJECTED).joinSegment(id + EXTENSION), StandardCopyOption.REPLACE_EXISTING);
		}
	}

	/**
	 * The uploads in the outbox. A file that can't be read is skipped (and
	 * left in place).
	 */
	synchronized List<Pending> pending() throws IOException
	{
		List<Pending> pending = new ArrayList<>();
		for (Filepath file : files(outbox()))
		{
			String name = file.getFileName();
			String id = name.substring(0, name.length() - EXTENSION.length());
			try (Reader reader = file.openReader())
			{
				JsonObject entry = gson.fromJson(reader, JsonObject.class);
				// Older outbox files hold the bare upload, with no server or account.
				JsonObject json = entry != null && entry.has("body") ? entry.getAsJsonObject("body") : entry;
				if (json == null || !json.has("id") || !id.equals(json.get("id").getAsString()))
				{
					log.warn("raidlog: skipping outbox file {}: not a raid upload", name);
					continue;
				}
				String raid = json.has("raid") ? json.get("raid").getAsString() : "raid";
				String server = entry.has("server") ? entry.get("server").getAsString() : null;
				String account = entry.has("account") ? entry.get("account").getAsString() : null;
				pending.add(new Pending(id, raid, json.toString(), server, account));
			}
			catch (JsonParseException | IllegalStateException | UnsupportedOperationException | ClassCastException e)
			{
				log.warn("raidlog: skipping outbox file {}", name, e);
			}
		}
		return pending;
	}

	private Filepath outbox() throws IOException
	{
		return folder(OUTBOX);
	}

	private Filepath folder(String name) throws IOException
	{
		Filepath folder = directory().joinSegment(name);
		folder.createDirectories();
		return folder;
	}

	private static List<Filepath> files(Filepath folder) throws IOException
	{
		try (Stream<Filepath> walk = folder.walk(1))
		{
			return walk.filter(f -> f.isFile() && f.getFileName().endsWith(EXTENSION))
				.sorted()
				.collect(Collectors.toList());
		}
	}

	/**
	 * Written to a temporary file and moved into place, so a crash never
	 * leaves a half-written file.
	 */
	private static void writeAtomically(Filepath folder, String id, String json) throws IOException
	{
		Filepath tmp = folder.createTempFile(id, ".tmp");
		tmp.write(json);
		tmp.moveTo(folder.joinSegment(id + EXTENSION), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
	}

	private Filepath directory() throws IOException
	{
		if (directory == null)
		{
			if (directorySource == null)
			{
				throw new IOException("plugin directory not set");
			}
			try
			{
				directory = directorySource.call();
			}
			catch (IOException e)
			{
				throw e;
			}
			catch (Exception e)
			{
				throw new IOException(e);
			}
			directory.createDirectories();
		}
		return directory;
	}

	/**
	 * A raid waiting to be uploaded: its id, raid name, request body, and the
	 * server URL and Raidlog account it was meant for (null when not known).
	 */
	@Value
	static class Pending
	{
		String id;
		String raid;
		String json;
		@Nullable
		String server;
		@Nullable
		String account;
	}
}
