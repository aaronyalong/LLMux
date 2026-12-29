package com.aaronyalong.llmux;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import com.aaronyalong.llmux.apikey.ApiKeyService;
import com.aaronyalong.llmux.security.SecurityConfig;

/**
 * A web slice does not pick up {@code @Configuration} classes by itself, so the security
 * rules are imported; without them Spring Boot's default would lock every path. The
 * rules need an ApiKeyService, which is a mock here because there is no database.
 */
@WebMvcTest(PingController.class)
@Import(SecurityConfig.class)
class PingControllerTests {

	@Autowired
	private MockMvcTester mvc;

	@MockitoBean
	private ApiKeyService apiKeys;

	@Test
	void pingNeedsNoKey() {
		assertThat(mvc.get().uri("/ping"))
			.hasStatusOk()
			.bodyJson()
			.extractingPath("$.status")
			.isEqualTo("ok");
	}

}
