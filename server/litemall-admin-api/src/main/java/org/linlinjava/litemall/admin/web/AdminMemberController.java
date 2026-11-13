package org.linlinjava.litemall.admin.web;

import org.apache.shiro.SecurityUtils;
import org.apache.shiro.authz.annotation.RequiresPermissions;
import org.linlinjava.litemall.admin.annotation.RequiresPermissionsDesc;
import org.linlinjava.litemall.core.jxc.JxcMemberService;
import org.linlinjava.litemall.core.jxc.MemberCommand;
import org.linlinjava.litemall.core.util.ResponseUtil;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import jakarta.validation.constraints.NotNull;

/**
 * 后台会员管理。
 *
 * 只有店主角色分配 admin:member:*（店员不分配，服务端由 Shiro 拦截返回 506）。
 * 开通必须选择已存在的微信用户，不凭手机号造身份；停用/恢复/修改都带版本号防覆盖。
 * 这里没有“到店核验会员”的入口（已确认删除该功能）。
 */
@RestController
@RequestMapping("/admin/member")
@Validated
public class AdminMemberController {

    @Autowired
    private JxcMemberService memberService;

    @RequiresPermissions("admin:member:list")
    @RequiresPermissionsDesc(menu = {"会员管理", "会员列表"}, button = "查询")
    @GetMapping("/list")
    public Object list(String query, String status, Integer page, Integer limit) {
        return memberService.list(query, status, page, limit);
    }

    @RequiresPermissions("admin:member:read")
    @RequiresPermissionsDesc(menu = {"会员管理", "会员列表"}, button = "详情")
    @GetMapping("/detail")
    public Object detail(@NotNull Integer userId) {
        return memberService.detail(userId);
    }

    @RequiresPermissions("admin:member:write")
    @RequiresPermissionsDesc(menu = {"会员管理", "会员列表"}, button = "开通")
    @PostMapping("/activate")
    public Object activate(@RequestBody MemberCommand command) {
        return memberService.activateByAdmin(command.getUserId(), command.getExpiresOn(),
                command.getRequestId(), currentOperator(), command.getNote());
    }

    @RequiresPermissions("admin:member:write")
    @RequiresPermissionsDesc(menu = {"会员管理", "会员列表"}, button = "停用")
    @PostMapping("/disable")
    public Object disable(@RequestBody MemberCommand command) {
        return memberService.disable(command.getUserId(), command.getVersion(),
                command.getRequestId(), currentOperator(), command.getNote());
    }

    @RequiresPermissions("admin:member:write")
    @RequiresPermissionsDesc(menu = {"会员管理", "会员列表"}, button = "恢复")
    @PostMapping("/restore")
    public Object restore(@RequestBody MemberCommand command) {
        return memberService.restore(command.getUserId(), command.getVersion(), command.getExpiresOn(),
                command.getRequestId(), currentOperator());
    }

    @RequiresPermissions("admin:member:write")
    @RequiresPermissionsDesc(menu = {"会员管理", "会员列表"}, button = "编辑")
    @PostMapping("/update")
    public Object update(@RequestBody MemberCommand command) {
        return memberService.update(command.getUserId(), command.getVersion(), command.getExpiresOn(),
                command.getNote(), command.getRequestId(), currentOperator());
    }

    /**
     * 操作者用户名，用于审计。后台请求一定带 Shiro 会话；取不到时留空而不是伪造。
     */
    private String currentOperator() {
        try {
            Object principal = SecurityUtils.getSubject().getPrincipal();
            if (principal == null) {
                return null;
            }
            String name = principal.toString();
            return name.length() > 64 ? name.substring(0, 64) : name;
        } catch (Exception e) {
            return null;
        }
    }
}
