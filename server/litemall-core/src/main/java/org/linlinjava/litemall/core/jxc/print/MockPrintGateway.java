package org.linlinjava.litemall.core.jxc.print;

import org.linlinjava.litemall.db.domain.JxcOutboxTask;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 本地 Mock 打印网关：只记录调用并返回成功，不产生真实打印。
 *
 * 契约：真实打印（飞鹅云）须在 I1 核验与受控测试证据满足后接入独立实现；
 * 在此之前，outbox 任务的消费结果一律标注 MOCK，不得记为真实打印完成。
 */
@Component
public class MockPrintGateway implements PrintGateway {

    private static final Logger logger = LoggerFactory.getLogger(MockPrintGateway.class);

    @Override
    public String print(JxcOutboxTask task) {
        logger.info("[MOCK_PRINT] businessKey=" + task.getBusinessKey()
                + " orderId=" + task.getOrderId() + " payload=" + task.getPayload());
        return "MOCK_PRINTED";
    }
}
