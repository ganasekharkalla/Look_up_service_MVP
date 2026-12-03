package com.twilio.lookup.phone.provider.veriphone;

import com.twilio.lookup.phone.provider.PhoneLookupProvider;
import com.twilio.lookup.phone.provider.ProviderPhoneResponse;
import com.twilio.lookup.shared.provider.PermanentProviderException;
import com.twilio.lookup.shared.provider.ProviderQualifiers;
import com.twilio.lookup.shared.provider.TransientProviderException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Profile;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Real phone provider backed by Veriphone. Active only with the {@code veriphone} profile. It makes one HTTP call per
 * attempt; timeouts and retries are added by {@code ResilientPhoneLookupProvider}.
 */
@Component
@Profile("veriphone")
@Qualifier(ProviderQualifiers.DELEGATE)
public class VeriphonePhoneLookupProvider implements PhoneLookupProvider {

	private static final ParameterizedTypeReference<Map<String, Object>> MAP_TYPE =
			new ParameterizedTypeReference<>() {};

	private final RestClient restClient;
	private final String apiKey;
	private final VeriphonePhoneMapper mapper;

	public VeriphonePhoneLookupProvider(VeriphoneProperties properties, VeriphonePhoneMapper mapper) {
		SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
		requestFactory.setConnectTimeout(Duration.ofMillis(properties.connectTimeoutMs()));
		requestFactory.setReadTimeout(Duration.ofMillis(properties.readTimeoutMs()));
		this.restClient = RestClient.builder()
				.baseUrl(properties.baseUrl())
				.requestFactory(requestFactory)
				.build();
		this.apiKey = properties.apiKey() == null ? "" : properties.apiKey().trim();
		this.mapper = mapper;
	}

	@Override
	public String name() {
		return "veriphone";
	}

	/** Veriphone has no paid data packages, so the requested {@code fields} are ignored. */
	@Override
	public ProviderPhoneResponse lookup(String normalizedNumber, List<String> fields) {
		Map<String, Object> payload;
		try {
			payload = restClient.get()
					.uri(uri -> uri.path("/v2/verify").queryParam("phone", "{phone}").build(normalizedNumber))
					.headers(headers -> {
						if (StringUtils.hasText(apiKey)) {
							headers.setBearerAuth(apiKey);
						}
					})
					.retrieve()
					.body(MAP_TYPE);
		}
		catch (ResourceAccessException ex) {
			// Connect failures, read timeouts and other I/O errors: the request may succeed on retry.
			throw new TransientProviderException("Veriphone unreachable or timed out: " + ex.getMessage(), ex);
		}
		catch (RestClientResponseException ex) {
			int code = ex.getStatusCode().value();
			String message = "Veriphone returned HTTP " + code + ": " + snippet(ex.getResponseBodyAsString());
			if (code == 429 || code >= 500) {
				throw new TransientProviderException(message, ex);
			}
			throw new PermanentProviderException(message, ex);
		}
		catch (RestClientException ex) {
			throw new PermanentProviderException("Veriphone response could not be read: " + ex.getMessage(), ex);
		}

		if (payload == null || payload.isEmpty()) {
			throw new PermanentProviderException("Empty response from Veriphone");
		}
		Object status = payload.get("status");
		if (status != null && !"success".equalsIgnoreCase(String.valueOf(status))) {
			throw new PermanentProviderException("Veriphone returned status " + status + ": " + payload.get("message"));
		}
		return mapper.toProviderResponse(payload);
	}

	/** First 300 characters of an error body, with whitespace collapsed, for the exception message. */
	private static String snippet(String body) {
		if (body == null) {
			return "";
		}
		String flat = body.replaceAll("\\s+", " ").trim();
		return flat.length() > 300 ? flat.substring(0, 300) : flat;
	}
}
