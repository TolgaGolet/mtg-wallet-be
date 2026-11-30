package com.mtg.mtgwalletbe.security.audit;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
@RequiredArgsConstructor
public class SecurityAuditListener {
    private final SecurityEventWriter writer;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void afterCommit(SecurityAuditEvent event) {
        writer.write(event);
    }

    /** What was rolled back didn't happen, but a failed attempt did. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_ROLLBACK)
    public void afterRollback(SecurityAuditEvent event) {
        if (!event.success()) {
            writer.write(event);
        }
    }
}
