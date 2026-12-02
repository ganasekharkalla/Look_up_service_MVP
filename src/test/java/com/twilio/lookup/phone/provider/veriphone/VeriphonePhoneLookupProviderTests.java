package com.twilio.lookup.phone.provider.veriphone;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import com.twilio.lookup.phone.provider.ProviderPhoneResponse;
import com.twilio.lookup.shared.provider.PermanentProviderException;
import com.twilio.lookup.shared.provider.TransientProviderException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Runs the provider against a local HTTP server, so the real RestClient, status handling and timeouts are exercised. */
class VeriphonePhoneLookupProviderTests {

	private static final String SUCCESS_JSON = """
			{
			  "status": "success",
			  "phone": "+919876543210",
			  "phone_valid": true,
			  "phone_type": "mobile",
			  "country_code": "IN",
			  "country_prefix": "91",
			  "local_number": "098765 43210",
			  "e164": "+919876543210",
			  "carrier": "Airtel"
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
	void sendsTheKeyEncodesThePlusAndMapsTheAnswer() throws Exception {
		AtomicReference<String> rawQuery = new AtomicReference<>();
		AtomicReference<String> authorization = new AtomicReference<>();
		start(exchange -> {
			rawQuery.set(exchange.getRequestURI().getRawQuery());
			authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
			write(exchange, 200, SUCCESS_JSON);
		});

		ProviderPhoneResponse response = provider(baseUrl(), "test-key").lookup("+919876543210");

		assertThat(rawQuery.get()).contains("phone=%2B919876543210");
		assertThat(authorization.get()).isEqualTo("Bearer test-key");
		assertThat(response.phoneNumber()).isEqualTo("+919876543210");
		assertThat(response.lineTypeIntelligence().type()).isEqualTo("mobile");
		assertThat(response.lineTypeIntelligence().carrierName()).isEqualTo("Airtel");
	}

	@Test
	void sendsNoAuthorizationHeaderWithoutAKey() throws Exception {
		AtomicReference<String> authorization = new AtomicReference<>("unset");
		start(exchange -> {
			authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
			write(exchange, 200, SUCCESS_JSON);
		});

		provider(baseUrl(), "").lookup("+919876543210");

		assertThat(authorization.get()).isNull();
	}

	@Test
	void serverErrorIsTransient() throws Exception {
		AtomicInteger hits = new AtomicInteger();
		start(exchange -> {
			hits.incrementAndGet();
			write(exchange, 500, "{\"status\":\"error\"}");
		});

		assertThatThrownBy(() -> provider(baseUrl(), "k").lookup("+919876543210"))
				.isInstanceOf(TransientProviderException.class);
		assertThat(hits).hasValue(1);
	}

	@Test
	void rateLimitIsTransient() throws Exception {
		start(exchange -> write(exchange, 429, "{\"status\":\"error\",\"message\":\"slow down\"}"));

		assertThatThrownBy(() -> provider(baseUrl(), "k").lookup("+919876543210"))
				.isInstanceOf(TransientProviderException.class)
				.hasMessageContaining("429");
	}

	@Test
	void clientErrorIsPermanent() throws Exception {
		start(exchange -> write(exchange, 400, "{\"status\":\"error\",\"message\":\"bad request\"}"));

		assertThatThrownBy(() -> provider(baseUrl(), "k").lookup("+919876543210"))
				.isInstanceOf(PermanentProviderException.class)
				.hasMessageContaining("400");
	}

	@Test
	void providerStatusErrorInA200IsPermanent() throws Exception {
		start(exchange -> write(exchange, 200, "{\"status\":\"error\",\"message\":\"invalid number\"}"));

		assertThatThrownBy(() -> provider(baseUrl(), "k").lookup("+919876543210"))
				.isInstanceOf(PermanentProviderException.class)
				.hasMessageContaining("invalid number");
	}

	@Test
	void unreachableServerIsTransient() throws Exception {
		start(exchange -> write(exchange, 200, SUCCESS_JSON));
		String url = baseUrl();
		server.stop(0);
		server = null;

		assertThatThrownBy(() -> provider(url, "k").lookup("+919876543210"))
				.isInstanceOf(TransientProviderException.class);
	}

	private static VeriphonePhoneLookupProvider provider(String baseUrl, String apiKey) {
		return new VeriphonePhoneLookupProvider(
				new VeriphoneProperties(baseUrl, apiKey, 3000, 5000),
				new VeriphonePhoneMapper());
	}

	private String baseUrl() {
		return "http://127.0.0.1:" + server.getAddress().getPort();
	}

	private void start(HttpHandler handler) throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/v2/verify", handler);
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
