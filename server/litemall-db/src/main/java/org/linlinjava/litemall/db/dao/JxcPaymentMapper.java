package org.linlinjava.litemall.db.dao;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.linlinjava.litemall.db.domain.JxcPayment;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 支付意图与回执相关自定义 SQL（手写，不改 MyBatis 生成文件）。
 * 表结构见 sql/jxc/V005__order_pay_deadline_payment.sql。
 */
@Mapper
public interface JxcPaymentMapper {

    int insert(JxcPayment payment);

    JxcPayment selectByPaySn(@Param("paySn") String paySn);

    /** 订单当前的有效支付意图（WAIT_PAY）；没有返回 null。 */
    JxcPayment selectWaitPayByOrder(@Param("orderId") Integer orderId);

    JxcPayment selectWechatByOrder(@Param("orderId") Integer orderId);

    JxcPayment selectByOrderAndId(@Param("orderId") Integer orderId, @Param("id") Integer id);

    int markWechatSuccess(@Param("id") Integer id, @Param("transactionId") String transactionId,
                          @Param("confirmedAt") LocalDateTime confirmedAt);

    /** 支付确认成功；返回影响行数。 */
    int markSuccess(@Param("id") Integer id,
                    @Param("requestId") String requestId,
                    @Param("confirmedAt") LocalDateTime confirmedAt);

    /** 意图作废（订单已关闭等）；仅在仍为 WAIT_PAY 时生效。 */
    int markClosed(@Param("id") Integer id, @Param("updatedAt") LocalDateTime updatedAt);

    /** 订单维度查询支付回执（对账/展示用）。 */
    List<Map<String, Object>> selectByOrder(@Param("orderId") Integer orderId);

    // ------------------------------------------------------------------ O4 退款预算

    /** 当前读锁单笔支付行；预算记账前调用（锁顺序：order → fulfillment → payment.id 升序）。 */
    JxcPayment selectByIdForUpdate(@Param("id") Integer id);

    /** 订单全部成功收款行（原款 + 补款），按 id 升序（预算分配顺序）。 */
    List<JxcPayment> selectSuccessByOrder(@Param("orderId") Integer orderId);

    /** 订单的补款收款行（purpose=TOPUP）。 */
    List<JxcPayment> selectSuccessTopupsByOrder(@Param("orderId") Integer orderId);

    /** 预算占用 CAS：可退余额 = paid_fen - refund_reserved_fen - refunded_fen 必须足够。 */
    int reserveRefund(@Param("id") Integer id,
                      @Param("amountFen") Integer amountFen,
                      @Param("updatedAt") LocalDateTime updatedAt);

    /** 回执 SUCCESS：占用转已退。 */
    int commitRefund(@Param("id") Integer id,
                     @Param("amountFen") Integer amountFen,
                     @Param("updatedAt") LocalDateTime updatedAt);

    /** 回执 FAILED / 确认失败：释放占用。 */
    int releaseRefund(@Param("id") Integer id,
                      @Param("amountFen") Integer amountFen,
                      @Param("updatedAt") LocalDateTime updatedAt);
}
