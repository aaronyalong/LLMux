package com.aaronyalong.llmux.admin;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

record CreateProjectRequest(@NotBlank @Size(max = 100) String name) {
}
