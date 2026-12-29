package com.aaronyalong.llmux.project;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

/**
 * There is no implementation to write: Spring Data generates one at startup.
 * save, findById, findAll and delete come from JpaRepository, and the query for
 * findByName is derived from the method name.
 */
public interface ProjectRepository extends JpaRepository<Project, Long> {

	Optional<Project> findByName(String name);

}
