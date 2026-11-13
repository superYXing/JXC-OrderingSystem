package org.linlinjava.litemall.core.jxc.jobs;

import org.linlinjava.litemall.core.jxc.JxcPayService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 超时关单 worker：周期扫描到期未付款订单并关单释放库存。
 *
 * - 幂等：JxcPayService.closeExpiredOrders 内部以订单状态 CAS 保证
 *   每张订单只关一次、库存只释放一次；worker 多实例/重复触发安全。
 * - 可通过 jxc.pay.expiry-worker=false 关闭（测试直接调 service 方法）。
 * - 频率 30 秒，远小于 15 分钟付款期限，关单延迟最多一个周期。
 */
@Component
@ConditionalOnProperty(name = "jxc.pay.expiry-worker", havingValue = "true", matchIfMissing = true)
public class OrderExpiryWorker {

    private static final Logger logger = LoggerFactory.getLogger(OrderExpiryWorker.class);

    @Autowired
    private JxcPayService payService;

    @Scheduled(fixedDelay = 30_000, initialDelay = 20_000)
    public void closeExpiredOrders() {
        try {
            payService.closeExpiredOrders();
        } catch (Exception e) {
            logger.error("超时关单任务执行失败", e);
        }
    }
}
