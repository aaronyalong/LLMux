package com.aaronyalong.llmux.inflight;

/** The gateway is working on as many calls as it is set to, and takes no more for now. */
public class AtCapacityException extends RuntimeException {

	/**
	 * What the caller is told to wait. Fixed: the gateway cannot know when a call will
	 * end, only that with many in flight one ends all the time.
	 */
	public static final long RETRY_AFTER_SECONDS = 1;

	public AtCapacityException() {
		super("The gateway is handling as many calls as it is set to. Try again shortly.");
	}

}
