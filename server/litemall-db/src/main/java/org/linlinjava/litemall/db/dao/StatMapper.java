package org.linlinjava.litemall.db.dao;

import java.util.List;
import java.util.Map;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Param;

public interface StatMapper {
    List<Map> statUser();

    List<Map> statOrder();

    List<Map> statGoods();

    List<Map<String, Object>> paidOrdersByDay(@Param("from") LocalDateTime from, @Param("until") LocalDateTime until);
}
