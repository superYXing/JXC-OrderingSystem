package org.linlinjava.litemall.wx.web;

import org.linlinjava.litemall.core.jxc.JxcMemberService;
import org.linlinjava.litemall.core.jxc.MemberActivationCommand;
import org.linlinjava.litemall.core.util.ResponseUtil;
import org.linlinjava.litemall.wx.annotation.LoginUser;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

/**
 * 小程序端会员接口。
 *
 * 用户身份只来自登录 token（X-Litemall-Token），请求体里没有 userId，
 * 也不接受 isMember/userLevel 之类的客户端标志；折扣资格由服务端按会员资料判断。
 */
@RestController
@RequestMapping("/wx/member")
public class WxMemberController {

    @Autowired
    private JxcMemberService memberService;

    @GetMapping("/profile")
    public Object profile(@LoginUser Integer userId) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }
        return memberService.profile(userId);
    }

    @PostMapping("/activate")
    public Object activate(@LoginUser Integer userId,
                           @RequestBody MemberActivationCommand command) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }
        if (command == null) {
            return ResponseUtil.badArgument();
        }
        return memberService.activateByCode(userId, command.getActivationCode(), command.getRequestId());
    }
}
