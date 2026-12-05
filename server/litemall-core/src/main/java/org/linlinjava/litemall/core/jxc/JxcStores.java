package org.linlinjava.litemall.core.jxc;

import org.linlinjava.litemall.db.domain.JxcOrderSubmitRow;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Stable identifiers used by checkout, stored orders and receipt routing. */
@Component
public class JxcStores {
    public static final String ZHENGYUAN = "zhengyuan";
    public static final String HAIBIN = "haibin";

    private final boolean haibinEnabled;
    private final boolean feieEnabled;
    private final String primaryPrinter;
    private final String haibinPrinter;

    public JxcStores(@Value("${jxc.store.haibin-enabled:false}") boolean haibinEnabled,
                     @Value("${jxc.print.feie-enabled:false}") boolean feieEnabled,
                     @Value("${jxc.print.feie-sn:}") String primaryPrinter,
                     @Value("${jxc.print.feie-haibin-sn:}") String haibinPrinter) {
        this.haibinEnabled = haibinEnabled;
        this.feieEnabled = feieEnabled;
        this.primaryPrinter = primaryPrinter.trim();
        this.haibinPrinter = haibinPrinter.trim();
    }

    public boolean haibinPickupEnabled() {
        return haibinEnabled && (!feieEnabled
                || (!haibinPrinter.isEmpty() && !haibinPrinter.equals(primaryPrinter)));
    }

    public static String orderStore(JxcOrderSubmitRow row) {
        return row == null || row.getStoreCode() == null ? ZHENGYUAN : row.getStoreCode();
    }

    public static String storeName(String code) {
        return HAIBIN.equals(code) ? "海滨便民菜市场店" : "宝坻政远路店";
    }
}
