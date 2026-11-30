package com.rauljanuario.organiza_bolso.service;

import com.rauljanuario.organiza_bolso.dto.dashboard_dto.CategorySummaryDTO;
import com.rauljanuario.organiza_bolso.dto.dashboard_dto.SummaryDTO;
import com.rauljanuario.organiza_bolso.enums.CategoryType;
import com.rauljanuario.organiza_bolso.model.Category;
import com.rauljanuario.organiza_bolso.model.Transaction;
import com.rauljanuario.organiza_bolso.model.User;
import com.rauljanuario.organiza_bolso.repository.TransactionRepository;
import com.rauljanuario.organiza_bolso.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

@ExtendWith(MockitoExtension.class)
class DashboardServiceTest {

    private static final int MONTH = 10;
    private static final int YEAR = 2026;

    @Mock
    private TransactionRepository transactionRepository;

    @Mock
    private UserRepository userRepository;

    @InjectMocks
    private DashboardService dashboardService;

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void getSummary_ConsidersUncategorizedIncomeAndExpense() {
        User user = authenticatedUser();
        Transaction income = transaction("Salary", "5000.00", null);
        Transaction expense = transaction("Lunch", "-35.90", null);
        givenTransactions(user, income, expense);

        SummaryDTO summary = dashboardService.getSummary(MONTH, YEAR);

        assertEquals(new BigDecimal("5000.00"), summary.totalIncome());
        assertEquals(new BigDecimal("35.90"), summary.totalExpense());
        assertEquals(new BigDecimal("4964.10"), summary.balance());
    }

    @Test
    void getSummary_UsesCategoryTypeForCategorizedTransactions() {
        User user = authenticatedUser();
        Category incomeCategory = category(1L, "Receitas", CategoryType.INCOME);
        Category expenseCategory = category(2L, "Alimentação", CategoryType.EXPENSE);
        Transaction categorizedIncome = transaction("Payment", "-100.00", incomeCategory);
        Transaction categorizedExpense = transaction("Purchase", "25.00", expenseCategory);
        givenTransactions(user, categorizedIncome, categorizedExpense);

        SummaryDTO summary = dashboardService.getSummary(MONTH, YEAR);

        assertEquals(new BigDecimal("-100.00"), summary.totalIncome());
        assertEquals(new BigDecimal("25.00"), summary.totalExpense());
        assertEquals(new BigDecimal("-125.00"), summary.balance());
    }

    @Test
    void getCategorySummary_ReturnsPositiveTotalsAndIgnoresUncategorizedTransactions() {
        User user = authenticatedUser();
        Category category = category(1L, "Alimentação", CategoryType.EXPENSE);
        Transaction categorizedExpense = transaction("Lunch", "-35.90", category);
        Transaction uncategorizedExpense = transaction("Taxi", "-20.00", null);
        givenTransactions(user, categorizedExpense, uncategorizedExpense);

        List<CategorySummaryDTO> summaries =
                dashboardService.getCategorySummary(MONTH, YEAR, CategoryType.EXPENSE);

        assertEquals(1, summaries.size());
        assertEquals(new BigDecimal("35.90"), summaries.getFirst().total());
    }

    private User authenticatedUser() {
        User user = new User();
        user.setId(1L);
        Mockito.when(userRepository.findByEmail("user@example.com")).thenReturn(Optional.of(user));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("user@example.com", "password", List.of())
        );
        return user;
    }

    private void givenTransactions(User user, Transaction... transactions) {
        Mockito.when(transactionRepository
                .findByUser_IdAndDateGreaterThanEqualAndDateLessThanOrderByDateAsc(
                        Mockito.eq(user.getId()), Mockito.any(), Mockito.any()
                ))
                .thenReturn(List.of(transactions));
    }

    private Transaction transaction(String description, String amount, Category category) {
        Transaction transaction = new Transaction();
        transaction.setDescription(description);
        transaction.setAmount(new BigDecimal(amount));
        transaction.setDate(LocalDateTime.of(YEAR, MONTH, 10, 12, 0));
        transaction.setCategory(category);
        return transaction;
    }

    private Category category(Long id, String name, CategoryType type) {
        Category category = new Category();
        category.setId(id);
        category.setName(name);
        category.setType(type);
        return category;
    }
}
