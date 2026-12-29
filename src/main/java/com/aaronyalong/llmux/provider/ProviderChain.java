package com.aaronyalong.llmux.provider;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.aaronyalong.llmux.chat.ChatResponse;
import com.aaronyalong.llmux.error.ProviderException;
import com.aaronyalong.llmux.error.ProviderException.Kind;

/**
 * Sends a chat message to the configured providers in order, until one answers.
 *
 * <p>The rule: fall back when the provider is the problem, not when the request is.
 * <ul>
 * <li>Rate limited, overloaded or unavailable: the same provider is tried again after a
 * short wait, then the next provider.</li>
 * <li>Not configured, or credentials or model rejected: the next provider at once, and an
 * error in the log every time, because it stays broken until someone fixes it.</li>
 * <li>Request rejected, too large or refused, and read timeouts: the caller gets the
 * error. Another provider would be given the same request, a refusal must not be routed
 * around, and after a timeout the caller has already waited and may have been billed.</li>
 * </ul>
 * When every provider has failed, the caller gets the error of the first one.
 *
 * <p>This is not a {@link ChatProvider} itself. If it were, the list of providers that
 * Spring injects would have to leave the chain out of its own list.
 */
public class ProviderChain {

	private static final Logger log = LoggerFactory.getLogger(ProviderChain.class);

	/** What the chain does once a provider has failed. */
	enum Reaction {

		RETRY_THEN_FALL_BACK, FALL_BACK, FAIL

	}

	/** Waiting is behind an interface so that tests do not really wait. */
	@FunctionalInterface
	interface Sleeper {

		void sleep(Duration duration) throws InterruptedException;

	}

	/** The providers in use, in the order they are tried. */
	private final List<ChatProvider> chain;

	private final List<Duration> retryDelays;

	private final Sleeper sleeper;

	/**
	 * @param available every provider the gateway has
	 * @param order the names of the ones to use, first to last
	 * @throws IllegalStateException when the order is empty, repeats a name or names a
	 * provider that does not exist, which stops the application from starting
	 */
	public ProviderChain(List<ChatProvider> available, List<String> order, List<Duration> retryDelays) {
		this(available, order, retryDelays, Thread::sleep);
	}

	ProviderChain(List<ChatProvider> available, List<String> order, List<Duration> retryDelays, Sleeper sleeper) {
		Map<String, ChatProvider> byName = new LinkedHashMap<>();
		for (ChatProvider provider : available) {
			if (byName.put(provider.name(), provider) != null) {
				throw new IllegalStateException("Two providers are named '" + provider.name() + "'.");
			}
		}
		if (order == null || order.isEmpty()) {
			throw new IllegalStateException(
					"llmux.providers is empty. It must name at least one of " + byName.keySet() + ".");
		}
		List<ChatProvider> inOrder = new ArrayList<>();
		for (String name : order) {
			ChatProvider provider = byName.get(name);
			if (provider == null) {
				throw new IllegalStateException("llmux.providers names '" + name
						+ "', but the providers this gateway has are " + byName.keySet() + ".");
			}
			if (inOrder.contains(provider)) {
				throw new IllegalStateException("llmux.providers names '" + name + "' more than once.");
			}
			inOrder.add(provider);
		}
		for (Duration delay : retryDelays) {
			if (delay.isNegative()) {
				throw new IllegalStateException("llmux.retry-delays must not contain a negative duration.");
			}
		}
		this.chain = List.copyOf(inOrder);
		this.retryDelays = List.copyOf(retryDelays);
		this.sleeper = sleeper;
		log.info("Providers, in the order they are tried: {}. Retries per provider: {}.", order, retryDelays.size());
	}

	/**
	 * No {@code default} branch on purpose: a new {@link Kind} does not compile until
	 * someone decides here what the chain does with it.
	 */
	static Reaction reactionTo(Kind kind) {
		return switch (kind) {
			case RATE_LIMITED, OVERLOADED, UNAVAILABLE -> Reaction.RETRY_THEN_FALL_BACK;
			case NOT_CONFIGURED, MISCONFIGURED -> Reaction.FALL_BACK;
			case REJECTED_REQUEST, REQUEST_TOO_LARGE, REFUSED, TIMEOUT -> Reaction.FAIL;
		};
	}

	/**
	 * @return the reply of the first provider that answered; {@link ChatResponse#provider()}
	 * says which one that was
	 * @throws ProviderException the failure of the first provider, when none answered
	 */
	public ChatResponse chat(String message) {
		ProviderException firstFailure = null;
		for (int i = 0; i < chain.size(); i++) {
			ChatProvider provider = chain.get(i);
			try {
				return chatWithRetries(provider, message);
			}
			catch (ProviderException failure) {
				if (firstFailure == null) {
					firstFailure = failure;
				}
				if (Thread.currentThread().isInterrupted()) {
					// The wait before a retry was cut short. Nobody else is asked either.
					break;
				}
				Reaction reaction = reactionTo(failure.kind());
				boolean isLast = (i == chain.size() - 1);
				if (reaction == Reaction.FAIL || isLast) {
					if (i > 0) {
						log.warn("Fallback provider {} failed too ({}). The caller gets the error of provider {}.",
								provider.name(), failure.kind(), chain.get(0).name());
					}
					break;
				}
				String next = chain.get(i + 1).name();
				if (reaction == Reaction.FALL_BACK) {
					// Not limited to once a minute like other repeated errors: every request
					// that is answered by the wrong provider for this reason is reported.
					log.error("Provider {} cannot be used ({}): its key is missing, or its credentials or model were "
							+ "rejected. Falling back to {}. This repeats on every request until the configuration "
							+ "is fixed.", provider.name(), failure.kind(), next);
				}
				else {
					log.warn("Provider {} failed ({}) and retrying did not help. Falling back to {}.", provider.name(),
							failure.kind(), next);
				}
			}
		}
		throw firstFailure;
	}

	/** One provider: the first attempt, plus one more after each of the retry delays. */
	private ChatResponse chatWithRetries(ChatProvider provider, String message) {
		int retriesDone = 0;
		while (true) {
			try {
				return provider.chat(message);
			}
			catch (ProviderException failure) {
				boolean retry = reactionTo(failure.kind()) == Reaction.RETRY_THEN_FALL_BACK
						&& retriesDone < retryDelays.size();
				if (!retry) {
					throw failure;
				}
				Duration delay = retryDelays.get(retriesDone);
				retriesDone++;
				log.info("Provider {} failed ({}). Retry {} of {} in {} ms.", provider.name(), failure.kind(),
						retriesDone, retryDelays.size(), delay.toMillis());
				try {
					sleeper.sleep(delay);
				}
				catch (InterruptedException interrupted) {
					// The server is shutting down or the request was cancelled: stop waiting,
					// and leave the flag set for whoever looks at it next.
					Thread.currentThread().interrupt();
					throw failure;
				}
			}
		}
	}

}
