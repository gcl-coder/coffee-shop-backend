package com.coffeeshop.service;

import com.coffeeshop.api.dto.CreateOrderRequest;
import com.coffeeshop.api.dto.CreateOrderRequest.OrderItemRequest;
import com.coffeeshop.api.error.ApiException;
import com.coffeeshop.config.CoffeeShopProperties;
import com.coffeeshop.domain.CatalogItem;
import com.coffeeshop.domain.Order;
import com.coffeeshop.domain.OrderStatus;
import com.coffeeshop.domain.PricingResult;
import com.coffeeshop.repository.IdempotencyRepository;
import com.coffeeshop.repository.IdempotencyRepository.IdempotencyRecord;
import com.coffeeshop.repository.MenuRepository;
import com.coffeeshop.repository.OrderRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class OrderService {

    private final MenuRepository menuRepository;
    private final OrderRepository orderRepository;
    private final IdempotencyRepository idempotencyRepository;
    private final IdempotencyService idempotencyService;
    private final PricingService pricingService;
    private final CoffeeShopProperties properties;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    public OrderService(MenuRepository menuRepository, OrderRepository orderRepository,
                        IdempotencyRepository idempotencyRepository,
                        IdempotencyService idempotencyService,
                        PricingService pricingService,
                        CoffeeShopProperties properties,
                        TransactionTemplate transactionTemplate,
                        Clock clock) {
        this.menuRepository = menuRepository;
        this.orderRepository = orderRepository;
        this.idempotencyRepository = idempotencyRepository;
        this.idempotencyService = idempotencyService;
        this.pricingService = pricingService;
        this.properties = properties;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
    }

    public ApiResponse createOrder(String idempotencyKey, CreateOrderRequest request) {
        idempotencyService.validateKey(idempotencyKey);
        Map<String, Integer> quantities = normalizeItems(request);
        String customerName = normalizeCustomerName(request.customerName());
        String fingerprint = idempotencyService.createFingerprint(customerName, quantities);

        Optional<IdempotencyRecord> existing =
                idempotencyRepository.find(IdempotencyService.CREATE_ORDER_SCOPE, idempotencyKey);
        if (existing.isPresent()) {
            return replay(existing.get(), fingerprint);
        }

        try {
            return transactionTemplate.execute(status ->
                    createInTransaction(idempotencyKey, fingerprint, customerName, quantities));
        } catch (DuplicateKeyException ex) {
            // A concurrent request with the same idempotency key won the insert race.
            // Its transaction has committed (H2 blocks on the unique index until then),
            // so the stored response is now readable.
            for (int attempt = 0; attempt < 20; attempt++) {
                Optional<IdempotencyRecord> winner =
                        idempotencyRepository.find(IdempotencyService.CREATE_ORDER_SCOPE, idempotencyKey);
                if (winner.isPresent()) {
                    return replay(winner.get(), fingerprint);
                }
                try {
                    Thread.sleep(25);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            throw new ApiException(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_IN_PROGRESS",
                    "A concurrent request with this Idempotency-Key did not produce a stored response.");
        }
    }

    private ApiResponse createInTransaction(String idempotencyKey, String fingerprint,
                                            String customerName, Map<String, Integer> quantities) {
        // Re-read inside the transaction in case a concurrent request committed first.
        Optional<IdempotencyRecord> existing =
                idempotencyRepository.find(IdempotencyService.CREATE_ORDER_SCOPE, idempotencyKey);
        if (existing.isPresent()) {
            return replay(existing.get(), fingerprint);
        }

        Map<String, CatalogItem> catalog = loadAndValidateCatalog(quantities);
        idempotencyRepository.claim(IdempotencyService.CREATE_ORDER_SCOPE, idempotencyKey,
                fingerprint, Instant.now(clock));

        PricingResult pricing = pricingService.price(quantities, catalog,
                menuRepository.findActiveOffers());

        long sequence = orderRepository.nextOrderSequence();
        String orderNumber = properties.getOrderNumber().getPrefix() + sequence;
        Instant createdAt = Instant.now(clock).truncatedTo(ChronoUnit.MILLIS);
        Order order = new Order(UUID.randomUUID(), orderNumber, customerName,
                OrderStatus.PENDING_PAYMENT, properties.getCurrency(), pricing.lines(),
                pricing.subtotalMinor(), pricing.discountMinor(), pricing.totalMinor(),
                createdAt, null);

        orderRepository.insertOrder(order, sequence);
        orderRepository.insertLines(order.id(), order.lines());
        orderRepository.insertDiscounts(order.id(), pricing.discounts());

        String body = idempotencyService.toJson(order);
        idempotencyRepository.complete(IdempotencyService.CREATE_ORDER_SCOPE, idempotencyKey, 201, body);
        return new ApiResponse(201, body);
    }

    private Map<String, CatalogItem> loadAndValidateCatalog(Map<String, Integer> quantities) {
        Map<String, CatalogItem> catalog = new LinkedHashMap<>();
        for (CatalogItem item : menuRepository.findCatalogItems(quantities.keySet())) {
            catalog.put(item.id(), item);
        }
        for (Map.Entry<String, Integer> entry : quantities.entrySet()) {
            CatalogItem item = catalog.get(entry.getKey());
            if (item == null) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "UNKNOWN_ITEM",
                        "Item '" + entry.getKey() + "' does not exist.",
                        Map.of("itemId", entry.getKey()));
            }
            if (!item.active()) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "ITEM_UNAVAILABLE",
                        "Item '" + entry.getKey() + "' is not currently orderable.",
                        Map.of("itemId", entry.getKey()));
            }
            if (item.stock() < entry.getValue()) {
                throw new ApiException(HttpStatus.CONFLICT, "INSUFFICIENT_STOCK",
                        "Requested quantity is not available.");
            }
        }
        return catalog;
    }

    private String normalizeCustomerName(String rawName) {
        if (rawName == null) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_ERROR",
                    "customerName must not be blank.");
        }
        String customerName = rawName.trim();
        if (customerName.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_ERROR",
                    "customerName must not be blank.");
        }
        if (customerName.length() > 80) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_ERROR",
                    "customerName must be at most 80 characters.");
        }
        return customerName;
    }

    private Map<String, Integer> normalizeItems(CreateOrderRequest request) {
        if (request.items() == null || request.items().isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_ERROR",
                    "items must contain at least one line.");
        }
        Map<String, Integer> quantities = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        for (OrderItemRequest item : request.items()) {
            if (item == null || item.itemId() == null || item.itemId().isBlank()) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_ERROR",
                        "itemId must not be blank.");
            }
            if (item.quantity() == null || item.quantity() < 1 || item.quantity() > 20) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_ERROR",
                        "quantity must be between 1 and 20.");
            }
            if (!seen.add(item.itemId())) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "DUPLICATE_ITEM",
                        "Each itemId may appear only once in an order.",
                        Map.of("itemId", item.itemId()));
            }
            quantities.put(item.itemId(), item.quantity());
        }
        return quantities;
    }

    public Order getOrder(UUID orderId) {
        return orderRepository.findById(orderId).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order was not found."));
    }

    private ApiResponse replay(IdempotencyRecord record, String fingerprint) {
        CachedResponse cached = idempotencyService.replay(record, fingerprint);
        return new ApiResponse(cached.status(), cached.body());
    }
}
