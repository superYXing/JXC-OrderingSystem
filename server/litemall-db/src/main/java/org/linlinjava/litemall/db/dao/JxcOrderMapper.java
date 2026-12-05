package org.linlinjava.litemall.db.dao;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.linlinjava.litemall.db.domain.JxcGoodsSaleRow;
import org.linlinjava.litemall.db.domain.JxcOrderSubmitRow;
import org.linlinjava.litemall.db.domain.JxcSkuSaleRow;
import org.linlinjava.litemall.db.domain.LitemallOrder;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 下单相关自定义 SQL：SKU 行锁、幂等记录、订单快照列回填。
 *
 * 不修改 MyBatis 生成文件；表结构见 sql/jxc/V004__order_snapshot_submit.sql。
 */
@Mapper
public interface JxcOrderMapper {

    /**
     * 锁定 SKU 行并返回当前库存；SKU 不存在或已删除返回 null。
     * 调用方必须按 skuId 升序加锁，避免不同事务加锁顺序不一致导致死锁。
     */
    Integer lockSkuNumber(@Param("skuId") Integer skuId);

    /**
     * R09：锁定商品行并当前读回成交校验所需列（归属/上下架/快照字段）。
     * 商品不存在返回 null。调用方必须按 goodsId 升序加锁。
     * 锁顺序与后台编辑一致：guard → goods → SKU；下单不取 guard，只按 goods → SKU。
     */
    JxcGoodsSaleRow lockGoodsForSale(@Param("goodsId") Integer goodsId);

    /**
     * R09：锁定 SKU 行并当前读回价格/库存/归属/删除标记。
     * SKU 不存在返回 null。调用方必须按 skuId 升序加锁，且先锁其所属商品行。
     */
    JxcSkuSaleRow lockSkuForSale(@Param("skuId") Integer skuId);

    /**
     * 按用户 + submitKey 查幂等记录；没有返回 null。
     */
    JxcOrderSubmitRow selectSubmit(@Param("userId") Integer userId, @Param("submitKey") String submitKey);

    /**
     * 当前读（FOR UPDATE）查幂等记录，用于唯一键冲突后回查认领方的已提交行；
     * 普通一致性读可能受事务快照影响看不到刚提交的行（R01 缺陷根因之一）。
     */
    JxcOrderSubmitRow selectSubmitForUpdate(@Param("userId") Integer userId, @Param("submitKey") String submitKey);

    /**
     * 写入幂等记录；唯一键冲突会抛异常，由调用方转为 9020。
     */
    int insertSubmit(JxcOrderSubmitRow row);

    /** 按订单读回幂等认领行（接单时取下单模式）。 */
    JxcOrderSubmitRow selectSubmitByOrderId(@Param("orderId") Integer orderId);

    List<LitemallOrder> selectCustomerOrdersByMode(@Param("userId") Integer userId,
                                                  @Param("statuses") List<Short> statuses,
                                                  @Param("mode") String mode,
                                                  @Param("sort") String sort,
                                                  @Param("direction") String direction);

    /**
     * 认领行回填订单号与订单编号（认领与写单同事务，提交后对外可见）。
     */
    int updateSubmitOrder(@Param("id") Integer id,
                          @Param("orderId") Integer orderId,
                          @Param("orderSn") String orderSn);

    /**
     * 回填订单的价格快照列（生成 mapper 不认识新增列）。
     */
    int updateOrderSnapshot(@Param("orderId") Integer orderId,
                            @Param("priceType") String priceType,
                            @Param("listAmount") BigDecimal listAmount,
                            @Param("memberDiscount") BigDecimal memberDiscount);

    /**
     * 回填订单商品的价格快照列。
     */
    int updateOrderGoodsSnapshot(@Param("orderGoodsId") Integer orderGoodsId,
                                 @Param("priceType") String priceType,
                                 @Param("listPrice") BigDecimal listPrice);

    // -------------------------------------------------------------- O4 取消/退款状态 CAS

    /** 订单行锁（写操作统一先锁 order，再锁 fulfillment/payment）。 */
    Integer lockOrder(@Param("orderId") Integer orderId);

    String selectSubmittedMode(@Param("orderId") Integer orderId);

