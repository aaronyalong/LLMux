import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * Stands in for the Claude API in the load test. It answers every POST /v1/messages with
 * the same small event stream, after a wait that can be set while it runs, and counts
 * what it is sent. It needs nothing but a JDK:
 *
 *   java FakeProvider.java [port]
 *
 * The answer has the shape the Claude API documents for a streamed message
 * (https://platform.claude.com/docs/en/build-with-claude/streaming), so the gateway reads
 * it with the same code it uses for the real API. The text of the answer is a marker.
 * The load test checks every reply for it, which proves that a reply came from here.
 *
 *   POST /v1/messages          the fake answer
 *   GET  /_fake/ready          200 once the server is up
 *   GET  /_fake/stats          {"requests": .., "maxInFlight": .., "delayMs": ..}
 *   POST /_fake/delay?ms=N     wait N milliseconds before each answer from now on
 *   POST /_fake/reset          set the two counters back to zero
 */
public final class FakeProvider {

	static final String MARKER = "llmux-loadtest-fake-reply";

	static final String MODEL = "claude-opus-5-6";

	static final int INPUT_TOKENS = 12;

	static final int OUTPUT_TOKENS = 34;

	/** The whole answer. It is the same every time, so it is built once. */
	static final byte[] ANSWER = (event("message_start", """
			{"type": "message_start", "message": {"id": "msg_fake", "type": "message", "role": "assistant", \
			"content": [], "model": "%s", "stop_reason": null, "stop_sequence": null, \
			"usage": {"input_tokens": %d, "output_tokens": 1}}}""".formatted(MODEL, INPUT_TOKENS))
			+ event("content_block_start", """
					{"type": "content_block_start", "index": 0, "content_block": {"type": "text", "text": ""}}""")
			+ event("content_block_delta", """
					{"type": "content_block_delta", "index": 0, "delta": {"type": "text_delta", "text": "%s"}}"""
				.formatted(MARKER))
			+ event("content_block_stop", """
					{"type": "content_block_stop", "index": 0}""")
			+ event("message_delta", """
					{"type": "message_delta", "delta": {"stop_reason": "end_turn", "stop_sequence": null}, \
					"usage": {"output_tokens": %d}}""".formatted(OUTPUT_TOKENS))
			+ event("message_stop", """
					{"type": "message_stop"}"""))
		.getBytes(StandardCharsets.UTF_8);

	static final AtomicLong requests = new AtomicLong();

	static final AtomicInteger inFlight = new AtomicInteger();

	static final AtomicInteger maxInFlight = new AtomicInteger();

	static volatile long delayMs;

	public static void main(String[] args) throws IOException {
		int port = (args.length > 0) ? Integer.parseInt(args[0]) : 9000;
		// Send each part of an answer at once. The JDK's server writes the headers and the
		// body separately, and without this the operating system holds the second part back
		// for about 40 ms, waiting for the other side to acknowledge the first (Nagle's
		// algorithm). Every answer would then take 40 ms that no provider and no gateway
		// caused. The property has to be set before the server class is first used.
		System.setProperty("sun.net.httpserver.nodelay", "true");
		// The second number is how many new connections may wait to be accepted. The default
		// is small, and the load test opens a few hundred connections at the same moment.
		HttpServer server = HttpServer.create(new InetSocketAddress(port), 4096);
		server.createContext("/v1/messages", FakeProvider::answer);
		server.createContext("/_fake/ready", exchange -> reply(exchange, 200, "text/plain", "ready\n"));
		server.createContext("/_fake/stats", exchange -> reply(exchange, 200, "application/json", stats()));
		server.createContext("/_fake/delay", FakeProvider::setDelay);
		server.createContext("/_fake/reset", FakeProvider::reset);
		// One virtual thread per request: a request that is waiting out its delay holds no
		// operating-system thread, so thousands can wait at once.
		server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
		server.start();
		System.out.println("Fake provider listening on port " + port);
	}

	private static String event(String type, String json) {
		return "event: " + type + "\ndata: " + json + "\n\n";
	}

	private static void answer(HttpExchange exchange) throws IOException {
		if (!"POST".equals(exchange.getRequestMethod())) {
			reply(exchange, 405, "text/plain", "POST only\n");
			return;
		}
		int now = inFlight.incrementAndGet();
		maxInFlight.accumulateAndGet(now, Math::max);
		try {
			exchange.getRequestBody().readAllBytes();
			long delay = delayMs;
			if (delay > 0) {
				Thread.sleep(delay);
			}
			requests.incrementAndGet();
			reply(exchange, 200, "text/event-stream", ANSWER);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			exchange.close();
		}
		finally {
			inFlight.decrementAndGet();
		}
	}

	private static String stats() {
		return "{\"requests\": %d, \"maxInFlight\": %d, \"delayMs\": %d}\n".formatted(requests.get(),
				maxInFlight.get(), delayMs);
	}

	private static void setDelay(HttpExchange exchange) throws IOException {
		String query = exchange.getRequestURI().getQuery();
		if (query == null || !query.matches("ms=\\d{1,6}")) {
			reply(exchange, 400, "text/plain", "use /_fake/delay?ms=N\n");
			return;
		}
		delayMs = Long.parseLong(query.substring("ms=".length()));
		reply(exchange, 200, "application/json", stats());
	}

	private static void reset(HttpExchange exchange) throws IOException {
		requests.set(0);
		maxInFlight.set(inFlight.get());
		reply(exchange, 200, "application/json", stats());
	}

	private static void reply(HttpExchange exchange, int status, String contentType, String body)
			throws IOException {
		reply(exchange, status, contentType, body.getBytes(StandardCharsets.UTF_8));
	}

	private static void reply(HttpExchange exchange, int status, String contentType, byte[] body)
			throws IOException {
		try (exchange) {
			exchange.getRequestBody().readAllBytes();
			exchange.getResponseHeaders().set("Content-Type", contentType);
			exchange.sendResponseHeaders(status, body.length);
			try (OutputStream out = exchange.getResponseBody()) {
				out.write(body);
			}
		}
	}

}
