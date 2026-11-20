package org.linlinjava.litemall.core.jxc.jobs;

import org.linlinjava.litemall.core.jxc.notify.NotifyGateway;
import org.linlinjava.litemall.core.jxc.notify.NotifyUnknownException;
import org.linlinjava.litemall.core.jxc.print.PrintGateway;
import org.linlinjava.litemall.core.jxc.print.PrintResultUnknownException;
import org.linlinjava.litemall.db.dao.JxcFulfillmentMapper;
import org.linlinjava.litemall.db.dao.JxcOutboxTaskMapper;
import org.linlinjava.litemall.db.domain.JxcOrderFulfillment;
import org.linlinjava.litemall.db.domain.JxcOutboxTask;
import org.linlinjava.litemall.db.domain.LitemallOrder;
import org.linlinjava.litemall.db.service.LitemallOrderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

/**
 * outbox 消费 worker：把 PENDING 任务经租约 CAS（PENDING→PROCESSING）后按类型分发。
 *
 * - PRINT:* 交给打印网关；NOTIFY:*（可以取餐提醒）交给通知网关，二者互不影响；
 * - 租约 CAS 保证多实例/重复触发只有一个消费者真正处理一个任务；
 * - NOTIFY 发送前复核订单仍为可取餐（已退款/已取消/已取餐则 SKIPPED，不打扰顾客）；
 * - 发送结果未知标 UNKNOWN 保留现场供排查，不按失败盲目重发；
 * - 通知失败只标 FAILED，不影响订单的备餐与取餐状态；
 * - jxc.outbox-worker=false 可关闭（测试直接调 processOnce）。
 */
@Component
@ConditionalOnProperty(name = "jxc.outbox-worker", havingValue = "true", matchIfMissing = true)
public class OutboxWorker {

    private static final Logger logger = LoggerFactory.getLogger(OutboxWorker.class);

    @Autowired
    private JxcOutboxTaskMapper outboxTaskMapper;
    @Autowired
    private PrintGateway printGateway;
    @Autowired
    private NotifyGateway notifyGateway;
    @Autowired
    private LitemallOrderService orderService;
    @Autowired
    private JxcFulfillmentMapper fulfillmentMapper;

    private Clock clock = Clock.systemDefaultZone();

    /** 订阅模板：未配置时正式发送保持关闭（与订阅登记的 notifyEnabled 同口径）。 */
    @Value("${jxc.notify.template-id:}")
    private String notifyTemplateId;

    /** 测试注入固定时钟。 */
    public void setClock(Clock clock) {
        this.clock = clock;
    }

    @Scheduled(fixedDelay = 5_000, initialDelay = 10_000)
    public void scheduledRun() {
        try {
            processOnce();
            querySubmittedPrints();
        } catch (Exception e) {
            logger.error("outbox 消费任务执行失败", e);
        }
    }

    /** 消费一批 PENDING 任务，返回实际处理的条数（供测试与手动触发）。 */
    public int processOnce() {
        LocalDateTime now = LocalDateTime.now(clock);
        outboxTaskMapper.expirePrintLeases(now.minusMinutes(2), now);
        List<JxcOutboxTask> tasks = outboxTaskMapper.selectPending(printGateway.canQuery() ? 5 : 20);
        int processed = 0;
        for (JxcOutboxTask task : tasks) {
            now = LocalDateTime.now(clock);
            int leased = outboxTaskMapper.lease(task.getId(), now);
            if (leased == 0) {
                continue; // 被其它 worker 抢走
            }
            try {
                if (task.getTaskType() != null && task.getTaskType().startsWith("NOTIFY:")) {
                    handleNotify(task, now);
                } else if (task.getTaskType() != null && task.getTaskType().startsWith("PRINT:")) {
                    handlePrint(task);
                } else {
                    outboxTaskMapper.markFailed(task.getId(), "不支持的任务类型", now);
                }
            } catch (PrintResultUnknownException e) {
                outboxTaskMapper.markUnknown(task.getId(), e.getMessage(), LocalDateTime.now(clock));
            } catch (Exception e) {
                logger.error("outbox 任务处理失败 id=" + task.getId(), e);
                outboxTaskMapper.markFailed(task.getId(), String.valueOf(e.getMessage()), now);
            }
            processed++;
        }
        return processed;
    }

    private void handlePrint(JxcOutboxTask task) {
        var submission = printGateway.print(task);
        LocalDateTime now = LocalDateTime.now(clock);
        if (submission.providerOrderId() == null) {
            outboxTaskMapper.markDone(task.getId(), submission.note(), now);
        } else {
            try {
                outboxTaskMapper.markPrintSubmitted(task.getId(), submission.providerOrderId(), now);
            } catch (RuntimeException e) {
                throw new PrintResultUnknownException("飞鹅应答未成功保存，需核对设备");
            }
        }
    }

    public void querySubmittedPrints() {
        if (!printGateway.canQuery()) {
            return;
        }
        for (JxcOutboxTask task : outboxTaskMapper.selectPrintsToQuery(LocalDateTime.now(clock).minusSeconds(10))) {
            boolean printed = false;
            try {
                printed = printGateway.isPrinted(task.getProviderOrderId());
            } catch (RuntimeException e) {
                logger.warn("暂时无法核对飞鹅任务 id={}", task.getId());
            }
            outboxTaskMapper.recordPrintQuery(task.getId(), printed, LocalDateTime.now(clock));
        }
    }

    /** 可以取餐提醒：发送前复核订单仍为可取餐；结果未知保留 UNKNOWN，不盲目重发。 */
    private void handleNotify(JxcOutboxTask task, LocalDateTime now) {
        LitemallOrder order = orderService.findById(task.getOrderId());
        JxcOrderFulfillment fulfillment = fulfillmentMapper.selectByOrderId(task.getOrderId());
        boolean stillReady = order != null
                && order.getOrderStatus() != null && order.getOrderStatus() == 201
                && fulfillment != null && "READY".equals(fulfillment.getState());
        if (!stillReady) {
            // 退款取消 / 已取餐 / 已关单：跳过发送，不打扰顾客
            outboxTaskMapper.markDone(task.getId(), "SKIPPED:订单已不在可取餐状态", now);
            return;
        }
        if (notifyTemplateId == null || notifyTemplateId.trim().isEmpty()) {
            outboxTaskMapper.markDone(task.getId(), "SKIPPED:通知模板未配置，正式发送保持关闭", now);
            return;
        }
        if (notifyGateway == null || !notifyGateway.available()) {
            outboxTaskMapper.markDone(task.getId(), "SKIPPED:通知渠道未配置，正式发送保持关闭", now);
            return;
        }
        try {
            String note = notifyGateway.send(task);
            outboxTaskMapper.markDone(task.getId(), note, now);
        } catch (NotifyUnknownException e) {
            logger.warn("取餐提醒发送结果未知 taskId=" + task.getId() + " note=" + e.getMessage());
            outboxTaskMapper.markUnknown(task.getId(), String.valueOf(e.getMessage()), now);
        }
    }
}