    java.util.List<Integer> findPaidForCompletion(@Param("cutoff") LocalDateTime cutoff);

    int markPaidAutoCompleted(@Param("orderId") Integer orderId, @Param("cutoff") LocalDateTime cutoff,
                              @Param("now") LocalDateTime now);

    java.math.BigDecimal selectMemberDiscount(@Param("orderId") Integer orderId);

    LocalDateTime selectAutoRefundUntil(@Param("orderId") Integer orderId);

    int saveAutoRefundUntil(@Param("orderId") Integer orderId, @Param("until") LocalDateTime until);

    boolean isRefundReviewPending(@Param("orderId") Integer orderId);

    int setRefundReviewPending(@Param("orderId") Integer orderId, @Param("pending") boolean pending);

    /** 未付款顾客取消 CAS：101 → 102。库存释放由服务层在同一事务执行一次。 */
    int markCustomerCancelUnpaid(@Param("orderId") Integer orderId,
                                 @Param("endTime") LocalDateTime endTime);

    /** 已付款顾客取消/店主拒单 CAS：201 → 202（退款处理中）。 */
    int markRefundReviewing(@Param("orderId") Integer orderId,
                            @Param("endTime") LocalDateTime endTime);

    /** 退款到账 CAS：202 → 203（全额到账）。 */
    int markRefundCompleted(@Param("orderId") Integer orderId,
                            @Param("endTime") LocalDateTime endTime);

    /** 审核驳回 CAS：202 → 201（订单恢复已付款）。 */
    int markRefundRejected(@Param("orderId") Integer orderId,
                           @Param("endTime") LocalDateTime endTime);

    // -------------------------------------------------------------- O2 付款期限与状态 CAS

    /**
     * 固化订单的付款截止时间（创建时按当时政策写入，此后一律读该值）。
     */
    int updatePayDeadline(@Param("orderId") Integer orderId,
                          @Param("payDeadline") LocalDateTime payDeadline);

    /**
     * 读单个订单的付款截止时间；未固化返回 null。
     */
    LocalDateTime selectPayDeadline(@Param("orderId") Integer orderId);

    /**
     * 批量读订单截止时间（列表 VO 用）；每行含 id 与 payDeadline。
     */
    List<Map<String, Object>> selectPayDeadlines(@Param("ids") List<Integer> ids);

    /**
     * 付款确认 CAS：仅当订单仍为未付款（101）且未过截止时间时推进到 201。
     * 与超时关单竞争时双方条件更新同一行，只有一方影响 1 行。
     * pay_deadline 为 NULL 的历史单视为不受期限限制（可付款，不参与自动关单）。
     */
    int markPaid(@Param("orderId") Integer orderId,
                 @Param("payTime") LocalDateTime payTime,
                 @Param("now") LocalDateTime now);

    /**
     * 超时关单 CAS：仅当订单仍为未付款（101）且截止时间已过时推进到 103。
     * pay_deadline 为 NULL 的订单永不自动关单（避免误关历史单）。
     */
    int markAutoCancel(@Param("orderId") Integer orderId,
                       @Param("endTime") LocalDateTime endTime,
                       @Param("now") LocalDateTime now);

    /**
     * 到期未付款的订单 id（截止时间已过且仍未付款）。
     */
    List<Integer> selectExpiredOrderIds(@Param("now") LocalDateTime now, @Param("afterId") int afterId,
                                        @Param("limit") int limit);

    Integer lockExpiredOrder(@Param("orderId") Integer orderId, @Param("now") LocalDateTime now);

    // -------------------------------------------------------------- O3 自取履约状态 CAS

    /**
     * 顾客确认取餐 CAS：仅已付款（201）→ 401（自取完成）。
     * 与履约表 READY→PICKED_UP 在同一事务，构成取餐完成的两组 CAS。
     */
    int markPickupConfirmed(@Param("orderId") Integer orderId, @Param("endTime") LocalDateTime endTime);

    /**
     * 店主补记取餐 CAS：仅已付款（201）→ 402（管理员确认完成）。
     */
    int markPickupAdminDone(@Param("orderId") Integer orderId, @Param("endTime") LocalDateTime endTime);
}
