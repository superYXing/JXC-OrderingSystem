package org.linlinjava.litemall.core.jxc;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 购物车及订单规格快照中保存的免费加工服务。 */
public final class JxcCartOptions {
    public static final String CHILI_GOODS_SN = "JXC-COND-CHILI";
    public static final int CHILI_LIMIT = 5;
    private static final String CUT = "切开：是";
    private static final String UNCUT = "切开：否";

    private JxcCartOptions() {
    }

    public static boolean isChili(String goodsSn) {
        return CHILI_GOODS_SN.equals(goodsSn);
    }

    public static boolean allowsCut(String goodsSn, Boolean enabled) {
        return !isChili(goodsSn) && Boolean.TRUE.equals(enabled);
    }

    public static String[] withoutCutOption(String[] specifications) {
        if (specifications == null || cutRequested(specifications) == null) return specifications;
        return Arrays.stream(specifications).filter(spec -> !isCutLabel(spec)).toArray(String[]::new);
    }

    public static boolean isCutLabel(String spec) {
        return CUT.equals(spec) || UNCUT.equals(spec);
    }

    public static Boolean cutRequested(String[] specifications) {
        if (specifications != null) {
            for (String spec : specifications) {
                if (isCutLabel(spec)) return CUT.equals(spec);
            }
        }
        return null;
    }

    public static String[] withCutOption(String[] specifications, Boolean requested) {
        if (requested == null) return specifications;
        List<String> snapshot = new ArrayList<>();
        if (specifications != null) snapshot.addAll(Arrays.asList(specifications));
        snapshot.add(requested ? CUT : UNCUT);
        return snapshot.toArray(String[]::new);
    }

    public static String seasoningError(int chiliQuantity, boolean hasPaidGoods) {
        if (chiliQuantity > CHILI_LIMIT) return "辣椒面每单最多 5 包";
        if (chiliQuantity > 0 && !hasPaidGoods) return "辣椒面为随单赠送，请先选购商品";
        return null;
    }
}
