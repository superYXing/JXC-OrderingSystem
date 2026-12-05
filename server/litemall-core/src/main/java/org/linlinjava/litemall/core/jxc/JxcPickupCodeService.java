package org.linlinjava.litemall.core.jxc;

import org.linlinjava.litemall.db.dao.JxcPickupCodeMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Locale;

@Service
public class JxcPickupCodeService {
    public static final ZoneId STORE_ZONE = ZoneId.of("Asia/Shanghai");
    private static final int DAILY_LIMIT = 9999;

    private final JxcPickupCodeMapper mapper;

    public JxcPickupCodeService(JxcPickupCodeMapper mapper) {
        this.mapper = mapper;
    }

    /** 调用方持有订单行锁。日流水和订单号码与本次付款、接单或转换一同提交。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public String allocate(int orderId, LocalDate date) {
        String existing = mapper.selectCode(orderId);
        if (existing != null) {
            return existing;
        }
        mapper.createDay(date);
        int lastNumber = mapper.lockDay(date);
        for (int number = lastNumber + 1; number <= DAILY_LIMIT; number++) {
            String code = String.format(Locale.ROOT, "%02d%04d", date.getDayOfMonth(), number);
            if (!mapper.hasLegacyCode(code, date.atStartOfDay(), date.plusDays(1).atStartOfDay())) {
                mapper.saveNumber(date, number);
                mapper.insertCode(orderId, date, code);
                return code;
            }
        }
        return null;
    }
}
