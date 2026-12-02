package com.twilio.lookup.provider.phone.twilio;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import com.twilio.lookup.config.TwilioProxyProperties;
import com.twilio.lookup.exception.PermanentProviderException;
import com.twilio.lookup.exception.RateLimitedProviderException;
import com.twilio.lookup.exception.TransientProviderException;
import com.twilio.lookup.provider.phone.ProviderPhoneResponse;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Runs the provider against a local HTTP server, so the real RestClient, JSON mapping and status handling are used. */
class TwilioProxyPhoneLookupProviderTests {

	private static final String NUMBER = "+14155552671";

	private static final String SUCCESS_JSON = """
			{
			  "phone_number": "+14155552671",
			  "national_format": "(415) 555-2671",
			  "country_code": "US",
			  "calling_country_code": "1",
			  "valid": true,
			  "validation_errors": [],
			  "line_type_intelligence": {"type": "mobile", "carrier_name": "Verizon", "error_code": null},
			  "sms_pumping_risk": {"carrier_risk_category": "low", "sms_pumping_risk_score": 7,
			                       "number_blocked_date": "2026-11-01T08:30:00Z", "error_code": null},
			  "checked_at": "2026-12-01T12:00:00Z",
			  "fields": ["line_type_intelligence", "sms_pumping_risk"],
			  "cached": false
			}
			""";

	private HttpServer server;

	@AfterEach
	void stopServer() {
		if (server != null) {
			server.stop(0);
		}
	}

	@Test
	void sendsTheRefNumAndBodyAndMapsTheAnswer() throws Exception {
		AtomicReference<String> method = new AtomicReference<>();
		AtomicReference<String> refNum = new AtomicReference<>();
		AtomicReference<String> contentType = new AtomicReference<>();
		AtomicReference<String> body = new AtomicReference<>();
		start(exchange -> {
			method.set(exchange.getRequestMethod());
			refNum.set(exchange.getRequestHeaders().getFirst("x-ph-refNum"));
			contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
			body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			write(exchange, 200, SUCCESS_JSON);
		});

		ProviderPhoneResponse response = provider(baseUrl(), "tenant-1", false)
				.lookup(NUMBER, List.of("sms_pumping_risk", "line_type_intelligence"));

		assertThat(method.get()).isEqualTo("POST");
		assertThat(refNum.get()).isEqualTo("tenant-1");
		assertThat(contentType.get()).startsWith("application/json");
		assertThat(body.get())
				.contains("\"phoneNumber\":\"+14155552671\"")
				.contains("\"fields\":\"line_type_intelligence,sms_pumping_risk\"")
				.contains("\"useCache\":false");
		assertThat(response.phoneNumber()).isEqualTo(NUMBER);
		assertThat(response.nationalFormat()).isEqualTo("(415) 555-2671");
		assertThat(response.callingCountryCode()).isEqualTo("1");
		assertThat(response.valid()).isTrue();
		assertThat(response.lineTypeIntelligence().type()).isEqualTo("mobile");
		assertThat(response.lineTypeIntelligence().carrierName()).isEqualTo("Verizon");
		assertThat(response.smsPumpingRisk().smsPumpingRiskScore()).isEqualTo(7);
		assertThat(response.smsPumpingRisk().numberBlockedDate()).hasToString("2026-11-01T08:30:00Z");
	}

	@Test
	void aBasicLookupSendsNoFieldsAndHonoursTheUseCacheSetting() throws Exception {
		AtomicReference<String> body = new AtomicReference<>();
		start(exchange -> {
			body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			write(exchange, 200, SUCCESS_JSON);
		});

		provider(baseUrl(), "tenant-1", true).lookup(NUMBER);

		assertThat(body.get()).doesNotContain("fields").contains("\"useCache\":true");
	}

	@Test
	void aBasicAnswerHasNoPackagesAndKeepsAnInvalidVerdict() throws Exception {
		start(exchange -> write(exchange, 200,
				"{\"phone_number\":\"+14155552671\",\"valid\":false,\"validation_errors\":[\"TOO_SHORT\"]}"));

		ProviderPhoneResponse response = provider(baseUrl(), "t", false).lookup(NUMBER);

		assertThat(response.valid()).isFalse();
		assertThat(response.validationErrors()).containsExactly("TOO_SHORT");
		assertThat(response.lineTypeIntelligence()).isNull();
		assertThat(response.smsPumpingRisk()).isNull();
	}

	@Test
	void anAnswerWithoutValidHasANullVerdictNeverFalse() throws Exception {
		start(exchange -> write(exchange, 200, "{\"phone_number\":\"+14155552671\"}"));

		ProviderPhoneResponse response = provider(baseUrl(), "t", false).lookup(NUMBER);

		assertThat(response.valid()).isNull();
	}

	@Test
	void aBodyThatIsNotJsonIsPermanent() throws Exception {
		start(exchange -> write(exchange, 200, "<html>maintenance</html>"));

		assertThatThrownBy(() -> provider(baseUrl(), "t", false).lookup(NUMBER))
				.isInstanceOf(PermanentProviderException.class);
	}

