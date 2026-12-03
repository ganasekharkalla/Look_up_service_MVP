package com.twilio.lookup.phone.provider.twilio;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.twilio.lookup.phone.provider.PhoneLookupProvider;
import com.twilio.lookup.phone.provider.ProviderPhoneResponse;
import com.twilio.lookup.shared.provider.PermanentProviderException;
import com.twilio.lookup.shared.provider.ProviderQualifiers;
import com.twilio.lookup.shared.provider.RateLimitedProviderException;
import com.twilio.lookup.shared.provider.TransientProviderException;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Phone provider backed by the CRM Messaging lookup proxy ({@code POST /api/lookup/phone}), which calls Twilio Lookup on
 * our behalf. Active only with the {@code twilio} profile. It makes one HTTP call per attempt; timeouts and
 * retries are added by {@code ResilientPhoneLookupProvider}.
 *
 * <p>Failures map as follows. Retryable: I/O errors and timeouts, 5xx (including 504 {@code TIMEOUT}), and a 502 that is
 * not {@code PROVIDER_ERROR}. Rate limiting (503 {@code RATE_LIMITED}, 429) is a {@link RateLimitedProviderException},
 * which is not retried. Permanent: every 4xx, a 502 {@code PROVIDER_ERROR}, and an unreadable or empty body. A body
 * without {@code valid} is fine: {@code valid} is then null.
 */
@Component
@Profile("twilio")
@Qualifier(ProviderQualifiers.DELEGATE)
public class TwilioProxyPhoneLookupProvider implements PhoneLookupProvider {

	private static final String LOOKUP_PATH = "/api/lookup/phone";
	private static final String REF_NUM_HEADER = "x-ph-refNum";
	private static final Pattern ERROR_CODE = Pattern.compile("\"code\"\\s*:\\s*\"([A-Za-z_]+)\"");

	private final RestClient restClient;
	private final String refNum;
	private final boolean useCache;

	public TwilioProxyPhoneLookupProvider(TwilioProxyProperties properties) {
		if (!StringUtils.hasText(properties.baseUrl())) {
			throw new IllegalStateException("provider.twilio-proxy.base-url (env TWILIO_PROXY_BASE_URL) must be set "
					+ "when the twilio profile is active");
		}
		if (!StringUtils.hasText(properties.refNum())) {
			throw new IllegalStateException("provider.twilio-proxy.ref-num (env TWILIO_PROXY_REF_NUM) must be set "
					+ "when the twilio profile is active");
		}
		SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
		requestFactory.setConnectTimeout(Duration.ofMillis(properties.connectTimeoutMs()));
		requestFactory.setReadTimeout(Duration.ofMillis(properties.readTimeoutMs()));
		this.restClient = RestClient.builder()
				.baseUrl(properties.baseUrl().trim())
				.requestFactory(requestFactory)
				.build();
		this.refNum = properties.refNum().trim();
		this.useCache = properties.useCache();
	}

	@Override
	public String name() {
		return "twilio-proxy";
	}

	@Override
	public ProviderPhoneResponse lookup(String normalizedNumber, List<String> fields) {
		String fieldsParam = (fields == null || fields.isEmpty()) ? null : String.join(",", new TreeSet<>(fields));
		ProxyRequest body = new ProxyRequest(normalizedNumber, fieldsParam, useCache);

		ProviderPhoneResponse response;
		try {
			response = restClient.post()
					.uri(LOOKUP_PATH)
					.contentType(MediaType.APPLICATION_JSON)
					.header(REF_NUM_HEADER, refNum)
					.body(body)
					.retrieve()
					.body(ProviderPhoneResponse.class);
		}
		catch (ResourceAccessException ex) {
			// Connect failures, read timeouts and other I/O errors: the request may succeed on retry.
			throw new TransientProviderException("Twilio proxy unreachable or timed out: " + ex.getMessage(), ex);
		}
		catch (RestClientResponseException ex) {
			throw failure(ex);
		}
		catch (RestClientException ex) {
			// A timeout or dropped connection while the body is being read arrives wrapped in this type too.
			if (causedByIo(ex)) {
				throw new TransientProviderException("Twilio proxy connection failed while reading the response: "
						+ ex.getMessage(), ex);
			}
			// Otherwise a body that is not JSON, or JSON of the wrong shape.
			throw new PermanentProviderException("Twilio proxy response could not be read: " + ex.getMessage(), ex);
		}

		if (response == null) {
			throw new PermanentProviderException("Empty response from the Twilio proxy");
		}
		return response;
	}

	private static boolean causedByIo(Throwable throwable) {
		for (Throwable cause = throwable.getCause(); cause != null; cause = cause.getCause()) {
			if (cause instanceof IOException) {
				return true;
			}
		}
		return false;
	}

	private static RuntimeException failure(RestClientResponseException ex) {
		int status = ex.getStatusCode().value();
		String responseBody = ex.getResponseBodyAsString();
		String code = errorCode(responseBody);
		String message = "Twilio proxy returned HTTP " + status + (code != null ? " " + code : "") + ": "
				+ snippet(responseBody);
		if (status == 429 || (status == 503 && "RATE_LIMITED".equals(code))) {
			return new RateLimitedProviderException(message, ex);
		}
		if (status == 502 && "PROVIDER_ERROR".equals(code)) {
			return new PermanentProviderException(message, ex);
		}
		if (status >= 500) {
			return new TransientProviderException(message, ex);
		}
		return new PermanentProviderException(message, ex);
	}

	/** The {@code code} of the proxy's {@code {"code": "...", "message": "..."}} error body, or null. */
	static String errorCode(String body) {
		if (body == null) {
			return null;
		}
		Matcher matcher = ERROR_CODE.matcher(body);
		return matcher.find() ? matcher.group(1) : null;
	}

	/** First 300 characters of an error body, with whitespace collapsed, for the exception message. */
	private static String snippet(String body) {
		if (body == null) {
			return "";
		}
		String flat = body.replaceAll("\\s+", " ").trim();
		return flat.length() > 300 ? flat.substring(0, 300) : flat;
	}

	@JsonInclude(JsonInclude.Include.NON_EMPTY)
	private record ProxyRequest(String phoneNumber, String fields, Boolean useCache) {
	}
}
