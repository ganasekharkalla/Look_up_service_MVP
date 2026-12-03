package com.twilio.lookup.phone.application;

import com.twilio.lookup.phone.api.PhoneBatchItem;
import com.twilio.lookup.phone.api.PhoneBatchRequest;
import com.twilio.lookup.phone.api.PhoneBatchResponse;
import com.twilio.lookup.phone.api.PhoneLookupRequest;
import com.twilio.lookup.shared.provider.InvalidLookupException;
import com.twilio.lookup.shared.provider.PermanentProviderException;
import com.twilio.lookup.shared.provider.TransientProviderException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Runs 10 to 20 phone lookups in order, through {@link PhoneLookupService}. Each number gets its own outcome, so one
 * bad or failed number never fails the batch. Provider failures are reported with fixed messages, not the raw provider
 * text.
 */
@Service
public class PhoneBatchService {

	public static final int MIN_BATCH_SIZE = 10;
	public static final int MAX_BATCH_SIZE = 20;

	static final String TRANSIENT_MESSAGE = "Lookup provider is temporarily unavailable";
	static final String PERMANENT_MESSAGE = "Lookup provider returned an error";

	private final PhoneLookupService phoneLookupService;

	public PhoneBatchService(PhoneLookupService phoneLookupService) {
		this.phoneLookupService = phoneLookupService;
	}

	public PhoneBatchResponse lookup(PhoneBatchRequest request) {
		return lookupAll(request.numbers());
	}

	public PhoneBatchResponse lookupUpload(String filename, String content) {
		requireSupportedFile(filename);
		return lookupAll(parseUpload(content));
	}

	public void requireSupportedFile(String filename) {
		if (!StringUtils.hasText(filename)) {
			throw new InvalidLookupException("Upload a .csv or .txt file.");
		}
		String lower = filename.trim().toLowerCase(Locale.ROOT);
		if (!lower.endsWith(".csv") && !lower.endsWith(".txt")) {
			throw new InvalidLookupException("Only .csv and .txt files are accepted. Received: " + filename);
		}
	}

	/**
	 * One number per line, optionally followed by a comma and a region: {@code 9876543210,IN}. A header row
	 * ({@code phone,region}), blank lines and lines starting with {@code #} are skipped. A missing, {@code null} or
	 * {@code none} region becomes null, so the number must carry its own country code.
	 */
	public List<PhoneLookupRequest> parseUpload(String content) {
		List<PhoneLookupRequest> requests = new ArrayList<>();
		if (content == null) {
			return requests;
		}
		boolean headerStillPossible = true;
		for (String line : content.split("\\R")) {
			String trimmed = line.replace("\uFEFF", "").trim();
			if (trimmed.isEmpty() || trimmed.startsWith("#")) {
				continue;
			}
			if (headerStillPossible && isHeader(trimmed)) {
				headerStillPossible = false;
				continue;
			}
			headerStillPossible = false;
			String[] parts = trimmed.split(",", -1);
			String phone = parts[0].trim();
			String region = parts.length > 1 ? parts[1].trim() : "";
			requests.add(new PhoneLookupRequest(phone, isRegionMissing(region) ? null : region));
		}
		return requests;
	}

	public PhoneBatchResponse lookupAll(List<PhoneLookupRequest> requests) {
		int size = requests == null ? 0 : requests.size();
		if (size < MIN_BATCH_SIZE || size > MAX_BATCH_SIZE) {
			throw new InvalidLookupException(
					"A batch must contain between 10 and 20 phone numbers. Received: " + size);
		}
		List<PhoneBatchItem> results = new ArrayList<>(size);
		for (PhoneLookupRequest request : requests) {
			results.add(lookupOne(request));
		}
		return new PhoneBatchResponse(size, results);
	}

	private PhoneBatchItem lookupOne(PhoneLookupRequest request) {
		String input = request.phoneNumber();
		try {
			return PhoneBatchItem.success(input, phoneLookupService.lookup(request));
		}
		catch (InvalidLookupException ex) {
			return PhoneBatchItem.failure(input, 400, ex.getMessage());
		}
		catch (TransientProviderException ex) {
			return PhoneBatchItem.failure(input, 503, TRANSIENT_MESSAGE);
		}
		catch (PermanentProviderException ex) {
			return PhoneBatchItem.failure(input, 502, PERMANENT_MESSAGE);
		}
	}

	private static boolean isRegionMissing(String region) {
		if (!StringUtils.hasText(region)) {
			return true;
		}
		String trimmed = region.trim();
		return trimmed.equalsIgnoreCase("null") || trimmed.equalsIgnoreCase("none");
	}

	private static boolean isHeader(String line) {
		String normalized = line.toLowerCase(Locale.ROOT).replace(" ", "");
		return normalized.equals("phone")
				|| normalized.equals("phonenumber")
				|| normalized.equals("number")
				|| normalized.startsWith("phone,")
				|| normalized.startsWith("phonenumber,")
				|| normalized.startsWith("number,");
	}
}
