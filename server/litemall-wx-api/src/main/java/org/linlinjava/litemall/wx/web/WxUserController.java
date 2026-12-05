package org.linlinjava.litemall.wx.web;

import org.linlinjava.litemall.core.storage.StorageService;
import org.linlinjava.litemall.db.domain.LitemallUser;
import org.linlinjava.litemall.db.service.LitemallUserService;
import org.linlinjava.litemall.core.util.ResponseUtil;
import org.linlinjava.litemall.db.service.LitemallOrderService;
import org.linlinjava.litemall.wx.annotation.LoginUser;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.HashMap;
import java.util.Objects;
import java.util.Map;

/**
 * 用户服务
 */
@RestController
@RequestMapping("/wx/user")
@Validated
public class WxUserController {
    private static final int MAX_AVATAR_BYTES = 512 * 1024;
    private static final int MAX_AVATAR_EDGE = 1024;

    @Autowired
    private LitemallUserService userService;
    @Autowired
    private StorageService storageService;

    @Autowired
    private LitemallOrderService orderService;

    /**
     * 用户个人页面数据
     * <p>
     * 目前是用户订单统计信息
     *
     * @param userId 用户ID
     * @return 用户个人页面数据
     */
    @GetMapping("index")
    public Object list(@LoginUser Integer userId) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }

        Map<Object, Object> data = new HashMap<Object, Object>();
        data.put("order", orderService.orderInfo(userId));
        return ResponseUtil.ok(data);
    }


    @GetMapping("profile")
    public Object profile(@LoginUser Integer userId) {
        LitemallUser user = userId == null ? null : userService.findById(userId);
        if (user == null || Boolean.TRUE.equals(user.getDeleted())) {
            return ResponseUtil.unlogin();
        }
        return ResponseUtil.ok(profileData(user));
    }

    @PostMapping("profile")
    public Object saveProfile(@LoginUser Integer userId, @RequestBody ProfileUpdate request) {
        LitemallUser user = userId == null ? null : userService.findById(userId);
        if (user == null || Boolean.TRUE.equals(user.getDeleted())) {
            return ResponseUtil.unlogin();
        }
        String nickname = request.nickName() == null ? "" : request.nickName().strip();
        if (nickname.isEmpty() || nickname.codePointCount(0, nickname.length()) > 32
                || nickname.codePoints().anyMatch(Character::isISOControl)) {
            return ResponseUtil.fail(401, "请填写 1 至 32 字的昵称");
        }
        LitemallUser update = new LitemallUser();
        update.setId(userId);
        update.setNickname(nickname);
        if (request.avatarBase64() != null) {
            byte[] png;
            try {
                png = readAvatar(request.avatarBase64());
            } catch (IOException | IllegalArgumentException ex) {
                return ResponseUtil.fail(401, "头像格式无效或尺寸过大，请重新选择");
            }
            var stored = storageService.store(new ByteArrayInputStream(png), png.length, "image/png", "avatar.png");
            update.setAvatar(stored.getUrl());
            user.setAvatar(stored.getUrl());
        }
        if (userService.updateById(update) != 1) {
            return ResponseUtil.updatedDataFailed();
        }
        user.setNickname(nickname);
        return ResponseUtil.ok(profileData(user));
    }

    private static Map<String, String> profileData(LitemallUser user) {
        return Map.of("nickName", Objects.toString(user.getNickname(), ""),
                "avatarUrl", Objects.toString(user.getAvatar(), ""));
    }

    private static byte[] readAvatar(String encoded) throws IOException {
        if (encoded.length() > 4 * ((MAX_AVATAR_BYTES + 2) / 3)) {
            throw new IllegalArgumentException("Avatar exceeds upload limit");
        }
        byte[] data = Base64.getDecoder().decode(encoded);
        if (data.length > MAX_AVATAR_BYTES) {
            throw new IllegalArgumentException("Avatar exceeds upload limit");
        }
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(data))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw new IllegalArgumentException("Invalid avatar image");
            }
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                String format = reader.getFormatName();
                if ((!format.equalsIgnoreCase("jpeg") && !format.equalsIgnoreCase("png"))
                        || reader.getWidth(0) > MAX_AVATAR_EDGE || reader.getHeight(0) > MAX_AVATAR_EDGE) {
                    throw new IllegalArgumentException("Unsupported avatar image");
                }
                var output = new ByteArrayOutputStream();
                ImageIO.write(reader.read(0), "png", output);
                return output.toByteArray();
            } finally {
                reader.dispose();
            }
        }
    }

    public record ProfileUpdate(String nickName, String avatarBase64) {}
}
