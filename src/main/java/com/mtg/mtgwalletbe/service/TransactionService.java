package com.mtg.mtgwalletbe.service;

import com.mtg.mtgwalletbe.api.request.TransactionCreateRequest;
import com.mtg.mtgwalletbe.api.request.TransactionSearchRequest;
import com.mtg.mtgwalletbe.api.request.TransactionUpdateRequest;
import com.mtg.mtgwalletbe.api.response.TransactionCreateScreenEnumResponse;
import com.mtg.mtgwalletbe.enums.Currency;
import com.mtg.mtgwalletbe.exception.MtgWalletGenericException;
import com.mtg.mtgwalletbe.service.dto.TransactionDto;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;

public interface TransactionService {
    TransactionDto create(TransactionCreateRequest transactionCreateRequest) throws MtgWalletGenericException;

    Page<TransactionDto> search(TransactionSearchRequest request, Pageable pageable);

    TransactionDto update(TransactionUpdateRequest transactionUpdateRequest, Long id) throws MtgWalletGenericException;

    void delete(Long id) throws MtgWalletGenericException;

    /** The current user's income minus expenses per account currency; a currency without any is absent. */
    Map<Currency, BigDecimal> getProfitLossByCurrentUserAndDateInterval(LocalDateTime startDate, LocalDateTime endDate);

    TransactionCreateScreenEnumResponse getTransactionCreateScreenEnums();
}
