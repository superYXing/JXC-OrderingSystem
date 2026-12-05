package org.linlinjava.litemall.core.jxc;

import org.junit.jupiter.api.Test;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.linlinjava.litemall.db.domain.LitemallAddress;
import org.linlinjava.litemall.db.service.LitemallSystemConfigService;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class JxcBicycleRouteTest {
    @Test
    void pricesTheRidingDistanceWithTheConfiguredRates() {
        var policy = new JxcShopPolicy("09:30", "18:00", new BigDecimal("6.80"), 5);
        ReflectionTestUtils.setField(policy, "config", mock(LitemallSystemConfigService.class));
        var defaults = policy.delivery();
        assertEquals(800, JxcBicycleRoute.priceForMeters(2_000, defaults));
        assertEquals(900, JxcBicycleRoute.priceForMeters(2_001, defaults));
        assertEquals(900, JxcBicycleRoute.priceForMeters(3_000, defaults));
        assertEquals(1_000, JxcBicycleRoute.priceForMeters(3_100, defaults));
        assertEquals(2_700, JxcBicycleRoute.priceForMeters(20_001, defaults));

        var custom = new JxcShopPolicy.Delivery(4_000, 1_500, 650, 125);
        assertEquals(650, JxcBicycleRoute.priceForMeters(1_500, custom));
        assertEquals(775, JxcBicycleRoute.priceForMeters(1_501, custom));
        assertEquals(775, JxcBicycleRoute.priceForMeters(2_500, custom));
        assertEquals(900, JxcBicycleRoute.priceForMeters(2_501, custom));
    }

    @Test
    void checksTheSelectedPointsDistrictAndStreet() throws Exception {
        String result = """
                {"ad_info":{"adcode":"%s"},"address_reference":{"town":{"title":"%s"}}}
                """;
        var json = new ObjectMapper();
        assertTrue(JxcBicycleRoute.inUrbanBaodi(json.readTree(result.formatted("120115", "海滨街道"))));
        assertTrue(JxcBicycleRoute.inUrbanBaodi(json.readTree(result.formatted("120115", "宝平街道"))));
        assertTrue(JxcBicycleRoute.inUrbanBaodi(json.readTree(result.formatted("120115", "钰华街道"))));
        assertFalse(JxcBicycleRoute.inUrbanBaodi(json.readTree(result.formatted("120115", "周良街道"))));
        assertFalse(JxcBicycleRoute.inUrbanBaodi(json.readTree(result.formatted("120118", "海滨街道"))));
        assertFalse(JxcBicycleRoute.inUrbanBaodi(json.readTree("{}")));
    }

    @Test
    void requiresASelectedPointAndConfiguredMapService() {
        var routes = new JxcBicycleRoute("", "39.701217,117.294094", null);
        var address = new LitemallAddress();
        assertTrue(assertThrows(JxcSubmitException.class, () -> routes.quote(address, JxcStores.HAIBIN))
                .getMessage().contains("选择地图位置"));
        address.setLatitude(new BigDecimal("39.731051"));
        address.setLongitude(new BigDecimal("117.325968"));
        assertEquals(JxcOrderCode.MOCK_DELIVERY_DISABLED,
                assertThrows(JxcSubmitException.class, () -> routes.quote(address, JxcStores.HAIBIN)).getErrno());
    }
}
