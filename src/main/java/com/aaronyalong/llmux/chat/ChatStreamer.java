package com.aaronyalong.llmux.chat;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.aaronyalong.llmux.apikey.ApiKey;
import com.aaronyalong.llmux.chat.ChatStreamEvents.Delta;
import com.aaronyalong.llmux.chat.ChatStreamEvents.Done;
import com.aaronyalong.llmux.error.ApiExceptionHandler;
import com.aaronyalong.llmux.error.ProviderException;
import com.aaronyalong.llmux.inflight.CallsInFlight.Slot;
import com.aaronyalong.llmux.provider.ProviderChain;
import com.aaronyalong.llmux.provider.StreamInterruptedException;
import com.aaronyalong.llmux.usage.UsageRecorder;

/**
 * Answers a chat request as a stream of server-sent events.
 *
 * <p>An {@link SseEmitter} is a response that stays open. The controller returns it at
 * once, which frees the request thread, and whoever holds the emitter writes events into
 * it later from another thread. Here that other thread is a virtual thread, one per
 * stream: it spends nearly all its time waiting for the provider, and a waiting virtual
 * thread costs almost nothing.
 */
@Service
class ChatStreamer {

	private static final Logger log = LoggerFactory.getLogger(ChatStreamer.class);

	/** The caller has gone away: an event could not be written to the response. */
	private static final class CallerGoneException extends RuntimeException {

		CallerGoneException(Throwable cause) {
			super("The caller is no longer reading the stream.", cause);
		}

	}

	private final ProviderChain providers;

	private final UsageRecorder usage;

	private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();

	ChatStreamer(ProviderChain providers, UsageRecorder usage) {
		this.providers = providers;
		this.usage = usage;
	}

	/**
	 * @param slot the request's place among the calls in flight. The stream takes it over:
	 * it is given back when the stream ends, not when the request thread returns.
	 * @return the open response. Events are written to it after this method has returned.
	 */
	SseEmitter start(ApiKey apiKey, String message, Slot slot) {
		// 0 = the web server never times the response out. A stream ends when the provider
		// call ends, and that has timeouts of its own.
		SseEmitter emitter = new SseEmitter(0L);
		slot.takeOver();
		try {
			workers.execute(() -> run(emitter, apiKey, message, slot));
		}
		catch (RuntimeException | Error neverStarted) {
			// For example while the application is stopping, when the executor takes no more
			// work. Nothing will run that could give the slot back, so it is done here.
			slot.giveBack();
			throw neverStarted;
		}
		return emitter;
	}

	/** When the application stops: interrupt the streams that are still running. */
	@PreDestroy
	void stop() {
		workers.shutdownNow();
	}

	/**
	 * The whole life of one stream. However it ends, a usage row is written if a provider
	 * produced part of an answer, the slot is given back, and nothing is thrown: there is
	 * nobody above to catch it.
	 */
	private void run(SseEmitter emitter, ApiKey apiKey, String message, Slot slot) {
		try {
			stream(emitter, apiKey, message);
		}
		finally {
			// In a finally of its own, around everything else: a slot that is not given back
			// is lost until the application restarts.
			slot.giveBack();
		}
	}

	private void stream(SseEmitter emitter, ApiKey apiKey, String message) {
		long start = System.nanoTime();
		try {
			ChatResponse response = providers.chat(message,
					text -> send(emitter, ChatStreamEvents.DELTA, new Delta(text)));
			// The row first: the answer is complete even if the last event cannot be delivered.
			usage.record(apiKey, response.provider(), response.model(), response.usage().inputTokens(),
					response.usage().outputTokens(), since(start));
			send(emitter, ChatStreamEvents.DONE,
					new Done(response.provider(), response.model(), response.stopReason(), response.usage()));
			emitter.complete();
		}
		catch (StreamInterruptedException cut) {
			usage.recordInterrupted(apiKey, cut.provider(), cut.model(), cut.inputTokens(), cut.outputTokens(),
					since(start));
			if (cut.failure() == null) {
				// Nothing to send and nobody to send it to. The web server has noticed the
				// broken connection too and ends the request by itself.
				log.info("Stream cut short: the caller stopped listening. provider={} model={}", cut.provider(),
						cut.model());
			}
			else {
				endWithError(emitter, ApiExceptionHandler.problemFor(cut.failure()));
			}
		}
		catch (ProviderException failure) {
			// No provider answered, and no text was sent. Nothing was used that is known of.
			endWithError(emitter, ApiExceptionHandler.problemFor(failure));
		}
		catch (CallerGoneException gone) {
			log.info("The caller stopped listening before the end of the stream could be sent.");
		}
		catch (RuntimeException unexpected) {
			log.error("A stream failed unexpectedly.", unexpected);
			ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR,
					"The gateway failed while answering.");
			problem.setProperty("code", "internal_error");
			endWithError(emitter, problem);
		}
	}

	private static Duration since(long startNanos) {
		return Duration.ofNanos(System.nanoTime() - startNanos);
	}

	/**
	 * The HTTP status was sent long ago and is 200, so the error can only be told as one
	 * more event. Its data is what the body of the HTTP error would have been.
	 */
	private static void endWithError(SseEmitter emitter, ProblemDetail problem) {
		try {
			send(emitter, ChatStreamEvents.ERROR, problem);
			emitter.complete();
		}
		catch (CallerGoneException gone) {
			log.info("The caller stopped listening before the error could be sent.");
		}
	}

	/**
	 * Writes one event and flushes it to the caller.
	 * @throws CallerGoneException when it cannot be written, which is how a caller that
	 * has disconnected is noticed: there is no signal for it other than a failed write
	 */
	private static void send(SseEmitter emitter, String name, Object data) {
		try {
			emitter.send(SseEmitter.event().name(name).data(data, MediaType.APPLICATION_JSON));
		}
		catch (IOException | IllegalStateException ex) {
			throw new CallerGoneException(ex);
		}
	}

}
