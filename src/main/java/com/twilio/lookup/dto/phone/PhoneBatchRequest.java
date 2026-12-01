package com.twilio.lookup.dto.phone;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * A batch of 10 to 20 phone lookups, each with its own optional country code.
 *
 * @param numbers the numbers to look up, processed in order
 */
public record PhoneBatchRequest(
		@NotNull @Size(min = 10, max = 20, message = "must contain between 10 and 20 phone numbers")
		List<@Valid PhoneLookupRequest> numbers) {
}
