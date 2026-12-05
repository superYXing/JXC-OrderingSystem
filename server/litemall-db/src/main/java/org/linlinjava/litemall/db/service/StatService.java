package org.linlinjava.litemall.db.service;

import org.linlinjava.litemall.db.dao.StatMapper;
import org.springframework.stereotype.Service;

import jakarta.annotation.Resource;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@Service
public class StatService {
    @Resource
    private StatMapper statMapper;


    public List<Map> statUser() {
        return statMapper.statUser();
    }

    public List<Map> statOrder() {
        return statMapper.statOrder();
    }

    public List<Map> statGoods() {
        return statMapper.statGoods();
    }

    public List<Map<String, Object>> paidOrdersByDay(LocalDate firstDay, LocalDate lastDay) {
        return statMapper.paidOrdersByDay(firstDay.atStartOfDay(), lastDay.plusDays(1).atStartOfDay());
    }
}
