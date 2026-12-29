package com.aaronyalong.llmux.admin;

import java.time.Instant;

import com.aaronyalong.llmux.project.Project;

record ProjectResponse(Long id, String name, Instant createdAt) {

	static ProjectResponse of(Project project) {
		return new ProjectResponse(project.getId(), project.getName(), project.getCreatedAt());
	}

}
