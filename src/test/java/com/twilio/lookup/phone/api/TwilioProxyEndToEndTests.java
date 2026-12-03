package com.twilio.lookup.phone.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.twilio.lookup.AbstractMongoIntegrationTest;
import com.twilio.lookup.phone.domain.PhoneLookup;
import com.twilio.lookup.phone.persistence.PhoneLookupRepository;
import com.twilio.lookup.phone.provider.PhoneLookupProvider;
import com.twilio.lookup.phone.provider.ResilientPhoneLookupProvider;
import com.twilio.lookup.phone.provider.twilio.TwilioProxyPhoneLookupProvider;
import com.twilio.lookup.shared.provider.ProviderQualifiers;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Runs the whole app with the {@code twilio} profile against a local fake of the proxy, so the profile wiring,
 * the request the proxy would receive, retry behaviour and the stored result are checked together. Nothing leaves
 * this machine.
 */
@AutoConfigureMockMvc
@ActiveProfiles("twilio")
class TwilioProxyEndToEndTests extends AbstractMongoIntegrationTest {

	private static final String URL = "/api/v1/lookups/phone";
	private static final String NUMBER_JSON = "\"phoneNumber\":\"+14159929960\"";

	private static final HttpServer PROXY = startProxy();
	private static final AtomicInteger HITS = new AtomicInteger();
	private static final AtomicReference<String> LAST_REF_NUM = new AtomicReference<>();
	private static final AtomicReference<String> LAST_BODY = new AtomicReference<>();
	/** Status and body to answer with; null means "answer like a healthy proxy, from the requested fields". */
	private static final AtomicReference<String[]> FORCED = new AtomicReference<>();

	@DynamicPropertySource
	static void proxyProperties(DynamicPropertyRegistry registry) {
		registry.add("provider.twilio-proxy.base-url", () -> "http://127.0.0.1:" + PROXY.getAddress().getPort());
		registry.add("provider.twilio-proxy.ref-num", () -> "test-tenant");
	}

	@Autowired MockMvc mvc;
	@Autowired PhoneLookupRepository repository;
	@Autowired PhoneLookupProvider provider;
	@Autowired @Qualifier(ProviderQualifiers.DELEGATE) PhoneLookupProvider delegate;

	@BeforeEach
	void reset() {
		repository.deleteAll();
		HITS.set(0);
		LAST_REF_NUM.set(null);
		LAST_BODY.set(null);
		FORCED.set(null);
	}

	@AfterAll
	static void stopProxy() {
		PROXY.stop(0);
	}

