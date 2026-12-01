package com.twilio.lookup.dto.phone;

/**
 * Outcome for one number in a batch. {@code outcome} is {@code SUCCESS} with a {@code lookup}, or {@code ERROR} with a
 * {@code status} and a {@code message}. A failed number never fails the whole batch.
 *
 * @param input   the number as sent
 * @param outcome {@code SUCCESS} or {@code ERROR}
 * @param status  HTTP-style status for this item: 200, 400, 502 or 503
 * @param message reason for an error, otherwise null
 * @param lookup  the lookup result, otherwise null
 */
public record PhoneBatchItem(String input, String outcome, int status, String message, PhoneLookupResponse lookup) {

	public static PhoneBatchItem success(String input, PhoneLookupResponse lookup) {
		return new PhoneBatchItem(input, "SUCCESS", 200, null, lookup);
	}

	public static PhoneBatchItem failure(String input, int status, String message) {
		return new PhoneBatchItem(input, "ERROR", status, message, null);
	}
}
