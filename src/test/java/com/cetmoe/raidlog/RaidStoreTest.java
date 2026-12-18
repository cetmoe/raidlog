package com.cetmoe.raidlog;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import net.runelite.client.util.Filepath;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class RaidStoreTest
{
	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	private final Gson gson = new Gson();
	private RaidStore store;
	private Path dir;

	@Before
	public void setUp() throws Exception
	{
		dir = folder.newFolder("raidlog").toPath();
		store = new RaidStore(gson);
		store.setDirectory(() -> Filepath.Unchecked.getRooted(dir));
	}

	private static RaidRecord record(String id)
	{
		RaidSession s = new RaidSession(RaidKind.TOA, Instant.parse("2026-11-29T18:00:00Z"));
		s.setPlayer("Some Player");
		s.seeTeam(2, java.util.Arrays.asList("Some Player", "Friend"));
		s.setRaidLevel(300);
		s.complete(id, Instant.parse("2026-11-29T18:30:00Z"), 1800, 302);
		s.setPoints(40000, 21000);
		return s.toRecord();
	}

	@Test
	public void appendWritesOneJsonObjectPerLine() throws Exception
	{
		store.append(record("a"));
		store.append(record("b"));

		List<String> lines = Files.readAllLines(dir.resolve(RaidStore.LOG_FILE), StandardCharsets.UTF_8);
		assertEquals(2, lines.size());
		JsonObject json = gson.fromJson(lines.get(0), JsonObject.class);
		assertEquals("raidlog-raid", json.get("format").getAsString());
		assertEquals(1, json.get("version").getAsInt());
		assertEquals("a", json.get("id").getAsString());
		assertEquals("toa:302:2:1800:2026-11-29T18:30", json.get("raid_key").getAsString());
		assertEquals("Some Player", json.get("player").getAsString());
		assertEquals("toa", json.get("raid").getAsString());
		assertEquals(300, json.get("raid_level").getAsInt());
		assertEquals("2026-11-29T18:30:00Z", json.get("completed_at").getAsString());
		assertEquals(1800, json.get("duration_seconds").getAsLong());
		assertEquals(2, json.get("team_size").getAsInt());
		assertEquals(2, json.getAsJsonArray("party").size());
		assertEquals(0, json.get("deaths").getAsInt());
		assertEquals(21000, json.get("points").getAsInt());
		assertEquals(40000, json.get("team_points").getAsInt());
		assertFalse("unknown values are left out", json.has("mode"));
		assertFalse(json.has("partial"));
	}

	@Test
	public void outboxKeepsUploadsUntilRemoved() throws Exception
	{
		String body = gson.toJson(record("11111111-2222-3333-4444-555555555555").toBuilder().party(null).build());
		store.enqueue(new RaidStore.Pending("11111111-2222-3333-4444-555555555555", "toa", body, "https://raids.example/", "me"));

		List<RaidStore.Pending> pending = store.pending();
		assertEquals(1, pending.size());
		assertEquals("toa", pending.get(0).getRaid());
		assertFalse(gson.fromJson(pending.get(0).getJson(), JsonObject.class).has("party"));
		assertEquals("https://raids.example/", pending.get(0).getServer());
		assertEquals("me", pending.get(0).getAccount());

		store.remove("11111111-2222-3333-4444-555555555555");
		assertEquals(Collections.emptyList(), store.pending());
	}

	@Test
	public void outboxSkipsFilesThatAreNotUploads() throws Exception
	{
		store.enqueue(new RaidStore.Pending("good", "toa", gson.toJson(record("good")), null, null));
		Files.write(dir.resolve("outbox").resolve("broken.json"), "{not json".getBytes(StandardCharsets.UTF_8));
		Files.write(dir.resolve("outbox").resolve("other.json"), "{\"id\":\"mismatch\"}".getBytes(StandardCharsets.UTF_8));

		List<RaidStore.Pending> pending = store.pending();
		assertEquals(1, pending.size());
		assertEquals("good", pending.get(0).getId());
		assertTrue(Files.exists(dir.resolve("outbox").resolve("broken.json")));
	}

	@Test
	public void outboxReadsFilesWithoutServerOrAccount() throws Exception
	{
		Files.createDirectories(dir.resolve("outbox"));
		Files.write(dir.resolve("outbox").resolve("old.json"), gson.toJson(record("old")).getBytes(StandardCharsets.UTF_8));

		List<RaidStore.Pending> pending = store.pending();
		assertEquals(1, pending.size());
		assertEquals("old", pending.get(0).getId());
		assertNull(pending.get(0).getServer());
		assertNull(pending.get(0).getAccount());
	}

	@Test
	public void rejectMovesTheUploadOutOfTheOutbox() throws Exception
	{
		store.enqueue(new RaidStore.Pending("bad", "toa", gson.toJson(record("bad")), null, null));
		store.reject("bad");

		assertEquals(Collections.emptyList(), store.pending());
		assertTrue(Files.exists(dir.resolve("rejected").resolve("bad.json")));
	}

	@Test
	public void draftsAreReplacedAndRemoved() throws Exception
	{
		store.saveDraft(record("d"));
		store.saveDraft(record("d").toBuilder().points(123).build());

		List<RaidRecord> drafts = store.drafts();
		assertEquals(1, drafts.size());
		assertEquals(Integer.valueOf(123), drafts.get(0).getPoints());
		assertEquals(2, drafts.get(0).getParty().size());

		store.removeDraft("d");
		assertEquals(Collections.emptyList(), store.drafts());
	}

	@Test
	public void draftsSkipFilesThatAreNotRaids() throws Exception
	{
		store.saveDraft(record("d"));
		Files.write(dir.resolve("drafts").resolve("x.json"), "\"text\"".getBytes(StandardCharsets.UTF_8));

		assertEquals(1, store.drafts().size());
	}
}