	private ResultActions postJson(String json) throws Exception {
		return mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(json));
	}

	@Test
	void theProxyProviderIsTheOnlyPhoneDelegate() {
		assertThat(provider).isInstanceOf(ResilientPhoneLookupProvider.class);
		assertThat(delegate).isInstanceOf(TwilioProxyPhoneLookupProvider.class);
	}

	@Test
	void aBasicLookupSendsTheRefNumAndNoFields() throws Exception {
		postJson("{" + NUMBER_JSON + "}").andExpect(status().isOk())
				.andExpect(jsonPath("$.source").value("PROVIDER"))
				.andExpect(jsonPath("$.status").value("VALID"))
				.andExpect(jsonPath("$.mobile").value(false))
				.andExpect(jsonPath("$.packages").isEmpty());

		assertThat(LAST_REF_NUM.get()).isEqualTo("test-tenant");
		assertThat(LAST_BODY.get()).contains("+14159929960").doesNotContain("fields").contains("\"useCache\":false");
	}

	@Test
	void packagesAreRequestedOnlyWhenMissingAndAccumulate() throws Exception {
		postJson("{" + NUMBER_JSON + ",\"fields\":[\"line_type_intelligence\"]}").andExpect(status().isOk())
				.andExpect(jsonPath("$.source").value("PROVIDER"))
				.andExpect(jsonPath("$.mobile").value(true))
				.andExpect(jsonPath("$.lineType").value("mobile"))
				.andExpect(jsonPath("$.packages[0]").value("line_type_intelligence"));
		assertThat(LAST_BODY.get()).contains("\"fields\":\"line_type_intelligence\"");
		assertThat(HITS).hasValue(1);

		// Already held: served from the database, no proxy call.
		postJson("{" + NUMBER_JSON + ",\"fields\":[\"line_type_intelligence\"]}").andExpect(status().isOk())
				.andExpect(jsonPath("$.source").value("DATABASE"));
		assertThat(HITS).hasValue(1);

		// Only the missing package is requested from the proxy; previously stored packages are merged and preserved.
		postJson("{" + NUMBER_JSON + ",\"fields\":[\"sms_pumping_risk\"]}").andExpect(status().isOk())
				.andExpect(jsonPath("$.source").value("PROVIDER"))
				.andExpect(jsonPath("$.mobile").value(true))
				.andExpect(jsonPath("$.lineType").value("mobile"))
				.andExpect(jsonPath("$.smsPumpingRisk.carrierRiskCategory").value("low"))
				.andExpect(jsonPath("$.packages.length()").value(2));
		assertThat(LAST_BODY.get())
				.contains("\"fields\":\"sms_pumping_risk\"")
				.doesNotContain("line_type_intelligence");
		assertThat(HITS).hasValue(2);

		postJson("{" + NUMBER_JSON + ",\"fields\":[\"sms_pumping_risk\",\"line_type_intelligence\"]}")
				.andExpect(status().isOk()).andExpect(jsonPath("$.source").value("DATABASE"));
		assertThat(HITS).hasValue(2);
	}

	@Test
	void mixedPackageFreshnessFetchesOnlyStalePackage() throws Exception {
		// Seed a stored record with both packages, then backdate only sms_pumping_risk past the 30-day TTL.
		postJson("{" + NUMBER_JSON + ",\"fields\":[\"line_type_intelligence\",\"sms_pumping_risk\"]}")
				.andExpect(status().isOk());
		assertThat(HITS).hasValue(1);

		PhoneLookup saved = repository.findById("+14159929960").orElseThrow();
		Instant originalLtiTime = saved.getPackageCheckedAt().get("line_type_intelligence");
		Instant staleSmsTime = Instant.now().minus(31, ChronoUnit.DAYS);
		saved.getPackageCheckedAt().put("sms_pumping_risk", staleSmsTime);
		repository.save(saved);

		postJson("{" + NUMBER_JSON + ",\"fields\":[\"line_type_intelligence\",\"sms_pumping_risk\"]}")
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.source").value("PROVIDER"))
				.andExpect(jsonPath("$.mobile").value(true))
				.andExpect(jsonPath("$.lineType").value("mobile"))
				.andExpect(jsonPath("$.smsPumpingRisk.carrierRiskCategory").value("low"))
				.andExpect(jsonPath("$.packages.length()").value(2));

		assertThat(HITS).hasValue(2);
		assertThat(LAST_BODY.get())
				.contains("\"fields\":\"sms_pumping_risk\"")
				.doesNotContain("line_type_intelligence");

		PhoneLookup updated = repository.findById("+14159929960").orElseThrow();
		assertThat(updated.getPackageCheckedAt().get("line_type_intelligence")).isEqualTo(originalLtiTime);
		assertThat(updated.getPackageCheckedAt().get("sms_pumping_risk")).isAfter(staleSmsTime);
	}

	@Test
	void rateLimitingIs503AndIsNotRetried() throws Exception {
		FORCED.set(new String[] {"503", "{\"code\":\"RATE_LIMITED\",\"message\":\"slow down\"}"});

		postJson("{" + NUMBER_JSON + "}").andExpect(status().isServiceUnavailable());

		assertThat(HITS).hasValue(1);
		assertThat(repository.count()).isZero();
	}

	@Test
	void providerErrorIs502AndIsNotRetried() throws Exception {
		FORCED.set(new String[] {"502", "{\"code\":\"PROVIDER_ERROR\",\"message\":\"Twilio said no\"}"});

		postJson("{" + NUMBER_JSON + "}").andExpect(status().isBadGateway());

		assertThat(HITS).hasValue(1);
		assertThat(repository.count()).isZero();
	}

	@Test
	void serverErrorsAreRetriedThenGive503() throws Exception {
		FORCED.set(new String[] {"500", "{\"code\":\"INTERNAL\",\"message\":\"boom\"}"});

		postJson("{" + NUMBER_JSON + "}").andExpect(status().isServiceUnavailable());

		assertThat(HITS).hasValue(3);
		assertThat(repository.count()).isZero();
	}

	@Test
	void aResponseWithoutValidIsStoredWithANullVerdict() throws Exception {
		FORCED.set(new String[] {"200", "{\"phone_number\":\"+14159929960\"}"});

		postJson("{" + NUMBER_JSON + "}").andExpect(status().isOk())
				.andExpect(jsonPath("$.source").value("PROVIDER"))
				.andExpect(jsonPath("$.status").doesNotExist());

		assertThat(repository.findById("+14159929960").orElseThrow().isValid()).isNull();
		assertThat(HITS).hasValue(1);
	}

	private static HttpServer startProxy() {
		try {
			HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			server.createContext("/api/lookup/phone", TwilioProxyEndToEndTests::handle);
			server.start();
			return server;
		}
		catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
	}

	private static void handle(HttpExchange exchange) throws IOException {
		String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
		HITS.incrementAndGet();
		LAST_REF_NUM.set(exchange.getRequestHeaders().getFirst("x-ph-refNum"));
		LAST_BODY.set(body);
		String[] forced = FORCED.get();
		if (forced != null) {
			write(exchange, Integer.parseInt(forced[0]), forced[1]);
			return;
		}
		StringBuilder json = new StringBuilder("{\"phone_number\":\"+14159929960\",\"national_format\":\"(415) 992-9960\","
				+ "\"country_code\":\"US\",\"calling_country_code\":\"1\",\"valid\":true,\"validation_errors\":[]");
		if (body.contains("line_type_intelligence")) {
			json.append(",\"line_type_intelligence\":{\"type\":\"mobile\",\"carrier_name\":\"Verizon\",\"error_code\":null}");
		}
		if (body.contains("sms_pumping_risk")) {
			json.append(",\"sms_pumping_risk\":{\"carrier_risk_category\":\"low\",\"sms_pumping_risk_score\":7,"
					+ "\"error_code\":null}");
		}
		json.append(",\"checked_at\":\"2026-12-01T12:00:00Z\",\"cached\":false}");
		write(exchange, 200, json.toString());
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
