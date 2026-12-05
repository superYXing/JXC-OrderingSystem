package org.linlinjava.litemall.core.jxc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.linlinjava.litemall.db.domain.LitemallAddress;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;

@Component
public class JxcBicycleRoute {
    private static final String MAP = "https://apis.map.qq.com";
    private static final String BAODI_ADCODE = "120115";
    private static final Set<String> URBAN_STREETS = Set.of("海滨街道", "宝平街道", "钰华街道");
    private static final String HAIBIN_POINT = "39.731051,117.325968";
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final ObjectMapper json = new ObjectMapper();
    private final String key;
    private final String shopPoint;
    private final JxcShopPolicy shopPolicy;

    public JxcBicycleRoute(@Value("${jxc.map.key:}") String key,
                           @Value("${jxc.map.shop-point:}") String shopPoint,
                           JxcShopPolicy shopPolicy) {
        this.key = key;
        this.shopPoint = shopPoint;
        this.shopPolicy = shopPolicy;
    }

    public record Quote(int distanceMeters, int freightFen) {}

    public Quote quote(LitemallAddress address, String storeCode) {
        String origin = JxcStores.HAIBIN.equals(storeCode) ? HAIBIN_POINT : shopPoint;
        if (!validPoint(origin)) {
            throw new JxcSubmitException(JxcOrderCode.MOCK_DELIVERY_DISABLED, "门店定位暂不可用，可改为到店自取");
        }
        String destination = requireUrbanDestination(address);
        JsonNode distance = request("/ws/direction/v1/bicycling/?from=" + enc(origin)
                + "&to=" + enc(destination)).path("routes").path(0).path("distance");
        if (!distance.isIntegralNumber() || !distance.canConvertToInt() || distance.intValue() < 0) {
            throw unavailable("暂未找到有效骑行路线");
        }
        int meters = distance.intValue();
        return new Quote(meters, priceForMeters(meters, shopPolicy.delivery()));
    }

    String requireUrbanDestination(LitemallAddress address) {
        if (address.getLatitude() == null || address.getLongitude() == null) {
            throw unavailable("请在管理地址中为收货地址选择地图位置");
        }
        if (key.isBlank()) {
            throw new JxcSubmitException(JxcOrderCode.MOCK_DELIVERY_DISABLED, "骑行报价暂不可用，可改为到店自取");
        }
        String destination = address.getLatitude().toPlainString() + "," + address.getLongitude().toPlainString();
        if (!validPoint(destination)) throw unavailable("收货位置无效，请重新选址");
        JsonNode location = request("/ws/geocoder/v1/?location=" + enc(destination));
        if (!inUrbanBaodi(location)) throw unavailable("该收货位置不在宝坻城区配送范围内");

        return destination;
    }

    static boolean inUrbanBaodi(JsonNode location) {
        return BAODI_ADCODE.equals(location.path("ad_info").path("adcode").asText())
                && URBAN_STREETS.contains(location.path("address_reference").path("town").path("title").asText());
    }

    static int priceForMeters(int distance, JxcShopPolicy.Delivery settings) {
        long extraMeters = Math.max(0L, (long) distance - settings.includedMeters());
        long fee = settings.baseFeeFen() + ((extraMeters + 999) / 1_000) * settings.perKmFen();
        if (fee > Integer.MAX_VALUE) throw unavailable("配送费超出报价上限，请联系门店");
        return (int) fee;
    }

    private JsonNode request(String path) {
        try {
            var request = HttpRequest.newBuilder(URI.create(MAP + path + "&key=" + enc(key)))
                    .timeout(Duration.ofSeconds(5)).GET().build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) throw unavailable("地图报价暂不可用，请重试或改为到店自取");
            JsonNode body = json.readTree(response.body());
            int status = body == null ? -1 : body.path("status").asInt(-1);
            if (status == 0) return body.path("result");
            if (status == 199) {
                throw new JxcSubmitException(JxcOrderCode.MOCK_DELIVERY_DISABLED,
                        "门店暂未开通骑行报价，可改为到店自取");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException ignored) {
            // 上游错误响应可能携带请求参数，不记录。
        }
        throw unavailable("地图报价暂不可用，请重试或改为到店自取");
    }

    private static boolean validPoint(String value) {
        String[] parts = value.split(",", -1);
        if (parts.length != 2) return false;
        try {
            double latitude = Double.parseDouble(parts[0]);
            double longitude = Double.parseDouble(parts[1]);
            return Math.abs(latitude) <= 90 && Math.abs(longitude) <= 180 && latitude != 0 && longitude != 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static JxcSubmitException unavailable(String message) {
        return new JxcSubmitException(JxcOrderCode.DELIVERY_LOCATION_REQUIRED, message);
    }
}
