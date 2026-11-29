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
 * <li>outbox/&lt;id&gt;.json: the upload of each raid the server hasn't taken
 * yet, kept until it does, so raids finished offline are uploaded later.</li>
 * </ul>
 * Does disk IO: never call it on the client thread.
 */
@Slf4j
@Singleton
class RaidStore
{
	static final String LOG_FILE = "raids.jsonl";
	private static final String OUTBOX = "outbox";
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
	 * Keeps the upload body of a raid until {@link #remove} is called. Written
	 * to a temporary file and moved into place, so the outbox never holds a
	 * half-written upload.
	 */
	synchronized void enqueue(String id, String json) throws IOException
	{
		Filepath outbox = outbox();
		Filepath tmp = outbox.createTempFile(id, ".tmp");
		tmp.write(json);
		tmp.moveTo(outbox.joinSegment(id + EXTENSION), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
	}

	synchronized void remove(String id) throws IOException
	{
		outbox().joinSegment(id + EXTENSION).deleteIfExists();
	}

	/**
	 * The uploads in the outbox. A file that can't be read is skipped (and
	 * left in place).
	 */
	synchronized List<Pending> pending() throws IOException
	{
		List<Filepath> files;
		try (Stream<Filepath> walk = outbox().walk(1))
		{
			files = walk.filter(f -> f.isFile() && f.getFileName().endsWith(EXTENSION))
				.sorted()
				.collect(Collectors.toList());
		}
		List<Pending> pending = new ArrayList<>();
		for (Filepath file : files)
		{
			String name = file.getFileName();
			String id = name.substring(0, name.length() - EXTENSION.length());
			try (Reader reader = file.openReader())
			{
				JsonObject json = gson.fromJson(reader, JsonObject.class);
				if (json == null || !json.has("id") || !id.equals(json.get("id").getAsString()))
				{
					log.warn("raidlog: skipping outbox file {}: not a raid upload", name);
					continue;
				}
				String raid = json.has("raid") ? json.get("raid").getAsString() : "raid";
				pending.add(new Pending(id, raid, json.toString()));
			}
			catch (JsonParseException | IllegalStateException | UnsupportedOperationException e)
			{
				log.warn("raidlog: skipping outbox file {}", name, e);
			}
		}
		return pending;
	}

	private Filepath outbox() throws IOException
	{
		Filepath outbox = directory().joinSegment(OUTBOX);
		outbox.createDirectories();
		return outbox;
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
	 * A raid waiting to be uploaded: its id, raid name and request body.
	 */
	@Value
	static class Pending
	{
		String id;
		String raid;
		String json;
	}
}
