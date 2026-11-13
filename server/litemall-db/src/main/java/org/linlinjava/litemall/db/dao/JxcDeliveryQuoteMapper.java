package org.linlinjava.litemall.db.dao;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.linlinjava.litemall.db.domain.JxcDeliveryQuote;

import java.time.LocalDateTime;

/** 配送报价 mapper（R04）。不改 MyBatis 生成文件。 */
@Mapper
public interface JxcDeliveryQuoteMapper {

    int insert(JxcDeliveryQuote quote);

    JxcDeliveryQuote findById(@Param("id") String id);

    /** 用户最新一笔报价（任意状态）；结算只读展示用。 */
    JxcDeliveryQuote selectLatestValid(@Param("userId") Integer userId);

    /** 当前读（FOR UPDATE）：提交事务内重校验并转 USED 用。 */
    JxcDeliveryQuote findByIdForUpdate(@Param("id") String id);

    /** 提交事务内重校验通过后转 USED；CAS 语义，仅 VALID→VALID 行受影响。 */
    int markUsed(@Param("id") String id, @Param("updatedAt") LocalDateTime updatedAt);

    int markStatus(@Param("id") String id, @Param("status") String status,
                   @Param("updatedAt") LocalDateTime updatedAt);

    /** 将该用户某地址/购物车指纹下的旧 VALID 报价作废（同指纹重新报价时）。 */
    int expireValidByFingerprint(@Param("userId") Integer userId,
                                 @Param("addressFingerprint") String addressFingerprint,
                                 @Param("cartFingerprint") String cartFingerprint,
                                 @Param("updatedAt") LocalDateTime updatedAt);
}
