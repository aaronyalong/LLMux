package com.aaronyalong.llmux;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PingController {

	record PingResponse(String status) {
	}

	@GetMapping("/ping")
	PingResponse ping() {
		return new PingResponse("ok");
	}

}
