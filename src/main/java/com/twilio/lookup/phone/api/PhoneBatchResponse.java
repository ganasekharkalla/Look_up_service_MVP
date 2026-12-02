package com.twilio.lookup.phone.api;

import java.util.List;

/**
 * Result of a batch. {@code results} has one item per input, in the same order.
 *
 * @param count   number of inputs processed
 * @param results one outcome per input
 */
public record PhoneBatchResponse(int count, List<PhoneBatchItem> results) {
}
