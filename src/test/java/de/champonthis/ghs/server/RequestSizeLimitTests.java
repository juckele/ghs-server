package de.champonthis.ghs.server;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.client.RestClient;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "ghs-server.maxRequestSize=1KB")
@ActiveProfiles("test")
class RequestSizeLimitTests {

	@LocalServerPort
	private int port;

	@Test
	void tooLargeRequestIsRejected() {
		RestClient restClient = RestClient.builder().baseUrl("http://localhost:" + port)
				.defaultStatusHandler(status -> true, (request, response) -> {
				}).build();
		HttpHeaders headers = new HttpHeaders();
		headers.set(HttpHeaders.AUTHORIZATION, "size-limit");
		headers.setContentType(MediaType.APPLICATION_JSON);
		ResponseEntity<String> response = TestUtils.restPost(restClient, "/game", "x".repeat(2048), headers);
		assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
		// errors of filters carry the API versions too
		assertThat(response.getHeaders().getFirst("X-GHS-API")).isEqualTo("1.4.0");
		assertThat(response.getHeaders().getFirst("X-GHS-Min-API")).isEqualTo("0.0.0");
	}

}
