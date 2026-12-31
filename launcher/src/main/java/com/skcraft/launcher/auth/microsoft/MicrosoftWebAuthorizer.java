package com.skcraft.launcher.auth.microsoft;

import com.skcraft.launcher.auth.AuthenticationException;
import com.skcraft.launcher.util.HttpRequest;
import com.skcraft.launcher.util.SharedLocale;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * Handles the Microsoft leg of OAuth authorization.
 */
@RequiredArgsConstructor
public class MicrosoftWebAuthorizer {
	private static final int TIME_LIMIT_MINUTES = 10;

	private final String clientId;
	@Getter private String redirectUri;

	/**
	 * Let the player log in with a browser and wait for the answer.
	 *
	 * @param openPage opens the given login page
	 * @return the answer of Microsoft
	 */
	public OauthResult authorize(Consumer<URI> openPage) throws IOException, AuthenticationException, InterruptedException {
		OauthHttpHandler httpHandler = new OauthHttpHandler();

		try {
			openPage.accept(generateInteractiveUrl(httpHandler.getPort()));
			return httpHandler.await(TIME_LIMIT_MINUTES, TimeUnit.MINUTES);
		} catch (TimeoutException e) {
			throw new AuthenticationException(e, SharedLocale.tr("login.microsoft.tookTooLong"));
		} finally {
			httpHandler.close();
		}
	}

	private URI generateInteractiveUrl(int port) throws AuthenticationException {
		redirectUri = "http://localhost:" + port;

		URI interactive;
		try {
			HttpRequest.Form query = HttpRequest.Form.form();
			query.add("client_id", clientId);
			query.add("scope", "XboxLive.signin XboxLive.offline_access");
			query.add("response_type", "code");
			query.add("redirect_uri", redirectUri);
			query.add("prompt", "select_account");

			interactive = new URI("https://login.microsoftonline.com/consumers/oauth2/v2.0/authorize?"
					+ query.toString());
		} catch (URISyntaxException e) {
			throw new AuthenticationException(e, "Failed to generate OAuth URL");
		}

		return interactive;
	}
}
