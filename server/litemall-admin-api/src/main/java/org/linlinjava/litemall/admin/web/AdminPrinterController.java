package org.linlinjava.litemall.admin.web;

import org.apache.shiro.authz.annotation.RequiresPermissions;
import org.linlinjava.litemall.core.jxc.print.FeieyunPrintGateway;
import org.linlinjava.litemall.core.jxc.print.JxcReceiptRenderer;
import org.linlinjava.litemall.core.jxc.print.PrintResultUnknownException;
import org.linlinjava.litemall.core.util.ResponseUtil;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/admin/shop-settings/printer")
public class AdminPrinterController {
    private final ObjectProvider<FeieyunPrintGateway> printers;
    private final FeieyunPrintGateway statusOnly;

    public AdminPrinterController(ObjectProvider<FeieyunPrintGateway> printers, JxcReceiptRenderer renderer,
                                  @Value("${jxc.print.feie-enabled:false}") boolean printingEnabled,
                                  @Value("${jxc.print.feie-user:}") String user,
                                  @Value("${jxc.print.feie-ukey:}") String ukey,
                                  @Value("${jxc.print.feie-sn:}") String printerSn) {
        this.printers = printers;
        this.statusOnly = !printingEnabled && !user.isBlank() && !ukey.isBlank() && !printerSn.isBlank()
                ? new FeieyunPrintGateway(renderer, user, ukey, printerSn, "") : null;
    }

    @GetMapping("/status")
    @RequiresPermissions("admin:shop-settings:read")
    public Object status() {
        var activePrinter = printers.getIfAvailable();
        var printer = activePrinter == null ? statusOnly : activePrinter;
        if (printer == null) {
            return ResponseUtil.ok(Map.of("configured", false, "statusAvailable", false,
                    "status", "飞鹅设备未配置，无法检测在线状态"));
        }
        try {
            return ResponseUtil.ok(Map.of("configured", activePrinter != null, "statusAvailable", true,
                    "status", printer.printerStatus()));
        } catch (IllegalStateException | PrintResultUnknownException e) {
            return ResponseUtil.fail(502, "暂时无法查询飞鹅设备状态，请稍后重试");
        }
    }

    @PostMapping("/test")
    @RequiresPermissions("admin:shop-settings:save")
    public Object test() {
        var printer = printers.getIfAvailable();
        if (printer == null) return ResponseUtil.fail(503, "未启用飞鹅实体打印");
        try {
            printer.printTest();
            return ResponseUtil.ok();
        } catch (PrintResultUnknownException e) {
            return ResponseUtil.fail(502, "发送结果待确认，请先查看打印机是否出纸");
        } catch (IllegalStateException e) {
            return ResponseUtil.fail(502, "飞鹅未接受测试小票，请检查设备后重试");
        }
    }
}
