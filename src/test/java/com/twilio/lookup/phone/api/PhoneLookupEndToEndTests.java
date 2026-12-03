package com.twilio.lookup.phone.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.twilio.lookup.AbstractMongoIntegrationTest;
import com.twilio.lookup.phone.persistence.PhoneLookupRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@AutoConfigureMockMvc
class PhoneLookupEndToEndTests extends AbstractMongoIntegrationTest {

	private static final String URL = "/api/v1/lookups/phone";

	@Autowired MockMvc mvc;
	@Autowired PhoneLookupRepository repository;

	@BeforeEach
	void clean() {
		repository.deleteAll();
	}

	private org.springframework.test.web.servlet.ResultActions postJson(String json) throws Exception {
		return mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(json));
	}

	@Test
	void providerCallThenDatabaseHit() throws Exception {
		String body = "{\"phoneNumber\":\"(415) 992-9960\",\"countryCode\":\"US\","
				+ "\"fields\":[\"line_type_intelligence\",\"sms_pumping_risk\"]}";

		postJson(body).andExpect(status().isOk())
				.andExpect(jsonPath("$.normalizedNumber").value("+14159929960"))
				.andExpect(jsonPath("$.status").value("VALID"))
				.andExpect(jsonPath("$.source").value("PROVIDER"))
				.andExpect(jsonPath("$.stale").value(false))
				.andExpect(jsonPath("$.lineType").value("mobile"))
				.andExpect(jsonPath("$.mobile").value(true))
				.andExpect(jsonPath("$.countryCode").value("US"))
				.andExpect(jsonPath("$.packages[0]").value("line_type_intelligence"))
				.andExpect(jsonPath("$.lineTypeIntelligence.type").value("mobile"))
				.andExpect(jsonPath("$.smsPumpingRisk.carrierRiskCategory").value("low"))
				// Packages that were not requested are not returned.
				.andExpect(jsonPath("$.lineStatus").doesNotExist())
				.andExpect(jsonPath("$.callerName").doesNotExist())
				.andExpect(jsonPath("$.simSwap").doesNotExist())
				.andExpect(jsonPath("$.reassignedNumber").doesNotExist())
				.andExpect(jsonPath("$.phoneNumberQualityScore").doesNotExist());

		// A Basic lookup is served from the record just saved, and keeps the packages it holds.
		postJson("{\"phoneNumber\":\"+14159929960\"}").andExpect(status().isOk())
				.andExpect(jsonPath("$.source").value("DATABASE"))
				.andExpect(jsonPath("$.lineType").value("mobile"))
				.andExpect(jsonPath("$.stale").value(false));
	}

	@Test
	void invalidNumberIs400AndNothingStored() throws Exception {
		postJson("{\"phoneNumber\":\"+141599299600\"}").andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.status").value(400))
				.andExpect(jsonPath("$.path").value(URL));
		org.assertj.core.api.Assertions.assertThat(repository.count()).isZero();
	}

	@Test
	void missingFieldIs400() throws Exception {
		postJson("{}").andExpect(status().isBadRequest()).andExpect(jsonPath("$.status").value(400));
	}

	@Test
	void fieldsAreAcceptedAsAnArray() throws Exception {
		postJson("{\"phoneNumber\":\"+14159929960\",\"fields\":[\"sms_pumping_risk\",\"line_type_intelligence\"]}")
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.source").value("PROVIDER"))
				.andExpect(jsonPath("$.smsPumpingRisk.carrierRiskCategory").value("low"));

		// An empty array is a Basic lookup, served from the record just saved.
		postJson("{\"phoneNumber\":\"+14159929960\",\"fields\":[]}")
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.source").value("DATABASE"));
	}

	@Test
	void aFieldOffTheAllowlistIs400AndNothingIsStored() throws Exception {
		postJson("{\"phoneNumber\":\"+14159929960\",\"fields\":[\"caller_name\"]}")
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("allowed fields are")));
		org.assertj.core.api.Assertions.assertThat(repository.count()).isZero();
	}

	@Test
	void badCountryCodeIs400() throws Exception {
		postJson("{\"phoneNumber\":\"4159929960\",\"countryCode\":\"USA\"}").andExpect(status().isBadRequest());
	}

	@Test
	void nationalNumberWithoutCountryIs400() throws Exception {
		postJson("{\"phoneNumber\":\"4159929960\"}").andExpect(status().isBadRequest());
	}

	@Test
	void plusNumberWinsOverMismatchedCountryCode() throws Exception {
		postJson("{\"phoneNumber\":\"+14159929960\",\"countryCode\":\"DE\"}").andExpect(status().isOk())
				.andExpect(jsonPath("$.normalizedNumber").value("+14159929960"))
				.andExpect(jsonPath("$.countryCode").value("US"));
	}

	@Test
	void invalidPlusNumberWithCountryCodeIs400() throws Exception {
		postJson("{\"phoneNumber\":\"+141599299600\",\"countryCode\":\"US\"}").andExpect(status().isBadRequest());
		org.assertj.core.api.Assertions.assertThat(repository.count()).isZero();
	}
}
