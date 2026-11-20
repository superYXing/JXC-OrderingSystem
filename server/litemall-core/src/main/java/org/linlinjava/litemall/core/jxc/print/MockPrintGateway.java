package org.linlinjava.litemall.core.jxc.print;

import org.linlinjava.litemall.db.domain.JxcOutboxTask;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 本地 Mock 打印网关：生成小票，记录渲染结果，不产生真实打印。
 *
 * 契约：真实打印（飞鹅云）须在 I1 核验与受控测试证据满足后接入独立实现；
 * 在此之前，outbox 任务的消费结果一律标注 MOCK，不得记为真实打印完成。
 */
@Component
@ConditionalOnProperty(name = "jxc.print.feie-enabled", havingValue = "false", matchIfMissing = true)
public class MockPrintGateway implements PrintGateway {

    private static final Logger logger = LoggerFactory.getLogger(MockPrintGateway.class);
    private final JxcReceiptRenderer renderer;

    public MockPrintGateway(JxcReceiptRenderer renderer) {
        this.renderer = renderer;
    }

    @Override
    public Submission print(JxcOutboxTask task) {
        long lineCount = renderer.render(task).lines().count();
        logger.info("[MOCK_PRINT] businessKey={} orderId={} lines={}", task.getBusinessKey(), task.getOrderId(), lineCount);
        return new Submission(null, "MOCK_PRINTED");
    }
}
