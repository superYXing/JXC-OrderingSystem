package org.linlinjava.litemall.wx.web;

import cn.binarywang.wx.miniapp.api.WxMaService;
import cn.binarywang.wx.miniapp.bean.WxMaJscode2SessionResult;
import cn.binarywang.wx.miniapp.bean.WxMaPhoneNumberInfo;
import me.chanjar.weixin.common.error.WxErrorException;
import org.linlinjava.litemall.core.util.RegexUtil;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.linlinjava.litemall.core.util.JacksonUtil;
import org.linlinjava.litemall.core.jxc.JxcLocalLoginService;
import org.linlinjava.litemall.core.util.ResponseUtil;
import org.linlinjava.litemall.db.domain.LitemallUser;
import org.linlinjava.litemall.db.service.CouponAssignService;
import org.linlinjava.litemall.db.service.LitemallUserService;
import org.linlinjava.litemall.wx.annotation.LoginUser;
import org.linlinjava.litemall.wx.dto.UserInfo;
import org.linlinjava.litemall.wx.dto.WxLoginInfo;
import org.linlinjava.litemall.wx.service.UserTokenManager;
import org.linlinjava.litemall.core.util.IpUtil;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.util.StringUtils;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

import static org.linlinjava.litemall.wx.annotation.support.LoginUserHandlerMethodArgumentResolver.LOGIN_TOKEN_KEY;
import static org.linlinjava.litemall.wx.util.WxResponseCode.AUTH_INVALID_ACCOUNT;

/**
 * 鉴权服务
 */
@RestController
@RequestMapping("/wx/auth")
@Validated
public class WxAuthController {
    private final Log logger = LogFactory.getLog(WxAuthController.class);

    @Autowired
    private LitemallUserService userService;

    @Autowired
    private WxMaService wxService;

    @Autowired
    private UserTokenManager tokens;

    @Autowired
    private CouponAssignService couponAssignService;

    /** 本地开发登录兜底：默认关闭，只在 application-local.yml 打开。 */
    @Autowired
    private JxcLocalLoginService localLoginService;

    /**
     * 微信登录
     *
     * @param wxLoginInfo 请求内容，{ code: xxx, userInfo: xxx }
     * @param request     请求对象
     * @return 登录结果
     */
    @PostMapping("login_by_weixin")
    public Object loginByWeixin(@RequestBody WxLoginInfo wxLoginInfo, HttpServletRequest request) {
        String code = wxLoginInfo.getCode();
        UserInfo userInfo = wxLoginInfo.getUserInfo();
        if (code == null || userInfo == null) {
            return ResponseUtil.badArgument();
        }

        String sessionKey = null;
        String openId = null;
        try {
            WxMaJscode2SessionResult result = this.wxService.getUserService().getSessionInfo(code);
            sessionKey = result.getSessionKey();
            openId = result.getOpenid();
        } catch (Exception e) {
            logger.warn("微信 code2session 失败");
        }

        boolean localFallback = false;
        if (sessionKey == null || openId == null) {
            // 本地开发兜底：默认关闭。开启后固定 openid，让开发者工具能跑通加购与下单。
            String localOpenId = localLoginService.resolvedOpenId();
            if (localOpenId == null) {
                return ResponseUtil.fail();
            }
            openId = localOpenId;
            sessionKey = "local-dev-session";
            localFallback = true;
            logger.warn("使用本地调试登录");
        }

        LitemallUser user = userService.queryByOid(openId);
        if (user == null) {
            user = new LitemallUser();
            user.setUsername(openId);
            user.setWeixinOpenid(openId);
            user.setAvatar(userInfo.getAvatarUrl());
            user.setNickname(userInfo.getNickName());
            user.setGender(userInfo.getGender());
            user.setUserLevel((byte) 0);
            user.setStatus((byte) 0);
            user.setLastLoginTime(LocalDateTime.now());
            user.setLastLoginIp(IpUtil.getIpAddr(request));
            user.setSessionKey(sessionKey);

            userService.add(user);

            // 新用户发送注册优惠券；本地调试账号不发，避免往优惠券表写无主数据
            if (!localFallback) {
                couponAssignService.assignForRegister(user.getId());
            }
        } else {
            if (!Byte.valueOf((byte) 0).equals(user.getStatus())) {
                return ResponseUtil.fail(AUTH_INVALID_ACCOUNT, "账号不可用");
            }
            LitemallUser loginUpdate = new LitemallUser();
            loginUpdate.setId(user.getId());
            loginUpdate.setLastLoginTime(LocalDateTime.now());
            loginUpdate.setLastLoginIp(IpUtil.getIpAddr(request));
            loginUpdate.setSessionKey(sessionKey);
            if (userService.updateById(loginUpdate) == 0) {
                return ResponseUtil.updatedDataFailed();
            }
        }

        // token
        String token = tokens.generateToken(user.getId());

        Map<Object, Object> result = new HashMap<Object, Object>();
        result.put("token", token);
        result.put("userInfo", userInfo);
        return ResponseUtil.ok(result);
    }


