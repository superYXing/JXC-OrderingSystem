package org.linlinjava.litemall.core.jxc;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.List;

/**
 * 本地开发登录兜底。
 *
 * <p>问题：`/wx/auth/login_by_weixin` 必须用 code 调微信接口换 openid，而这一步需要真实 AppSecret。
 * 没有凭据时，开发者工具里的模拟器永远拿不到 token，加购、下单、会员激活全部无法联调。</p>
 *
 * <p>做法：提供一个**默认关闭**的开关。开启后，微信接口不可用时改用固定 openid 建立本地账号，
 * 让开发环境能跑通完整链路。约束有四条：</p>
 * <ul>
 *   <li>默认关闭：只有 {@code application-local.yml} 显式打开才生效，生产不配置就永远走原逻辑。</li>
 *   <li>身份固定，不用 code 派生：wx.login 每次返回的 code 都不同，用 code 做 openid 会每次新建用户，
 *       购物车和订单会散落在不同账号上。</li>
 *   <li>不改入参校验：缺 userInfo 仍然按参数错误拒绝，兜底不放宽任何校验。</li>
 *   <li>生产环境一票否决（登录隔离章节）：激活 profiles 含 cloud/prod/production 任一时，
 *       即使开关被误开也必须拒绝；local 与 cloud 混合激活同样拒绝。profile 否决优先于开关。</li>
 * </ul>
 */
@Component
public class JxcLocalLoginService {

    /** 开关，默认 false。 */
    public static final String ENABLED_KEY = "jxc.local-login.enabled";

    /** 本地账号使用的 openid，可用该键覆盖。 */
    public static final String OPEN_ID_KEY = "jxc.local-login.open-id";

    public static final String DEFAULT_OPEN_ID = "local_dev_openid";

    /** 必须同时激活这个 profile 才生效。 */
    public static final String REQUIRED_PROFILE = "local";

    /**
     * 生产/预发 profile：出现任一即无条件拒绝兜底登录。
     * cloud 是微信云托管运行 profile（application-cloud.yml）；prod/production 覆盖其他部署命名。
     */
    public static final List<String> PRODUCTION_PROFILES = List.of("cloud", "prod", "production");

    /** litemall_user.username 与 weixin_openid 都是 varchar(63)。 */
    private static final int MAX_OPEN_ID_LENGTH = 63;

    private final Environment environment;

    public JxcLocalLoginService(Environment environment) {
        this.environment = environment;
    }

    /**
     * 生效条件（全部满足才开启）：
     * 1. 配置显式打开；
     * 2. 激活 profiles 不含任何生产 profile（cloud/prod/production，混合激活一并拒绝）；
     * 3. 激活 profiles 含 local。
     *
     * <p>只判断配置项不够——配置有可能被复制到别的环境文件里。生产 profile 否决放在
     * 开关判断之前：即使开关为 true 且 local 被一并激活（local+cloud 混合），也必须拒绝。</p>
     *
     * <p>每次实时读取而不是构造时缓存：既方便测试覆盖配置，也允许运行期调整后立即生效。</p>
     */
    public boolean isEnabled() {
        List<String> activeProfiles = Arrays.asList(environment.getActiveProfiles());
        for (String productionProfile : PRODUCTION_PROFILES) {
            if (activeProfiles.contains(productionProfile)) {
                return false;
            }
        }
        if (!Boolean.TRUE.equals(environment.getProperty(ENABLED_KEY, Boolean.class, Boolean.FALSE))) {
            return false;
        }
        return activeProfiles.contains(REQUIRED_PROFILE);
    }

    /**
     * 返回兜底登录应使用的 openid；未开启时返回 {@code null}，调用方据此走失败分支。
     */
    public String resolvedOpenId() {
        if (!isEnabled()) {
            return null;
        }
        String configured = environment.getProperty(OPEN_ID_KEY, String.class, DEFAULT_OPEN_ID);
        String value = configured == null ? "" : configured.trim();
        if (value.isEmpty()) {
            value = DEFAULT_OPEN_ID;
        }
        return value.length() > MAX_OPEN_ID_LENGTH ? value.substring(0, MAX_OPEN_ID_LENGTH) : value;
    }
}
