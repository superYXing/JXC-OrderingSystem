package org.linlinjava.litemall.admin.web;

import org.apache.shiro.authz.annotation.RequiresPermissions;
import org.linlinjava.litemall.core.jxc.print.JxcReceiptTemplates;
import org.linlinjava.litemall.core.util.ResponseUtil;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/admin/shop-settings/receipt-template")
public class AdminReceiptTemplateController {
    private final JxcReceiptTemplates templates;

    public AdminReceiptTemplateController(JxcReceiptTemplates templates) {
        this.templates = templates;
    }

    @GetMapping
    @RequiresPermissions("admin:shop-settings:read")
    public Object read(@RequestParam String mode) {
        try {
            return ResponseUtil.ok(Map.of("rows", templates.load(mode), "defaults", templates.defaults(mode)));
        } catch (IllegalArgumentException e) {
            return ResponseUtil.badArgumentValue();
        }
    }

    @PostMapping
    @RequiresPermissions("admin:shop-settings:save")
    public Object save(@RequestParam String mode, @RequestBody List<JxcReceiptTemplates.Row> rows) {
        try {
            templates.save(mode, rows);
            return ResponseUtil.ok();
        } catch (IllegalArgumentException e) {
            return ResponseUtil.fail(402, e.getMessage());
        }
    }
}
