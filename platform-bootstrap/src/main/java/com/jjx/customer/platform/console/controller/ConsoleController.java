package com.jjx.customer.platform.console.controller;

import com.jjx.customer.platform.console.domain.ConsoleOverview;
import com.jjx.customer.platform.console.service.ConsoleService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.security.access.prepost.PreAuthorize;

/** 控制台总览接口。 */
@RestController
@RequestMapping("/console")
@RequiredArgsConstructor
@PreAuthorize("hasAuthority('observe:console:view')")
public class ConsoleController {

    private final ConsoleService consoleService;

    /** 系统状态 + 业务统计 + 检索/入库配置只读视图 */
    @GetMapping("/overview")
    public ConsoleOverview overview() {
        return consoleService.overview();
    }
}
