package com.aaronyalong.llmux.inflight;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.web.servlet.HandlerInterceptor;

import com.aaronyalong.llmux.inflight.CallsInFlight.Slot;

/**
 * Takes a slot for each chat request before anything else is done for it, and gives the
 * slot back when the request is over.
 *
 * <p>Spring calls {@code afterCompletion} for every request whose {@code preHandle}
 * returned true, however the request ended: the controller returned, the controller
 * threw, or an interceptor after this one refused the request. That makes it the place
 * to give back what {@code preHandle} took.
 *
 * <p>A streamed answer is the exception. The controller returns while the answer is
 * still being produced, and Spring calls {@code afterCompletion} only when the stream has
 * ended and the request passes through once more (an "async dispatch"). The stream does
 * not wait for that: it {@linkplain Slot#takeOver() takes the slot over} and gives it back
 * itself, on its own thread, the moment its work ends.
 */
class CallsInFlightInterceptor implements HandlerInterceptor {

	private final CallsInFlight callsInFlight;

	CallsInFlightInterceptor(CallsInFlight callsInFlight) {
		this.callsInFlight = callsInFlight;
	}

	@Override
	public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
		// The second pass of a streamed answer is not a new call. Its slot was taken in the first.
		if (request.getDispatcherType() == DispatcherType.ASYNC) {
			return true;
		}
		Slot slot = callsInFlight.tryEnter().orElseThrow(AtCapacityException::new);
		// A request attribute is a value kept with the request for as long as it lives. The
		// controller reads this one to hand the slot to a stream.
		request.setAttribute(CallsInFlightConfig.SLOT_ATTRIBUTE, slot);
		return true;
	}

	@Override
	public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler,
			Exception ex) {
		if (request.getAttribute(CallsInFlightConfig.SLOT_ATTRIBUTE) instanceof Slot slot) {
			slot.requestEnded();
		}
	}

}
