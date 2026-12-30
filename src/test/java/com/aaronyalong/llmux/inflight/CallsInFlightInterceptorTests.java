package com.aaronyalong.llmux.inflight;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.DispatcherType;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import com.aaronyalong.llmux.inflight.CallsInFlight.Slot;

/**
 * The interceptor by itself, called the way Spring calls it: {@code preHandle} before the
 * controller, {@code afterCompletion} when the request is over.
 */
class CallsInFlightInterceptorTests {

	private final CallsInFlight calls = new CallsInFlight(1);

	private final CallsInFlightInterceptor interceptor = new CallsInFlightInterceptor(calls);

	private final MockHttpServletResponse response = new MockHttpServletResponse();

	private static MockHttpServletRequest chatRequest() {
		return new MockHttpServletRequest("POST", "/v1/chat");
	}

	private static Slot slotOf(MockHttpServletRequest request) {
		return (Slot) request.getAttribute(CallsInFlightConfig.SLOT_ATTRIBUTE);
	}

	@Test
	void aRequestHoldsASlotFromBeforeTheControllerUntilItIsOver() {
		MockHttpServletRequest request = chatRequest();

		assertThat(interceptor.preHandle(request, response, null)).isTrue();
		assertThat(calls.inFlight()).isEqualTo(1);
		assertThat(slotOf(request)).isNotNull();

		interceptor.afterCompletion(request, response, null, null);
		assertThat(calls.inFlight()).isZero();
	}

	@Test
	void theSlotComesBackWhenTheRequestEndedWithAnException() {
		MockHttpServletRequest request = chatRequest();
		interceptor.preHandle(request, response, null);

		interceptor.afterCompletion(request, response, null, new IllegalStateException("the controller failed"));

		assertThat(calls.inFlight()).isZero();
	}

	@Test
	void aRequestThatFindsNoFreeSlotIsRefusedAndHoldsNothing() {
		MockHttpServletRequest first = chatRequest();
		interceptor.preHandle(first, response, null);
		MockHttpServletRequest second = chatRequest();

		assertThatThrownBy(() -> interceptor.preHandle(second, response, null))
			.isInstanceOf(AtCapacityException.class);

		assertThat(slotOf(second)).isNull();
		assertThat(calls.inFlight()).isEqualTo(1);
	}

	/**
	 * What happens for a streamed answer, in the order it happens: the first pass takes the
	 * slot, the stream takes it over, the stream ends and gives it back, and then the
	 * request passes through once more so that the web server can finish it.
	 */
	@Test
	void theSecondPassOfAStreamedAnswerTakesNoSlotAndGivesNoneBack() {
		MockHttpServletRequest request = chatRequest();
		interceptor.preHandle(request, response, null);
		Slot ofTheStream = slotOf(request);
		ofTheStream.takeOver();
		// A second call has taken the place in the meantime... but the stream is still running:
		assertThatThrownBy(() -> interceptor.preHandle(chatRequest(), response, null))
			.isInstanceOf(AtCapacityException.class);

		request.setDispatcherType(DispatcherType.ASYNC);
		// The gateway is full, with this very stream. Its second pass must not be refused.
		assertThat(interceptor.preHandle(request, response, null)).isTrue();
		assertThat(slotOf(request)).isSameAs(ofTheStream);
		interceptor.afterCompletion(request, response, null, null);

		// Still taken: only the stream gives it back.
		assertThat(calls.inFlight()).isEqualTo(1);
		ofTheStream.giveBack();
		assertThat(calls.inFlight()).isZero();
	}

}
