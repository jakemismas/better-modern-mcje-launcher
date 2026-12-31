package com.skcraft.launcher.auth.microsoft;

import com.google.common.collect.ImmutableMap;
import com.skcraft.launcher.auth.AuthenticationException;
import com.skcraft.launcher.auth.LoginUnavailableException;
import com.skcraft.launcher.auth.microsoft.model.*;
import com.skcraft.launcher.util.HttpRequest;
import com.skcraft.launcher.util.SharedLocale;

import java.io.IOException;
import java.net.URL;
import java.util.Map;

import static com.skcraft.launcher.util.HttpRequest.url;

public class XboxTokenAuthorizer {
	private static final URL XBL_AUTHENTICATE_URL = url("https://user.auth.xboxlive.com/user/authenticate");
	private static final URL XSTS_AUTHENTICATE_URL = url("https://xsts.auth.xboxlive.com/xsts/authorize");

	// Meanings from https://github.com/PrismarineJS/prismarine-auth/blob/master/src/common/Constants.js
	private static final Map<Long, String> ERROR_KEYS = ImmutableMap.<Long, String>builder()
			.put(2148916222L, "login.xbox.ageCheck")
			.put(2148916227L, "login.xbox.banned")
			.put(2148916229L, "login.xbox.noOnlinePlay")
			.put(2148916233L, "login.xbox.noXboxAccount")
			.put(2148916234L, "login.xbox.terms")
			.put(2148916235L, "login.xbox.region")
			.put(2148916236L, "login.xbox.proofOfAge")
			.put(2148916237L, "login.xbox.playTime")
			.put(2148916238L, "login.xbox.isChild")
			.build();

	public static XboxAuthorization authorizeWithXbox(String accessToken)
			throws IOException, InterruptedException, AuthenticationException {
		XboxAuthRequest<XblAuthProperties> xblPayload =
				new XboxAuthRequest<>(new XblAuthProperties("d=" + accessToken));

		XboxAuthResponse xblResponse = HttpRequest.post(XBL_AUTHENTICATE_URL)
				.bodyJson(xblPayload)
				.header("Accept", "application/json")
				.execute()
				.expectResponseCodeOr(200, (req) -> {
					LoginUnavailableException.checkOutage(req);

					return new AuthenticationException("Xbox Live answered " + req.getResponseCode(),
							SharedLocale.tr("login.xbox.generic"));
				})
				.returnContent()
				.asJson(XboxAuthResponse.class);

		XboxAuthRequest<XstsAuthProperties> xstsPayload =
				new XboxAuthRequest<>(new XstsAuthProperties(xblResponse.getToken()));
		xstsPayload.setRelyingParty("rp://api.minecraftservices.com/");

		XboxAuthResponse xstsResponse = HttpRequest.post(XSTS_AUTHENTICATE_URL)
				.bodyJson(xstsPayload)
				.header("Accept", "application/json")
				.execute()
				.expectResponseCodeOr(200, (req) -> {
					LoginUnavailableException.checkOutage(req);
					XstsError xstsError;
					try {
						xstsError = req.returnContent().asJson(XstsError.class);
					} catch (IOException | IllegalArgumentException e) {
						// Refused without a reason
						xstsError = new XstsError();
					}

					return new AuthenticationException("Xbox Live answered " + req.getResponseCode() + ", XErr "
							+ xstsError.getXErr() + ", " + xstsError.getMessage(), getErrorMessage(xstsError.getXErr()));
				})
				.returnContent()
				.asJson(XboxAuthResponse.class);

		return new XboxAuthorization(xstsResponse.getToken(), xstsResponse.getUhs());
	}

	private static String getErrorMessage(long xboxErrorCode) {
		String key = ERROR_KEYS.get(xboxErrorCode);
		if (key != null) {
			return SharedLocale.tr(key);
		}
		if (xboxErrorCode == 0) {
			return SharedLocale.tr("login.xbox.generic");
		}

		// As text, because a number would get commas
		return SharedLocale.tr("login.xbox.unknown", String.valueOf(xboxErrorCode));
	}
}
