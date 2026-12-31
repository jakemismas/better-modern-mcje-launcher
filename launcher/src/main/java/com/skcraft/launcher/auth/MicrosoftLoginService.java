package com.skcraft.launcher.auth;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import com.skcraft.launcher.auth.microsoft.MicrosoftWebAuthorizer;
import com.skcraft.launcher.auth.microsoft.MinecraftServicesAuthorizer;
import com.skcraft.launcher.auth.microsoft.OauthResult;
import com.skcraft.launcher.auth.microsoft.XboxTokenAuthorizer;
import com.skcraft.launcher.auth.microsoft.model.McAuthResponse;
import com.skcraft.launcher.auth.microsoft.model.McProfileResponse;
import com.skcraft.launcher.auth.microsoft.model.TokenResponse;
import com.skcraft.launcher.auth.microsoft.model.XboxAuthorization;
import com.skcraft.launcher.auth.skin.MinecraftSkinService;
import com.skcraft.launcher.util.HttpRequest;
import com.skcraft.launcher.util.SharedLocale;
import lombok.Data;
import lombok.RequiredArgsConstructor;

import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;

import static com.skcraft.launcher.util.HttpRequest.url;

@RequiredArgsConstructor
public class MicrosoftLoginService implements LoginService {
	private static final URL MS_TOKEN_URL = url("https://login.live.com/oauth20_token.srf");

	private final String clientId;

	/**
	 * Trigger a full login sequence with the Microsoft authenticator.
	 *
	 * @param openPage Opens the given login page in a browser.
	 * @param oauthDone Callback called when OAuth is complete and automatic login is about to begin.
	 * @return Valid {@link Session} instance representing the logged-in player.
	 * @throws IOException if any I/O error occurs.
	 * @throws InterruptedException if the current thread is interrupted
	 * @throws AuthenticationException if authentication fails in any way, this is thrown with a human-useful message.
	 */
	public Session login(Consumer<URI> openPage, Receiver oauthDone) throws IOException, InterruptedException, AuthenticationException {
		MicrosoftWebAuthorizer authorizer = new MicrosoftWebAuthorizer(clientId);
		OauthResult auth = authorizer.authorize(openPage);

		if (auth.isError()) {
			OauthResult.Error error = (OauthResult.Error) auth;
			if (error.isCancelled()) {
				// The page in the browser has already said so
				throw new CancellationException(error.getErrorMessage());
			}
			throw new AuthenticationException(error.getErrorCode() + ": " + error.getErrorMessage(),
					SharedLocale.tr("login.microsoft.refused"));
		}

		try {
			TokenResponse response = exchangeToken(form -> {
				form.add("grant_type", "authorization_code");
				form.add("redirect_uri", authorizer.getRedirectUri());
				form.add("code", ((OauthResult.Success) auth).getAuthCode());
			});

			oauthDone.tell();
			Profile session = performLogin(response.getAccessToken(), null);
			session.setRefreshToken(response.getRefreshToken());

			return session;
		} catch (IOException | RuntimeException e) {
			throw new LoginUnavailableException(e);
		}
	}

	@Override
	public Session restore(SavedSession savedSession)
			throws IOException, InterruptedException, AuthenticationException {
		String refreshToken = savedSession.getRefreshToken();
		if (refreshToken == null) {
			throw new AuthenticationException("No refresh token", SharedLocale.tr("login.microsoft.refused"), true);
		}

		try {
			TokenResponse response = exchangeToken(form -> {
				form.add("grant_type", "refresh_token");
				form.add("refresh_token", refreshToken);
			});

			Profile session = performLogin(response.getAccessToken(), savedSession);
			// The old one stays valid if there is no new one
			session.setRefreshToken(response.getRefreshToken() != null ? response.getRefreshToken() : refreshToken);

			return session;
		} catch (IOException | RuntimeException e) {
			throw new LoginUnavailableException(e);
		}
	}

	private TokenResponse exchangeToken(Consumer<HttpRequest.Form> formConsumer)
			throws IOException, InterruptedException, AuthenticationException {
		HttpRequest.Form form = HttpRequest.Form.form();
		form.add("client_id", clientId);
		formConsumer.accept(form);

		return HttpRequest.post(MS_TOKEN_URL)
				.bodyForm(form)
				.execute()
				.expectResponseCodeOr(200, (req) -> {
					LoginUnavailableException.checkOutage(req);
					TokenError error = req.returnContent().asJson(TokenError.class);

					return new AuthenticationException(error.error + ": " + error.errorDescription,
							SharedLocale.tr("login.microsoft.refused"), true);
				})
				.returnContent()
				.asJson(TokenResponse.class);
	}

	private Profile performLogin(String microsoftToken, SavedSession previous)
			throws IOException, InterruptedException, AuthenticationException {
		XboxAuthorization xboxAuthorization = XboxTokenAuthorizer.authorizeWithXbox(microsoftToken);
		McAuthResponse auth = MinecraftServicesAuthorizer.authorizeWithMinecraft(xboxAuthorization);
		McProfileResponse profile = MinecraftServicesAuthorizer.getUserProfile(auth);

		Profile session = new Profile(auth, profile);
		if (previous != null && previous.getAvatarImage() != null) {
			session.setAvatarImage(previous.getAvatarImage());
		} else {
			session.setAvatarImage(MinecraftSkinService.fetchSkinHead(profile));
		}

		return session;
	}

	@Data
	public static class Profile implements Session {
		private final McAuthResponse auth;
		private final McProfileResponse profile;
		private final Map<String, String> userProperties = Collections.emptyMap();
		private String refreshToken;
		private byte[] avatarImage;

		@Override
		public String getUuid() {
			return profile.getUuid();
		}

		@Override
		public String getName() {
			return profile.getName();
		}

		@Override
		public String getAccessToken() {
			return auth.getAccessToken();
		}

		@Override
		public String getSessionToken() {
			return String.format("token:%s:%s", getAccessToken(), getUuid());
		}

		@Override
		public UserType getUserType() {
			return UserType.MICROSOFT;
		}

		@Override
		public boolean isOnline() {
			return true;
		}

		@Override
		public SavedSession toSavedSession() {
			SavedSession savedSession = new SavedSession();

			savedSession.setType(getUserType());
			savedSession.setUsername(getName());
			savedSession.setUuid(getUuid());
			savedSession.setAccessToken(getAccessToken());
			savedSession.setRefreshToken(getRefreshToken());
			savedSession.setAvatarImage(getAvatarImage());

			return savedSession;
		}
	}

	@Data
	@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
	@JsonIgnoreProperties(ignoreUnknown = true)
	private static class TokenError {
		private String error;
		private String errorDescription;
	}

	@FunctionalInterface
	public interface Receiver {
		void tell();
	}
}
