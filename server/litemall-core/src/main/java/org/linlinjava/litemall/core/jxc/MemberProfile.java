package org.linlinjava.litemall.core.jxc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 会员资料对外视图。
 *
 * 只暴露与折扣资格相关的字段：状态、来源、生效时间、到期日、备注、版本。
 * 折扣率为固定只读值 0.88（有效会员），非会员返回 null，客户端不能用它反推或覆盖。
 */
public class MemberProfile {

    /** 有效会员固定折扣率。 */
    public static final BigDecimal DISCOUNT_RATE = new BigDecimal("0.88");

    private final Integer userId;
    private final String status;
    private final String source;
    private final LocalDateTime activatedAt;
    private final LocalDate expiresOn;
    private final String note;
    private final Integer version;

    public MemberProfile(Integer userId, String status, String source, LocalDateTime activatedAt,
                         LocalDate expiresOn, String note, Integer version) {
        this.userId = userId;
        this.status = status;
        this.source = source;
        this.activatedAt = activatedAt;
        this.expiresOn = expiresOn;
        this.note = note;
        this.version = version;
    }

    public Integer getUserId() {
        return userId;
    }

    public String getStatus() {
        return status;
    }

    public String getSource() {
        return source;
    }

    public LocalDateTime getActivatedAt() {
        return activatedAt;
    }

    public LocalDate getExpiresOn() {
        return expiresOn;
    }

    public String getNote() {
        return note;
    }

    public Integer getVersion() {
        return version;
    }

    /** 是否享受会员价：只有 ACTIVE 且未到期才是。 */
    public boolean isMember() {
        return JxcMemberService.STATUS_ACTIVE.equals(status);
    }

    /** 有效会员返回 0.88，非会员返回 null。 */
    public BigDecimal getDiscountRate() {
        return isMember() ? DISCOUNT_RATE : null;
    }
}
