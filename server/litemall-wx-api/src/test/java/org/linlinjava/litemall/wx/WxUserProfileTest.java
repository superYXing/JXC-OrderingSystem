package org.linlinjava.litemall.wx;

import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.core.storage.StorageService;
import org.linlinjava.litemall.db.domain.LitemallStorage;
import org.linlinjava.litemall.db.domain.LitemallUser;
import org.linlinjava.litemall.db.service.LitemallUserService;
import org.linlinjava.litemall.wx.web.WxUserController;
import org.springframework.test.util.ReflectionTestUtils;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class WxUserProfileTest {
    private final WxUserController controller = new WxUserController();
    private final LitemallUserService users = mock(LitemallUserService.class);
    private final StorageService storage = mock(StorageService.class);

    WxUserProfileTest() {
        ReflectionTestUtils.setField(controller, "userService", users);
        ReflectionTestUtils.setField(controller, "storageService", storage);
        LitemallUser user = new LitemallUser();
        user.setId(7);
        user.setNickname("微信用户");
        when(users.findById(7)).thenReturn(user);
        when(users.updateById(any())).thenReturn(1);
    }

    @Test
    void savesChosenAvatarAndNicknameForAuthenticatedUser() throws Exception {
        var image = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        var stored = new LitemallStorage();
        stored.setUrl("https://example.test/wx/storage/fetch/avatar.png");
        when(storage.store(any(), anyLong(), eq("image/png"), eq("avatar.png"))).thenReturn(stored);

        var request = new WxUserController.ProfileUpdate(" 津乡厨顾客 ", Base64.getEncoder().encodeToString(bytes.toByteArray()));
        assertEquals(0, errno(controller.saveProfile(7, request)));
        verify(users).updateById(argThat(user -> user.getId() == 7 && user.getNickname().equals("津乡厨顾客")
                && user.getAvatar().equals(stored.getUrl())));
        var profile = (Map<?, ?>) ((Map<?, ?>) controller.profile(7)).get("data");
        assertEquals("津乡厨顾客", profile.get("nickName"));
        assertEquals(stored.getUrl(), profile.get("avatarUrl"));
    }

    @Test
    void rejectsInvalidImageAndUnauthenticatedWrites() {
        var request = new WxUserController.ProfileUpdate("津乡厨顾客", "dGVzdA==");
        assertEquals(501, errno(controller.saveProfile(null, request)));
        assertEquals(401, errno(controller.saveProfile(7, request)));
        verifyNoInteractions(storage);
        verify(users, never()).updateById(any());
    }

    private int errno(Object response) {
        return ((Number) ((Map<?, ?>) response).get("errno")).intValue();
    }
}
