package org.linlinjava.litemall.core.util.bcrypt;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BCrypt 单元测试。
 *
 * 基线升级后 JUnit 4 与 PowerMock 已移除：异常断言改为 assertThrows，
 * gensalt 的随机数不再用 PowerMock 打桩，改为校验输出格式（$2a$10$ + 22 位盐）。
 */
public class BCryptTest {

    @Test
    public void testHashpwSaltIsNull() {
        assertThrows(IllegalArgumentException.class, () -> BCrypt.hashpw("foo", null));
    }

    @Test
    public void testHashpwSaltTooShort() {
        assertThrows(IllegalArgumentException.class, () -> BCrypt.hashpw("foo", "foo"));
    }

    @Test
    public void testHashpwInvalidSaltVersion() {
        assertThrows(IllegalArgumentException.class, () -> BCrypt.hashpw("foo", "+2a$10$....................."));
    }

    @Test
    public void testHashpwInvalidSaltVersion2() {
        assertThrows(IllegalArgumentException.class, () -> BCrypt.hashpw("foo", "$1a$10$....................."));
    }

    @Test
    public void testHashpwInvalidSaltRevision() {
        assertThrows(IllegalArgumentException.class, () -> BCrypt.hashpw("foo", "$2+$10$....................."));
    }

    @Test
    public void testHashpwInvalidSaltRevision2() {
        assertThrows(IllegalArgumentException.class, () -> BCrypt.hashpw("foo", "$2a+10$....................."));
    }

    @Test
    public void testHashpwSaltTooShort2() {
        assertThrows(IllegalArgumentException.class, () -> BCrypt.hashpw("foo", "$2a$10+....................."));
    }

    @Test
    public void testHashpwMissingSaltRounds() {
        assertThrows(IllegalArgumentException.class, () -> BCrypt.hashpw("foo", "$2$a10$....................."));
    }

    @Test
    public void testHashpwTooLittleRounds() {
        assertThrows(IllegalArgumentException.class, () -> BCrypt.hashpw("foo", "$2a$03$......................"));
    }

    @Test
    public void testHashpwTooManyRounds() {
        assertThrows(IllegalArgumentException.class, () -> BCrypt.hashpw("foo", "$2a$32$......................"));
    }

    @Test
    public void testHashpw() {
        assertEquals(
                "$2a$10$......................0li5vIK0lccG/IXHAOP2wBncDW/oa2u",
                BCrypt.hashpw("foo", "$2a$10$......................"));

        assertEquals(
                "$2$09$......................GlnmyWmDnFB.MnSSUnFsiPvHsC2KPBm",
                BCrypt.hashpw("foo", "$2$09$......................"));
    }

    @Test
    public void testGensalt() {
        assertTrue(BCrypt.gensalt().matches("\\$2a\\$10\\$[./A-Za-z0-9]{22}"));
        assertTrue(BCrypt.gensalt(9).matches("\\$2a\\$09\\$[./A-Za-z0-9]{22}"));
    }

    @Test
    public void testGensaltTooLittleRounds() {
        assertThrows(IllegalArgumentException.class, () -> BCrypt.gensalt(3));
    }

    @Test
    public void testGensaltTooManyRounds() {
        assertThrows(IllegalArgumentException.class, () -> BCrypt.gensalt(32));
    }

    @Test
    public void testCheckpw() {
        assertFalse(BCrypt.checkpw("foo", "$2a$10$......................"));

        final String hashed = BCrypt.hashpw("foo", BCrypt.gensalt());
        assertTrue(BCrypt.checkpw("foo", hashed));
        assertFalse(BCrypt.checkpw("bar", hashed));
    }
}
