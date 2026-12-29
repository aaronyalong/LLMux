package com.aaronyalong.llmux;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * A real HTTP server on a free local port that answers with what a test told it to, in
 * that order, and remembers what it was sent. It stands in for a provider when the real
 * HTTP client must be exercised: sockets, timeouts and status lines included. The server
 * is the one that ships with the JDK, so this adds no dependency.
 */
public final class FakeHttpServer implements AutoCloseable {

	public record Request(String method, String path, String body) {
	}

	private record Reply(int status, String body, Duration delay) {
	}

	private final HttpServer server;

	private final Queue<Reply> replies = new ConcurrentLinkedQueue<>();

	private final List<Request> requests = new CopyOnWriteArrayList<>();

	public FakeHttpServer() {
		try {
			// Port 0 asks the operating system for any free port.
			server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
		server.createContext("/", this::handle);
		server.start();
	}

	public String baseUrl() {
		return "http://127.0.0.1:" + server.getAddress().getPort();
	}

	/** Queues the answer to the next request that has none yet. */
	public FakeHttpServer replyWith(int status, String json) {
		return replyWith(status, json, Duration.ZERO);
	}

	/** As above, but the answer is held back for a while first. */
	public FakeHttpServer replyWith(int status, String json, Duration delay) {
		replies.add(new Reply(status, json, delay));
		return this;
	}

	public List<Request> requests() {
		return List.copyOf(requests);
	}

	public int requestCount() {
		return requests.size();
	}

	/** Forgets the queued answers and the requests seen so far. */
	public void reset() {
		replies.clear();
		requests.clear();
	}

	@Override
	public void close() {
		server.stop(0);
	}

	private void handle(HttpExchange exchange) throws IOException {
		try {
			String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			requests.add(new Request(exchange.getRequestMethod(), exchange.getRequestURI().getPath(), body));

			Reply reply = replies.poll();
			if (reply == null) {
				reply = new Reply(500, "{\"error\": \"the test queued no answer for this request\"}", Duration.ZERO);
			}
			if (!reply.delay().isZero()) {
				Thread.sleep(reply.delay());
			}
			byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(reply.status(), bytes.length);
			exchange.getResponseBody().write(bytes);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
		finally {
			exchange.close();
		}
	}

}
