package com.twilio.lookup.controller;

import com.twilio.lookup.dto.phone.PhoneBatchRequest;
import com.twilio.lookup.dto.phone.PhoneBatchResponse;
import com.twilio.lookup.service.PhoneBatchService;
import jakarta.validation.Valid;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** {@code POST /api/v1/lookups/phones} (JSON) and {@code POST /api/v1/lookups/phones/upload} (.csv or .txt). */
@RestController
@RequestMapping("/api/v1/lookups/phones")
@Validated
public class PhoneBatchController {

	private final PhoneBatchService service;

	public PhoneBatchController(PhoneBatchService service) {
		this.service = service;
	}

	@PostMapping
	public PhoneBatchResponse lookup(@Valid @RequestBody PhoneBatchRequest request) {
		return service.lookup(request);
	}

	@PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	public PhoneBatchResponse upload(@RequestParam("file") MultipartFile file) throws IOException {
		String content = new String(file.getBytes(), StandardCharsets.UTF_8);
		return service.lookupUpload(file.getOriginalFilename(), content);
	}
}
