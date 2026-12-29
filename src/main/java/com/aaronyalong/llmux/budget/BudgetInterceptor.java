package com.aaronyalong.llmux.budget;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.HandlerInterceptor;

import com.aaronyalong.llmux.security.ApiKeyAuthentication;

/** Refuses a chat request before the controller runs when the project is out of budget. */
class BudgetInterceptor implements HandlerInterceptor {

	private final BudgetService budgets;

	BudgetInterceptor(BudgetService budgets) {
		this.budgets = budgets;
	}

	@Override
	public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
		Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
		if (authentication instanceof ApiKeyAuthentication project) {
			budgets.check(project.getPrincipal().getProject());
		}
		return true;
	}

}
