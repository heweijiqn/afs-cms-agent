package com.afs.controller;

import com.afs.config.ApiStatistics;
import com.afs.controller.filter.RootAuth;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 接口统计：总数、按方法 / 模块 / 控制器分组，以及完整清单。
 *
 * <p>默认只返回计数；带 {@code ?detail=true} 时附带每条接口的方法、路径与控制器。
 * 本接口与 Swagger 文档一样不参与签名校验，仅在本机回环地址上可用。</p>
 */
@RestController
public class ApiStatsController {
    private final ApiStatistics statistics;

    public ApiStatsController(ApiStatistics statistics) {
        this.statistics = statistics;
    }

    @GetMapping("/openapi/stats")
    @RootAuth
    public Map<String, Object> stats(@RequestParam(defaultValue = "false") boolean detail) {
        ApiStatistics.Snapshot snapshot = statistics.compute();
        Map<String, Object> payload = snapshot.toMap();
        if (!detail) {
            payload.remove("endpoints");
        }
        return payload;
    }
}
