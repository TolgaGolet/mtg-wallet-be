package com.mtg.mtgwalletbe.repository;

import com.mtg.mtgwalletbe.entity.Transaction;
import com.mtg.mtgwalletbe.enums.TransactionType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface TransactionRepository extends JpaRepository<Transaction, Long>, JpaSpecificationExecutor<Transaction> {
    // Search page: fetch the associations the list shows in the same query (avoids N+1 per row)
    @Override
    @EntityGraph(attributePaths = {"payee", "payee.category", "payee.category.parentCategory", "sourceAccount", "targetAccount"})
    Page<Transaction> findAll(Specification<Transaction> spec, Pageable pageable);

    @Query("SELECT new com.mtg.mtgwalletbe.repository.CurrencyTotal(a.currency, " +
            "SUM(CASE WHEN t.type = :expenseTransactionType THEN -t.amount ELSE t.amount END)) " +
            "FROM Transaction t " +
            "JOIN t.sourceAccount a " +
            "WHERE t.user.id = :userId " +
            "AND t.dateTime BETWEEN :startDate AND :endDate " +
            "AND t.type IN (:transactionTypes) " +
            "GROUP BY a.currency")
    List<CurrencyTotal> sumProfitLossByCurrency(@Param("userId") Long userId,
                                                @Param("startDate") LocalDateTime startDate,
                                                @Param("endDate") LocalDateTime endDate,
                                                @Param("expenseTransactionType") TransactionType expenseTransactionType,
                                                @Param("transactionTypes") List<TransactionType> transactionTypes);
}