    /** 顾客更新自己的昵称、头像和性别。 */
    @PostMapping("profile")
    public Object profile(@LoginUser Integer userId, @RequestBody String body) {
        if(userId == null){
            return ResponseUtil.unlogin();
        }
        String avatar = JacksonUtil.parseString(body, "avatar");
        Byte gender = JacksonUtil.parseByte(body, "gender");
        String nickname = JacksonUtil.parseString(body, "nickname");

        LitemallUser user = new LitemallUser();
        user.setId(userId);
        if (!StringUtils.isEmpty(avatar)) {
            user.setAvatar(avatar);
        }
        if(gender != null){
            user.setGender(gender);
        }
        if(!StringUtils.isEmpty(nickname)){
            user.setNickname(nickname);
        }

        if (userService.updateById(user) == 0) {
            return ResponseUtil.updatedDataFailed();
        }

        return ResponseUtil.ok();
    }

    /**
     * 微信手机号码绑定
     *
     * @param userId
     * @param body
     * @return
     */
    @PostMapping("bindPhone")
    public Object bindPhone(@LoginUser Integer userId, @RequestBody String body) {
        if (userId == null) return ResponseUtil.unlogin();
        if (body == null) return ResponseUtil.badArgument();
        LitemallUser user = userService.findById(userId);
        if (user == null) return ResponseUtil.unlogin();

        String code = JacksonUtil.parseString(body, "code");
        String encryptedData = JacksonUtil.parseString(body, "encryptedData");
        String iv = JacksonUtil.parseString(body, "iv");
        boolean withCode = StringUtils.hasText(code);
        if (!withCode && (!StringUtils.hasText(encryptedData) || !StringUtils.hasText(iv)
                || !StringUtils.hasText(user.getSessionKey()))) {
            return ResponseUtil.badArgument();
        }

        WxMaPhoneNumberInfo phoneInfo;
        try {
            phoneInfo = withCode
                    ? wxService.getUserService().getPhoneNoInfo(code)
                    : wxService.getUserService().getPhoneNoInfo(user.getSessionKey(), encryptedData, iv);
        } catch (WxErrorException e) {
            int errorCode = e.getError() == null ? -1 : e.getError().getErrorCode();
            logger.warn("微信手机号接口拒绝请求 errcode=" + errorCode);
            return ResponseUtil.fail(502, errorCode == 40029 || errorCode == 40163
                    ? "手机号授权已失效，请重新点击授权" : "无法获取微信手机号，请手动输入");
        } catch (RuntimeException e) {
            logger.warn("微信手机号接口处理失败 type=" + e.getClass().getSimpleName());
            return ResponseUtil.fail(502, "无法获取微信手机号，请手动输入");
        }
        String phone = phoneInfo == null ? null : phoneInfo.getPurePhoneNumber();
        if (phone == null && phoneInfo != null) phone = phoneInfo.getPhoneNumber();
        if (phone == null || !RegexUtil.isMobileSimple(phone)) {
            return ResponseUtil.fail(502, "无法获取微信手机号，请手动输入");
        }

        String localOpenId = localLoginService.resolvedOpenId();
        if (localOpenId != null && localOpenId.equals(user.getWeixinOpenid())) {
            // 本地调试身份由多次会话共用，只向本次已授权请求回填手机号。
            return withCode ? ResponseUtil.ok(Map.of("mobile", phone)) : ResponseUtil.ok();
        }

        LitemallUser phoneUpdate = new LitemallUser();
        phoneUpdate.setId(userId);
        phoneUpdate.setMobile(phone);
        if (userService.updateById(phoneUpdate) == 0) return ResponseUtil.updatedDataFailed();
        return withCode ? ResponseUtil.ok(Map.of("mobile", phone)) : ResponseUtil.ok();
    }

    @PostMapping("logout")
    public Object logout(@LoginUser Integer userId, @RequestHeader(value = LOGIN_TOKEN_KEY, required = false) String token) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }
        tokens.revoke(token, userId);
        return ResponseUtil.ok();
    }

    @GetMapping("info")
    public Object info(@LoginUser Integer userId) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }

        LitemallUser user = userService.findById(userId);
        Map<Object, Object> data = new HashMap<Object, Object>();
        data.put("nickName", user.getNickname());
        data.put("avatar", user.getAvatar());
        data.put("gender", user.getGender());
        data.put("mobile", user.getMobile());

        return ResponseUtil.ok(data);
    }
}
