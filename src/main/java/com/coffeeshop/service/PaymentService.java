package com.coffeeshop.service;

import com.coffeeshop.api.error.ApiException;
import com.coffeeshop.domain.CatalogItem;
import com.coffeeshop.domain.Order;
import com.coffeeshop.domain.OrderLine;
import com.coffeeshop.domain.OrderStatus;
import com.coffeeshop.domain.PaymentOutcome;
import com.coffeeshop.domain.PaymentResult;
import com.coffeeshop.domain.PaymentResultOutcome;
import com.coffeeshop.repository.IdempotencyRepository;
import com.coffeeshop.repository.IdempotencyRepository.IdempotencyRecord;
import com.coffeeshop.repository.MenuRepository;
import com.coffeeshop.repository.OrderRepository;
import com.coffeeshop.repository.PaymentAttemptRepository;
import com.coffeeshop.repository.ReceiptRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    private final OrderRepository orderRepository;
    private final MenuRepository menuRepository;
    private final ReceiptRepository receiptRepository;
    private final PaymentAttemptRepository paymentAttemptRepository;
    private final IdempotencyRepository idempotencyRepository;
    private final IdempotencyService idempotencyService;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    public PaymentService(OrderRepository orderRepository, MenuRepository menuRepository,
                          ReceiptRepository receiptRepository,
                          PaymentAttemptRepository paymentAttemptRepository,
                          IdempotencyRepository idempotencyRepository,
                          IdempotencyService idempotencyService,
                          TransactionTemplate transactionTemplate,
                          Clock clock) {
        this.orderRepository = orderRepository;
        this.menuRepository = menuRepository;
        this.receiptRepository = receiptRepository;
        this.paymentAttemptRepository = paymentAttemptRepository;
        this.idempotencyRepository = idempotencyRepository;
        this.idempotencyService = idempotencyService;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
    }

    public ApiResponse pay(UUID orderId, String idempotencyKey, PaymentOutcome outcome) {
        idempotencyService.validateKey(idempotencyKey);
        if (outcome == null) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_ERROR",
                    "outcome must be present.");
        }
        String scope = idempotencyService.paymentScope(orderId);
        String fingerprint = idempotencyService.paymentFingerprint(orderId, outcome);

        return transactionTemplate.execute(status ->
                payInTransaction(orderId, idempotencyKey, scope, fingerprint, outcome));
    }

    private ApiResponse payInTransaction(UUID orderId, String idempotencyKey, String scope,
                                         String fingerprint, PaymentOutcome outcome) {
        // Taking the order row lock first serialises all payment attempts for one order.
        // Product rows are then locked in itemId order, which prevents deadlock between
        // two approvals that share products but act on different orders.
        Order order = orderRepository.findByIdForUpdate(orderId).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order was not found."));

        Optional<IdempotencyRecord> existing = idempotencyRepository.find(scope, idempotencyKey);
        if (existing.isPresent()) {
            return replay(existing.get(), fingerprint);
        }

        if (order.status() == OrderStatus.PAID) {
            if (outcome == PaymentOutcome.DECLINE) {
                throw new ApiException(HttpStatus.CONFLICT, "ORDER_ALREADY_PAID",
                        "A paid order cannot be declined.");
            }
            return store(orderId, idempotencyKey, scope, fingerprint, order,
                    new PaymentResult(PaymentResultOutcome.APPROVED, order),
                    "payment.replay-after-paid");
        }

        Instant now = Instant.now(clock).truncatedTo(ChronoUnit.MILLIS);
        if (outcome == PaymentOutcome.DECLINE) {
            paymentAttemptRepository.insert(orderId, idempotencyKey, PaymentResultOutcome.DECLINED, now);
            return store(orderId, idempotencyKey, scope, fingerprint, order,
                    new PaymentResult(PaymentResultOutcome.DECLINED, order),
                    "payment.declined");
        }

        List<OrderLine> sortedLines = order.lines().stream()
                .sorted(Comparator.comparing(OrderLine::itemId))
                .toList();
        for (OrderLine line : sortedLines) {
            CatalogItem item = menuRepository.findCatalogItemForUpdate(line.itemId()).orElseThrow(() ->
                    new ApiException(HttpStatus.CONFLICT, "ITEM_UNAVAILABLE",
                            "Item '" + line.itemId() + "' is no longer available.",
                            Map.of("itemId", line.itemId())));
            if (!item.active()) {
                throw new ApiException(HttpStatus.CONFLICT, "ITEM_UNAVAILABLE",
                        "Item '" + line.itemId() + "' is no longer available.",
                        Map.of("itemId", line.itemId()));
            }
            if (item.stock() < line.quantity()) {
                throw new ApiException(HttpStatus.CONFLICT, "INSUFFICIENT_STOCK",
                        "Requested quantity is not available.");
            }
        }
        for (OrderLine line : sortedLines) {
            int updated = menuRepository.decrementStock(line.itemId(), line.quantity());
            if (updated != 1) {
                throw new ApiException(HttpStatus.CONFLICT, "INSUFFICIENT_STOCK",
                        "Requested quantity is not available.");
            }
        }

        int transitioned = orderRepository.markPaid(orderId, now);
        if (transitioned != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "ORDER_STATE_CHANGED",
                    "Order state changed while the payment was being processed.");
        }
        Order paidOrder = order.markPaid(now);
        receiptRepository.insert(paidOrder);
        paymentAttemptRepository.insert(orderId, idempotencyKey, PaymentResultOutcome.APPROVED, now);

        return store(orderId, idempotencyKey, scope, fingerprint, paidOrder,
                new PaymentResult(PaymentResultOutcome.APPROVED, paidOrder),
                "payment.approved");
    }

    private ApiResponse store(UUID orderId, String idempotencyKey, String scope,
                              String fingerprint, Order order, PaymentResult result, String event) {
        String body = idempotencyService.toJson(result);
        idempotencyRepository.claim(scope, idempotencyKey, fingerprint, Instant.now(clock));
        idempotencyRepository.complete(scope, idempotencyKey, 200, body);
        log.info("{} orderId={} orderNumber={}", event, orderId, order.orderNumber());
        return new ApiResponse(200, body);
    }

    private ApiResponse replay(IdempotencyRecord record, String fingerprint) {
        CachedResponse cached = idempotencyService.replay(record, fingerprint);
        return new ApiResponse(cached.status(), cached.body());
    }
}
