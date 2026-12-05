package org.linlinjava.litemall.core.jxc.jobs;

import org.linlinjava.litemall.core.jxc.JxcFulfillmentService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "jxc.order.revised-flow", havingValue = "true")
public class OrderCompletionWorker {
    private final JxcFulfillmentService fulfillment;

    public OrderCompletionWorker(JxcFulfillmentService fulfillment) {
        this.fulfillment = fulfillment;
    }

    @Scheduled(fixedDelay = 30_000, initialDelay = 20_000)
    public void completePaidOrders() {
        fulfillment.completeExpiredPaidOrders();
    }
}
