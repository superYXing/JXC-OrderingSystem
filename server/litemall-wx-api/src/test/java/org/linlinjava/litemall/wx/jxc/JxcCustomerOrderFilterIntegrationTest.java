package org.linlinjava.litemall.wx.jxc;

import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.wx.Application;
import org.linlinjava.litemall.wx.web.WxOrderController;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest(classes = Application.class, properties = {
        "spring.datasource.druid.url=jdbc:mysql://127.0.0.1:13306/litemall?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&verifyServerCertificate=false&useSSL=false",
        "spring.datasource.druid.username=litemall",
        "spring.datasource.druid.password=litemall123456",
        "jxc.pay.expiry-worker=false"
})
@Transactional
class JxcCustomerOrderFilterIntegrationTest {
    @Autowired private JdbcTemplate jdbc;
    @Autowired private WxOrderController orders;

    @Test
    void filtersBeforePaginationAndUsesCurrentFulfillment() {
        int owner = -1049001;
        order(owner, null);
        int pickup = order(owner, "pickup");
        int delivery = order(owner, "delivery");
        int converted = order(owner, "delivery");
        order(-1049002, "pickup");
        jdbc.update("""
                insert into jxc_order_fulfillment (order_id, state, mode, created_at, updated_at)
                values (?, 'ACCEPTED', 'PICKUP', now(), now())
                """, converted);

        assertEquals(4L, total(list(owner, null, 1, 10, 0)));
        Map<?, ?> first = list(owner, "pickup", 1, 1, 0);
        assertEquals(2L, total(first));
        assertEquals(List.of(converted), ids(first));
        assertEquals(List.of(pickup), ids(list(owner, "pickup", 2, 1, 0)));
        assertEquals(List.of(delivery), ids(list(owner, "delivery", 1, 10, 0)));
        assertEquals(List.of(), ids(list(owner, "delivery", 1, 10, 2)));
        assertEquals(402, ((Map<?, ?>) orders.list(owner, 0, 1, 10, "invalid", "id", "desc")).get("errno"));
        assertEquals(501, ((Map<?, ?>) orders.list(null, 0, 1, 10, "pickup", "id", "desc")).get("errno"));
    }

    private int order(int userId, String mode) {
        String sn = "filter-" + UUID.randomUUID();
        jdbc.update("""
                insert into litemall_order (user_id, order_sn, order_status, consignee, mobile, address,
                    goods_price, freight_price, coupon_price, integral_price, groupon_price, order_price, actual_price)
                values (?, ?, 101, 'fixture', '', '', 10, 0, 0, 0, 0, 10, 10)
                """, userId, sn);
        int id = jdbc.queryForObject("select id from litemall_order where order_sn = ?", Integer.class, sn);
        if (mode != null) {
            jdbc.update("""
                    insert into jxc_order_submit (user_id, submit_key, request_hash, order_id, order_sn, mode, add_time)
                    values (?, ?, 'fixture', ?, ?, ?, now())
                    """, userId, sn, id, sn, mode);
        }
        return id;
    }

    private Map<?, ?> list(int userId, String mode, int page, int limit, int showType) {
        Map<?, ?> response = (Map<?, ?>) orders.list(userId, showType, page, limit, mode, "id", "desc");
        assertEquals(0, response.get("errno"));
        return (Map<?, ?>) response.get("data");
    }

    private static long total(Map<?, ?> data) {
        return ((Number) data.get("total")).longValue();
    }

    private static List<?> ids(Map<?, ?> data) {
        return ((List<?>) data.get("list")).stream().map(row -> ((Map<?, ?>) row).get("id")).toList();
    }
}