	@Test
	void badRequestIsPermanent() throws Exception {
		start(exchange -> write(exchange, 400, "{\"code\":\"FIELD_NOT_ALLOWED\",\"message\":\"nope\"}"));

		assertThatThrownBy(() -> provider(baseUrl(), "t", false).lookup(NUMBER, List.of("sms_pumping_risk")))
				.isInstanceOf(PermanentProviderException.class)
				.hasMessageContaining("400")
				.hasMessageContaining("FIELD_NOT_ALLOWED");
	}

	@Test
	void providerErrorIsPermanent() throws Exception {
		start(exchange -> write(exchange, 502, "{\"code\":\"PROVIDER_ERROR\",\"message\":\"Twilio said no\"}"));

		assertThatThrownBy(() -> provider(baseUrl(), "t", false).lookup(NUMBER))
				.isInstanceOf(PermanentProviderException.class)
				.hasMessageContaining("PROVIDER_ERROR");
	}

	@Test
	void aGatewayErrorThatIsNotProviderErrorIsTransient() throws Exception {
		start(exchange -> write(exchange, 502, "<html>Bad Gateway</html>"));

		assertThatThrownBy(() -> provider(baseUrl(), "t", false).lookup(NUMBER))
				.isInstanceOf(TransientProviderException.class)
				.isNotInstanceOf(RateLimitedProviderException.class);
	}

	@Test
	void rateLimitedIsTransientButMarkedSoItIsNotRetried() throws Exception {
		start(exchange -> write(exchange, 503, "{\"code\":\"RATE_LIMITED\",\"message\":\"slow down\"}"));

		assertThatThrownBy(() -> provider(baseUrl(), "t", false).lookup(NUMBER))
				.isInstanceOf(RateLimitedProviderException.class)
				.isInstanceOf(TransientProviderException.class)
				.hasMessageContaining("RATE_LIMITED");
	}

	@Test
	void http429IsRateLimitedToo() throws Exception {
		start(exchange -> write(exchange, 429, "{}"));

		assertThatThrownBy(() -> provider(baseUrl(), "t", false).lookup(NUMBER))
				.isInstanceOf(RateLimitedProviderException.class);
	}

	@Test
	void proxyTimeoutAndOtherServerErrorsAreRetryable() throws Exception {
		AtomicInteger status = new AtomicInteger(504);
		start(exchange -> write(exchange, status.get(), "{\"code\":\"TIMEOUT\",\"message\":\"Twilio too slow\"}"));
		TwilioProxyPhoneLookupProvider provider = provider(baseUrl(), "t", false);

		assertThatThrownBy(() -> provider.lookup(NUMBER))
				.isInstanceOf(TransientProviderException.class)
				.isNotInstanceOf(RateLimitedProviderException.class)
				.hasMessageContaining("TIMEOUT");

		status.set(500);
		assertThatThrownBy(() -> provider.lookup(NUMBER))
				.isInstanceOf(TransientProviderException.class)
				.isNotInstanceOf(RateLimitedProviderException.class);
	}

	@Test
	void unreachableServerIsTransient() throws Exception {
		start(exchange -> write(exchange, 200, SUCCESS_JSON));
		String url = baseUrl();
		server.stop(0);
		server = null;

		assertThatThrownBy(() -> provider(url, "t", false).lookup(NUMBER))
				.isInstanceOf(TransientProviderException.class);
	}

	@Test
	void aSlowServerTimesOutAsTransient() throws Exception {
		start(exchange -> {
			try {
				Thread.sleep(1500);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
			write(exchange, 200, SUCCESS_JSON);
		});
		TwilioProxyPhoneLookupProvider provider = new TwilioProxyPhoneLookupProvider(
				new TwilioProxyProperties(baseUrl(), "t", false, 1000, 200));

		assertThatThrownBy(() -> provider.lookup(NUMBER)).isInstanceOf(TransientProviderException.class);
	}

	@Test
	void startupFailsClearlyWithoutABaseUrlOrRefNum() {
		assertThatThrownBy(() -> provider("", "t", false))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("base-url");
		assertThatThrownBy(() -> provider("http://127.0.0.1:1", " ", false))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("ref-num");
	}

	@Test
	void errorCodeIsReadFromTheJsonBody() {
		assertThat(TwilioProxyPhoneLookupProvider.errorCode("{\"code\": \"RATE_LIMITED\", \"message\": \"x\"}"))
				.isEqualTo("RATE_LIMITED");
		assertThat(TwilioProxyPhoneLookupProvider.errorCode("<html>nope</html>")).isNull();
		assertThat(TwilioProxyPhoneLookupProvider.errorCode(null)).isNull();
	}

	private static TwilioProxyPhoneLookupProvider provider(String baseUrl, String refNum, boolean useCache) {
		return new TwilioProxyPhoneLookupProvider(new TwilioProxyProperties(baseUrl, refNum, useCache, 3000, 5000));
	}

	private String baseUrl() {
		return "http://127.0.0.1:" + server.getAddress().getPort();
	}

	private void start(HttpHandler handler) throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/api/lookup/phone", handler);
		server.start();
	}

	private static void write(HttpExchange exchange, int status, String body) throws IOException {
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", "application/json");
		exchange.sendResponseHeaders(status, bytes.length);
		try (OutputStream output = exchange.getResponseBody()) {
			output.write(bytes);
		}
	}
}
