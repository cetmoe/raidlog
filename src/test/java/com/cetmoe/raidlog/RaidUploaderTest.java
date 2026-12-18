package com.cetmoe.raidlog;

import com.google.common.util.concurrent.MoreExecutors;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import net.runelite.client.util.Filepath;
import okhttp3.Dispatcher;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class RaidUploaderTest
{
	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	private final Gson gson = new Gson();
	private final TestConfig config = new TestConfig();
	private final List<Request> requests = Collections.synchronizedList(new ArrayList<>());
	private volatile int answer = 201;

	private ScheduledExecutorService executor;
	private RaidStore store;
	private RaidUploader uploader;
	private Path dir;

	private static class TestConfig implements RaidlogConfig
	{
		volatile String server = "https://raids.example";

		@Override
		public boolean uploadEnabled()
		{
			return true;
		}

		@Override
		public String serverUrl()
		{
			return server;
		}

		@Override
		public String apiToken()
		{
			return "token";
		}

		@Override
		public boolean chatMessages()
		{
			return false;
		}
	}

	@Before
	public void setUp() throws Exception
	{
		dir = folder.newFolder("raidlog").toPath();
		executor = Executors.newSingleThreadScheduledExecutor();
		store = new RaidStore(gson);
		// Requests run on the calling thread, so they are done once the executor is.
		OkHttpClient http = new OkHttpClient.Builder()
			.dispatcher(new Dispatcher(MoreExecutors.newDirectExecutorService()))
			.addInterceptor(chain ->
			{
				requests.add(chain.request());
				return new Response.Builder()
					.request(chain.request())
					.protocol(Protocol.HTTP_1_1)
					.code(answer)
					.message("test")
					.body(ResponseBody.create(MediaType.parse("application/json"), "{\"error\":\"nope\"}"))
					.build();
			})
			.build();
		uploader = new RaidUploader(http, gson, config, store, null, null, executor);
	}

	@After
	public void tearDown()
	{
		uploader.shutDown();
		executor.shutdownNow();
	}

	private void start() throws Exception
	{
		uploader.startUp(() -> Filepath.Unchecked.getRooted(dir));
		flush();
	}

	private void flush() throws Exception
	{
		executor.submit(() ->
		{
		}).get();
	}

	private static RaidRecord record(String id)
	{
		RaidSession s = new RaidSession(RaidKind.TOA, Instant.parse("2026-11-29T18:00:00Z"));
		s.setRaidLevel(300);
		s.seeTeam(2, java.util.Arrays.asList("Some Player", "Friend"));
		s.complete(id, Instant.parse("2026-11-29T18:30:00Z"), 1800, 302);
		return s.toRecord();
	}

	private List<String> logged() throws Exception
	{
		Path log = dir.resolve(RaidStore.LOG_FILE);
		return Files.exists(log) ? Files.readAllLines(log, StandardCharsets.UTF_8) : Collections.emptyList();
	}

	@Test
	public void acceptedRaidLeavesOutboxAndDraft() throws Exception
	{
		start();
		uploader.saveDraft(record("a"));
		uploader.submit(record("a"));
		flush();

		assertEquals(1, requests.size());
		assertEquals("https://raids.example/api/plugin/raids", requests.get(0).url().toString());
		assertEquals(1, logged().size());
		assertTrue(store.pending().isEmpty());
		assertTrue(store.drafts().isEmpty());
	}

	@Test
	public void uploadsNeverIncludeTheParty() throws Exception
	{
		start();
		uploader.submit(record("a"));
		flush();

		okio.Buffer body = new okio.Buffer();
		requests.get(0).body().writeTo(body);
		assertFalse(gson.fromJson(body.readUtf8(), JsonObject.class).has("party"));
		assertTrue(gson.fromJson(logged().get(0), JsonObject.class).has("party"));
	}

	@Test
	public void unexpectedClientErrorsAreRetried() throws Exception
	{
		answer = 404;
		start();
		uploader.submit(record("a"));
		flush();

		assertEquals(1, store.pending().size());
		assertFalse(Files.exists(dir.resolve("rejected").resolve("a.json")));
	}

	@Test
	public void refusedRaidMovesToRejected() throws Exception
	{
		answer = 422;
		start();
		uploader.submit(record("a"));
		flush();

		assertTrue(store.pending().isEmpty());
		assertTrue(Files.exists(dir.resolve("rejected").resolve("a.json")));
		assertEquals(1, logged().size());
	}

	@Test
	public void leftoverDraftsAreLoggedOnStart() throws Exception
	{
		store.setDirectory(() -> Filepath.Unchecked.getRooted(dir));
		store.saveDraft(record("crashed"));

		start();

		assertEquals(1, logged().size());
		assertTrue(store.drafts().isEmpty());
		assertEquals(1, requests.size());
	}

	@Test
	public void outboxWaitsForItsServer() throws Exception
	{
		store.setDirectory(() -> Filepath.Unchecked.getRooted(dir));
		store.enqueue(new RaidStore.Pending("a", "toa", gson.toJson(record("a")), "https://other.example/", null));

		start();
		assertTrue(requests.isEmpty());

		config.server = "https://other.example";
		uploader.settingsChanged();
		flush();
		assertEquals(1, requests.size());
		assertEquals("other.example", requests.get(0).url().host());
	}

	@Test
	public void outboxWaitsForItsAccount() throws Exception
	{
		store.setDirectory(() -> Filepath.Unchecked.getRooted(dir));
		store.enqueue(new RaidStore.Pending("a", "toa", gson.toJson(record("a")), null, "someone"));

		start();
		assertTrue("account not known yet", requests.isEmpty());
		assertEquals(1, store.pending().size());
	}

	@Test
	public void nothingIsSentAfterShutdown() throws Exception
	{
		start();
		uploader.shutDown();
		uploader.submit(record("a"));
		flush();

		assertTrue(requests.isEmpty());
		assertEquals(1, logged().size());
		assertEquals(1, store.pending().size());
	}

	@Test
	public void endpointNeedsHttpsExceptLocally()
	{
		assertNotNull(RaidUploader.endpoint("https://raids.example", "api/plugin/me"));
		assertEquals("https://raids.example/sub/api/plugin/me", RaidUploader.endpoint(" https://raids.example/sub ", "api/plugin/me").toString());
		assertNull(RaidUploader.endpoint("http://raids.example", "api/plugin/me"));
		assertNotNull(RaidUploader.endpoint("http://localhost:8080", "api/plugin/me"));
		assertNotNull(RaidUploader.endpoint("http://127.0.0.1:8080", "api/plugin/me"));
		assertNull(RaidUploader.endpoint("not a url", "api/plugin/me"));
	}

	@Test
	public void refusals()
	{
		assertTrue(RaidUploader.isRefusal(400));
		assertTrue(RaidUploader.isRefusal(422));
		assertFalse(RaidUploader.isRefusal(404));
		assertFalse(RaidUploader.isRefusal(408));
		assertFalse(RaidUploader.isRefusal(500));
	}

	@Test
	public void answerFieldsMustBeStrings()
	{
		JsonObject json = gson.fromJson("{\"a\":\"x\",\"b\":1,\"c\":{},\"d\":null}", JsonObject.class);
		assertEquals("x", RaidUploader.string(json, "a"));
		assertNull(RaidUploader.string(json, "b"));
		assertNull(RaidUploader.string(json, "c"));
		assertNull(RaidUploader.string(json, "d"));
		assertNull(RaidUploader.string(json, "missing"));
		assertNull(RaidUploader.string(null, "a"));
	}
}
