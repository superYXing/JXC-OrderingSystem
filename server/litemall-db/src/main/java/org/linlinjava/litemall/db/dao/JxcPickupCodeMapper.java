package org.linlinjava.litemall.db.dao;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Mapper
public interface JxcPickupCodeMapper {
    String selectCode(@Param("orderId") int orderId);

    int createDay(@Param("date") LocalDate date);

    int lockDay(@Param("date") LocalDate date);

    boolean hasLegacyCode(@Param("code") String code, @Param("start") LocalDateTime start,
                          @Param("end") LocalDateTime end);

    int saveNumber(@Param("date") LocalDate date, @Param("number") int number);

    int insertCode(@Param("orderId") int orderId, @Param("date") LocalDate date, @Param("code") String code);
}
