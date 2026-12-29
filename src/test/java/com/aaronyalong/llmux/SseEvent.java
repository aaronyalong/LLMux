package com.aaronyalong.llmux;

import java.util.ArrayList;
import java.util.List;

/**
 * One server-sent event as a caller of the gateway sees it. The parser is a test's view
 * of the format: an event is a run of {@code name:value} lines closed by an empty line.
 */
public record SseEvent(String name, String data) {

	public static List<SseEvent> parse(String body) {
		List<SseEvent> events = new ArrayList<>();
		String name = null;
		StringBuilder data = new StringBuilder();
		for (String line : body.split("\n", -1)) {
			if (line.startsWith("event:")) {
				name = line.substring("event:".length()).strip();
			}
			else if (line.startsWith("data:")) {
				data.append(line.substring("data:".length()).strip());
			}
			else if (line.isEmpty() && (name != null || !data.isEmpty())) {
				events.add(new SseEvent(name, data.toString()));
				name = null;
				data.setLength(0);
			}
		}
		return events;
	}

}
