package com.twilio.lookup.phone.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.twilio.lookup.AbstractMongoIntegrationTest;
import com.twilio.lookup.phone.persistence.PhoneLookupRepository;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

@AutoConfigureMockMvc
class PhoneBatchEndToEndTests extends AbstractMongoIntegrationTest {

	private static final String JSON_URL = "/api/v1/lookups/phones";
	private static final String UPLOAD_URL = "/api/v1/lookups/phones/upload";

	@Autowired MockMvc mvc;
	@Autowired PhoneLookupRepository repository;

	@BeforeEach
	void clean() {
		repository.deleteAll();
	}

	@Test
	void tenNumbersInOneJsonBatch() throws Exception {
		mvc.perform(post(JSON_URL).contentType(MediaType.APPLICATION_JSON).content(jsonBatch(validNumbers(10))))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.count").value(10))
				.andExpect(jsonPath("$.results[0].outcome").value("SUCCESS"))
				.andExpect(jsonPath("$.results[0].lookup.normalizedNumber").value("+14159929960"))
				.andExpect(jsonPath("$.results[9].outcome").value("SUCCESS"));

		assertThat(repository.count()).isEqualTo(10);
	}

	@Test
	void oneBadNumberFailsOnlyItsOwnItem() throws Exception {
		List<String> numbers = validNumbers(9);
		numbers.add("+141599299600");

		mvc.perform(post(JSON_URL).contentType(MediaType.APPLICATION_JSON).content(jsonBatch(numbers)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.results[0].outcome").value("SUCCESS"))
				.andExpect(jsonPath("$.results[8].outcome").value("SUCCESS"))
				.andExpect(jsonPath("$.results[9].outcome").value("ERROR"))
				.andExpect(jsonPath("$.results[9].status").value(400))
				.andExpect(jsonPath("$.results[9].input").value("+141599299600"));
	}

	@Test
	void nineNumbersIsA400AndNothingIsStored() throws Exception {
		mvc.perform(post(JSON_URL).contentType(MediaType.APPLICATION_JSON).content(jsonBatch(validNumbers(9))))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.status").value(400))
				.andExpect(jsonPath("$.message", containsString("between 10 and 20")))
				.andExpect(jsonPath("$.path").value(JSON_URL));

		assertThat(repository.count()).isZero();
	}

	@Test
	void uploadOfTenLinesWithHeaderIsProcessed() throws Exception {
		StringBuilder csv = new StringBuilder("phone,region\n");
		for (String number : validNumbers(10)) {
			csv.append(number).append('\n');
		}
		MockMultipartFile file = new MockMultipartFile(
				"file", "numbers.csv", "text/csv", csv.toString().getBytes(StandardCharsets.UTF_8));

		mvc.perform(multipart(UPLOAD_URL).file(file))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.count").value(10))
				.andExpect(jsonPath("$.results[0].outcome").value("SUCCESS"))
				.andExpect(jsonPath("$.results[0].lookup.source").value("PROVIDER"));
	}

	@Test
	void uploadOfAnUnsupportedFileTypeIs400() throws Exception {
		MockMultipartFile file = new MockMultipartFile(
				"file", "numbers.xlsx", "application/vnd.ms-excel", new byte[] {1, 2, 3});

		mvc.perform(multipart(UPLOAD_URL).file(file))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.message", containsString(".csv and .txt")));
	}

	/** Valid Mock-provider numbers in one NANP exchange, +14159929960 through +14159929969. */
	private static List<String> validNumbers(int count) {
		List<String> numbers = new ArrayList<>();
		for (int i = 0; i < count; i++) {
			numbers.add("+1415992996" + i);
		}
		return numbers;
	}

	private static String jsonBatch(List<String> numbers) {
		StringBuilder json = new StringBuilder("{\"numbers\":[");
		for (int i = 0; i < numbers.size(); i++) {
			if (i > 0) {
				json.append(',');
			}
			json.append("{\"phoneNumber\":\"").append(numbers.get(i)).append("\"}");
		}
		return json.append("]}").toString();
	}
}
