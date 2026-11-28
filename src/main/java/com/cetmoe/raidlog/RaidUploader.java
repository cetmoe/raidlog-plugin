package com.cetmoe.raidlog;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import javax.annotation.Nullable;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ChatMessageType;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.chat.ChatColorType;
import net.runelite.client.chat.ChatMessageBuilder;
import net.runelite.client.chat.ChatMessageManager;
import net.runelite.client.chat.QueuedMessage;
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
 * Sends finished raids to the Raidlog server. Requests run on OkHttp's
 * threads; a failed upload that may succeed later (network error, server
 * error) is retried a few times. Retrying is safe: the server recognises a
 * raid it already has and doesn't log it twice.
 */
@Slf4j
@Singleton
class RaidUploader
{
	private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
	private static final long[] RETRY_DELAYS_SECONDS = {15, 60, 300};

	private final OkHttpClient http;
	private final Gson gson;
	private final RaidlogConfig config;
	private final ChatMessageManager chatMessageManager;
	private final ClientThread clientThread;
	private final ScheduledExecutorService executor;

	private final List<ScheduledFuture<?>> retries = new ArrayList<>();

	@Inject
	RaidUploader(OkHttpClient http, Gson gson, RaidlogConfig config, ChatMessageManager chatMessageManager, ClientThread clientThread, ScheduledExecutorService executor)
	{
		this.http = http;
		this.gson = gson;
		this.config = config;
		this.chatMessageManager = chatMessageManager;
		this.clientThread = clientThread;
		this.executor = executor;
	}

	/**
	 * Cancels pending retries.
	 */
	void shutDown()
	{
		synchronized (retries)
		{
			retries.forEach(f -> f.cancel(false));
			retries.clear();
		}
	}

	void upload(RaidRecord record)
	{
		if (!config.uploadEnabled())
		{
			return;
		}
		HttpUrl url = endpoint("api/plugin/raids");
		String token = config.apiToken().trim();
		if (url == null || token.isEmpty())
		{
			chat("Raidlog: set the server URL and API token in the plugin settings to upload raids.");
			return;
		}
		send(record, url, token, 0);
	}

	/**
	 * Checks the server URL and token, and says in chat who they log raids
	 * for.
	 */
	void checkConnection()
	{
		HttpUrl url = endpoint("api/plugin/me");
		String token = config.apiToken().trim();
		if (url == null || token.isEmpty())
		{
			return;
		}
		Request request = new Request.Builder().url(url).header("Authorization", "Bearer " + token).get().build();
		http.newCall(request).enqueue(new Callback()
		{
			@Override
			public void onFailure(Call call, IOException e)
			{
				log.debug("raidlog connection check failed", e);
				chat("Raidlog: could not reach " + url.host() + ".");
			}

			@Override
			public void onResponse(Call call, Response response)
			{
				try (ResponseBody body = response.body())
				{
					JsonObject json = parse(body);
					if (response.isSuccessful() && json != null && json.has("username"))
					{
						chat("Raidlog: connected to " + url.host() + " as " + json.get("username").getAsString() + ".");
					}
					else
					{
						chat("Raidlog: " + url.host() + " refused the token: " + errorMessage(response, json));
					}
				}
			}
		});
	}

	private void send(RaidRecord record, HttpUrl url, String token, int attempt)
	{
		Request request = new Request.Builder()
			.url(url)
			.header("Authorization", "Bearer " + token)
			.post(RequestBody.create(JSON, gson.toJson(record)))
			.build();
		http.newCall(request).enqueue(new Callback()
		{
			@Override
			public void onFailure(Call call, IOException e)
			{
				log.debug("raidlog upload failed (attempt {})", attempt + 1, e);
				retryOrGiveUp(record, url, token, attempt, "could not reach " + url.host());
			}

			@Override
			public void onResponse(Call call, Response response)
			{
				try (ResponseBody body = response.body())
				{
					if (response.isSuccessful())
					{
						log.debug("raidlog upload of {} done: {}", record.getRaid(), response.code());
						chat("Raidlog: " + nameOf(record) + " logged.");
						return;
					}
					String error = errorMessage(response, parse(body));
					if (response.code() >= 500 || response.code() == 429)
					{
						retryOrGiveUp(record, url, token, attempt, error);
					}
					else
					{
						// The request itself is wrong (bad token, rejected values):
						// sending it again won't help.
						log.warn("raidlog rejected {}: {}", record.getRaid(), error);
						chat("Raidlog: " + nameOf(record) + " was not logged: " + error);
					}
				}
			}
		});
	}

	private void retryOrGiveUp(RaidRecord record, HttpUrl url, String token, int attempt, String error)
	{
		if (attempt >= RETRY_DELAYS_SECONDS.length)
		{
			chat("Raidlog: " + nameOf(record) + " was not logged: " + error + ".");
			return;
		}
		synchronized (retries)
		{
			retries.removeIf(ScheduledFuture::isDone);
			retries.add(executor.schedule(() -> send(record, url, token, attempt + 1), RETRY_DELAYS_SECONDS[attempt], TimeUnit.SECONDS));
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

	private static String nameOf(RaidRecord record)
	{
		for (RaidKind kind : RaidKind.values())
		{
			if (kind.getApiName().equals(record.getRaid()))
			{
				return kind.getDisplayName();
			}
		}
		return record.getRaid();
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
