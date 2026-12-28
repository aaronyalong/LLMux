package com.aaronyalong.llmux.chat;

import jakarta.validation.Valid;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.aaronyalong.llmux.claude.ClaudeClient;

@RestController
@RequestMapping("/v1")
public class ChatController {

	private final ClaudeClient claude;

	ChatController(ClaudeClient claude) {
		this.claude = claude;
	}

	@PostMapping("/chat")
	ChatResponse chat(@Valid @RequestBody ChatRequest request) {
		return claude.chat(request.message());
	}

}
