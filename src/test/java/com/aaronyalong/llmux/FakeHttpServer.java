package com.aaronyalong.llmux;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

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

	/**
	 * @param pieces what to send. With more than one, each is flushed on its own and the
	 * response is sent "chunked", the way a provider streams an answer.
	 * @param delay the wait before the first piece and between pieces
	 */
	private record Reply(int status, String contentType, List<String> pieces, Duration delay) {
	}

	private final HttpServer server;

	private final Queue<Reply> replies = new ConcurrentLinkedQueue<>();

	private final List<Request> requests = new CopyOnWriteArrayList<>();

	private final AtomicInteger abandonedReplies = new AtomicInteger();

	private final AtomicInteger piecesSent = new AtomicInteger();

	private final AtomicInteger requestsBeingAnswered = new AtomicInteger();

	/** Open while it is null or counted down. A request waits here before it is answered. */
	private volatile CountDownLatch gate;

	public FakeHttpServer() {
		try {
			// Port 0 asks the operating system for any free port.
			server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
		server.createContext("/", this::handle);
		// One thread per request, so that a slow answer does not hold up the next request.
		server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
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
		replies.add(new Reply(status, "application/json", List.of(json), delay));
		return this;
	}

	/** Queues a 200 answer that is sent piece by piece, with a wait before each piece. */
	public FakeHttpServer streamWith(String contentType, Duration betweenPieces, List<String> pieces) {
		replies.add(new Reply(200, contentType, List.copyOf(pieces), betweenPieces));
		return this;
	}

	public List<Request> requests() {
		return List.copyOf(requests);
	}

	public int requestCount() {
		return requests.size();
	}

	/** How many answers could not be sent to the end because the client had closed the connection. */
	public int abandonedReplies() {
		return abandonedReplies.get();
	}

	/** How many pieces of streamed answers have been sent so far. */
	public int piecesSent() {
		return piecesSent.get();
	}

	/**
	 * From now on a request is received and then kept waiting, unanswered, until
	 * {@link #releaseAnswers()}. A test uses this to have many calls in flight at once
	 * without depending on how fast they arrive.
	 */
	public void holdAnswers() {
		gate = new CountDownLatch(1);
	}

	/** Lets the requests that are waiting, and all later ones, be answered. */
	public void releaseAnswers() {
		CountDownLatch held = gate;
		if (held != null) {
			held.countDown();
		}
	}

	/** How many requests have arrived and have not been answered to the end yet. */
	public int requestsBeingAnswered() {
		return requestsBeingAnswered.get();
	}

	/** Forgets the queued answers and everything seen so far, and stops holding answers. */
	public void reset() {
		releaseAnswers();
		gate = null;
		replies.clear();
		requests.clear();
		abandonedReplies.set(0);
		piecesSent.set(0);
	}

	@Override
	public void close() {
		server.stop(0);
	}

	private void handle(HttpExchange exchange) throws IOException {
		requestsBeingAnswered.incrementAndGet();
		try {
			String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			requests.add(new Request(exchange.getRequestMethod(), exchange.getRequestURI().getPath(), body));
			CountDownLatch held = gate;
			if (held != null) {
				held.await();
			}

			Reply reply = replies.poll();
			if (reply == null) {
				reply = new Reply(500, "application/json",
						List.of("{\"error\": \"the test queued no answer for this request\"}"), Duration.ZERO);
			}
			exchange.getResponseHeaders().add("Content-Type", reply.contentType());
			if (reply.pieces().size() == 1) {
				Thread.sleep(reply.delay());
				byte[] bytes = reply.pieces().get(0).getBytes(StandardCharsets.UTF_8);
				exchange.sendResponseHeaders(reply.status(), bytes.length);
				exchange.getResponseBody().write(bytes);
			}
			else {
				sendInPieces(exchange, reply);
			}
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
		finally {
			requestsBeingAnswered.decrementAndGet();
			exchange.close();
		}
	}

	private void sendInPieces(HttpExchange exchange, Reply reply) throws IOException, InterruptedException {
		// A length of 0 means "not known in advance": the body is sent in chunks.
		exchange.sendResponseHeaders(reply.status(), 0);
		OutputStream out = exchange.getResponseBody();
		try {
			for (String piece : reply.pieces()) {
				Thread.sleep(reply.delay());
				out.write(piece.getBytes(StandardCharsets.UTF_8));
				out.flush();
				piecesSent.incrementAndGet();
			}
		}
		catch (IOException clientHasGone) {
			abandonedReplies.incrementAndGet();
		}
	}

}
