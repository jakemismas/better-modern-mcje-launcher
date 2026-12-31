package com.skcraft.launcher.auth.microsoft;

import com.google.common.base.Charsets;
import com.skcraft.launcher.Launcher;
import com.skcraft.launcher.util.SharedLocale;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import lombok.extern.java.Log;
import org.apache.commons.io.IOUtils;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Log
public class OauthHttpHandler {
	private final ExecutorService executor = Executors.newCachedThreadPool();
	private final HttpServer server;
	private final CompletableFuture<OauthResult> result = new CompletableFuture<>();

	public OauthHttpHandler() throws IOException {
		server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);

		server.createContext("/", new Handler());
		server.setExecutor(executor);
		server.start();
	}

	public int getPort() {
		return server.getAddress().getPort();
	}

	public OauthResult await(long timeout, TimeUnit unit) throws InterruptedException, TimeoutException {
		OauthResult answer;
		try {
			answer = result.get(timeout, unit);
		} catch (ExecutionException e) {
			throw new IllegalStateException(e);
		}

		// Give the browser time to load the page
		server.stop(3);

		return answer;
	}

	/**
	 * Free the port at once, also if there has been no answer.
	 */
	public void close() {
		server.stop(0);
		executor.shutdownNow();
	}

	/**
	 * Get a value from the query. The values are split before they are decoded, because
	 * they can contain the characters that separate them.
	 */
	private static String getParameter(String query, String name) throws IOException {
		if (query == null) {
			return null;
		}

		for (String pair : query.split("&")) {
			if (pair.startsWith(name + "=")) {
				// A plus sign has to stay as it is in the login code
				String value = pair.substring(name.length() + 1).replace("+", "%2B");
				try {
					return URLDecoder.decode(value, "UTF-8");
				} catch (IllegalArgumentException e) {
					return value;
				}
			}
		}
		return null;
	}

	private class Handler implements HttpHandler {
		@Override
		public void handle(HttpExchange httpExchange) throws IOException {
			String query = httpExchange.getRequestURI().getRawQuery();
			String error = getParameter(query, "error");
			String code = getParameter(query, "code");
			String page = "login.html";
			String heading = "";

			if (error != null) {
				String description = getParameter(query, "error_description");
				OauthResult.Error answer = new OauthResult.Error(error,
						description != null ? description.replace('+', ' ') : null);
				result.complete(answer);

				page = "login-failed.html";
				heading = SharedLocale.tr(answer.isCancelled() ? "login.page.cancelled" : "login.page.failed");
			} else if (code != null) {
				result.complete(new OauthResult.Success(code));
			} else {
				// Not the answer of Microsoft, for example a browser that asks for an icon
				httpExchange.sendResponseHeaders(404, -1);
				httpExchange.close();
				return;
			}

			byte[] response;
			InputStream is = Launcher.class.getResourceAsStream(page);
			if (is != null) {
				response = IOUtils.toByteArray(is);
			} else {
				response = ("Unable to fetch resource " + page).getBytes(Charsets.UTF_8);
			}

			InputStream iconStream = Launcher.class.getResourceAsStream("icon.png");
			if (iconStream != null) {
				byte[] iconBytes = IOUtils.toByteArray(iconStream);
				String encodedIcon = Base64.getEncoder().encodeToString(iconBytes);
				response = String.format(new String(response, Charsets.UTF_8), encodedIcon, heading).getBytes(Charsets.UTF_8);
			} else {
				log.warning("Unable to fetch resource icon.png");
			}

			httpExchange.sendResponseHeaders(200, response.length);
			httpExchange.getResponseBody().write(response);
			httpExchange.getResponseBody().flush();
			httpExchange.getResponseBody().close();
		}
	}
}
