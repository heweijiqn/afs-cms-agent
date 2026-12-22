package com.afs.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import java.util.List;
import org.springdoc.core.customizers.OpenApiCustomiser;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI 3 文档（springdoc，Swagger UI 挂在 {@code /swagger-ui.html}）。
 *
 * <p>接口分两套鉴权：{@code /cms/**} 用 {@code admin-*} 头 + HMAC-SHA256 签名，{@code /api/**} 用
 * {@code client-*} 头签名。两者都不是标准 Bearer，因此把签名头登记成 apiKey scheme，
 * 只用于说明「需要哪些头」；真实调用请用控制台或带签名的脚本。</p>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "cms.openapi.enabled", havingValue = "true", matchIfMissing = true)
public class OpenApiConfig {
    private static final String CONSOLE_SCHEME = "cms-console-signature";
    private static final String CLIENT_SCHEME = "public-api-signature";

    @Bean
    OpenAPI afsOpenApi(@Value("${cms.openapi.server-url:}") String serverUrl) {
        String baseUrl = normalizedServerUrl(serverUrl);
        Info info = new Info()
                .title("AFS 投放管理接口")
                .version("1.0.0")
                .description("""
                        广告投放 CMS、开放数据 API 与智能体工作台的 HTTP 接口。

                        **文档地址**
                        - Swagger UI：%s
                        - OpenAPI JSON：%s
                        - 接口总数：%s

                        **鉴权**
                        - `/cms/**`：需 `admin-console`、`admin-name`、`admin-nonce`、`admin-timestamp`、
                          `admin-signature-v2`；JSON 请求另需 `admin-body-signature-v2`（原文的 HMAC-SHA256）。
                        - `/api/**`：需 `client-app`、`client-nonce`、`client-timestamp`、`client-sign`。
                        - `/open/**`：内部维护接口，本地模式由本机密钥保护。

                        **签名算法**：HMAC-SHA256(密钥, `路径[?查询串]&方法&按名称升序的 admin-* 头&密钥&`)，
                        结果为小写十六进制。密钥取自 `data/local-admin.key`（本地管理台）或登录会话密钥。
                        旧版 MD5 签名仅在回环 `local-cms` 开发模式下兼容。
                        """.formatted(
                        urlFor(baseUrl, "/swagger-ui.html"),
                        urlFor(baseUrl, "/v3/api-docs"),
                        urlFor(baseUrl, "/openapi/stats")))
                .contact(new Contact().name("AFS Media"));
        OpenAPI openApi = new OpenAPI().info(info)
                .servers(List.of(new Server().url(baseUrl).description("AFS API 基础地址")));
        openApi.addExtension("x-swagger-ui-url", urlFor(baseUrl, "/swagger-ui.html"));
        openApi.addExtension("x-api-docs-url", urlFor(baseUrl, "/v3/api-docs"));
        openApi.addExtension("x-api-stats-url", urlFor(baseUrl, "/openapi/stats"));
        openApi.setComponents(new Components()
                .addSecuritySchemes(CONSOLE_SCHEME, signatureScheme("admin-signature-v2",
                        "管理控制台签名：HMAC-SHA256(路径&方法&admin-* 头&密钥&)，另需 admin-console/admin-name/admin-nonce/admin-timestamp"))
                .addSecuritySchemes(CLIENT_SCHEME, signatureScheme("client-sign",
                        "开放接口签名：HMAC-SHA256(应用密钥, 排序后的查询参数)，另需 client-app/client-nonce/client-timestamp")));
        openApi.addSecurityItem(new SecurityRequirement().addList(CONSOLE_SCHEME));
        return openApi;
    }

    private String normalizedServerUrl(String serverUrl) {
        if (serverUrl == null || serverUrl.isBlank()) return "/";
        String normalized = serverUrl.strip();
        while (normalized.length() > 1 && normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private String urlFor(String baseUrl, String path) {
        return "/".equals(baseUrl) ? path : baseUrl + path;
    }

    /**
     * 把实时接口总数写进文档标题下与扩展字段，Swagger UI 首屏即可看到「一共多少个接口」；
     * 明细见 {@code GET /openapi/stats?detail=true}。
     */
    @Bean
    OpenApiCustomiser apiCountCustomiser(ApiStatistics statistics) {
        return openApi -> {
            ApiStatistics.Snapshot snapshot = statistics.compute();
            int documented = documentedOperations(openApi);
            if (openApi.getInfo() == null) openApi.setInfo(new Info());
            String description = openApi.getInfo().getDescription() == null ? "" : openApi.getInfo().getDescription();
            openApi.getInfo().setDescription("**" + snapshot.summary()
                    + "**；按 HTTP 方法展开后本文档列出 " + documented + " 条（不限方法的接口会展开成多条）。\n\n"
                    + description);
            openApi.addExtension("x-api-total", snapshot.totalOperations());
            openApi.addExtension("x-api-documented", documented);
            openApi.addExtension("x-api-by-method", snapshot.byMethod());
            openApi.addExtension("x-api-by-group", snapshot.byGroup());
        };
    }

    /** 当前文档里实际列出的 operation 数（文档可能按 paths-to-match 收窄）。 */
    private int documentedOperations(OpenAPI openApi) {
        if (openApi.getPaths() == null) return 0;
        int total = 0;
        for (var pathItem : openApi.getPaths().values()) {
            for (var operation : pathItem.readOperations()) {
                if (operation != null) total++;
            }
        }
        return total;
    }

    private SecurityScheme signatureScheme(String header, String description) {
        return new SecurityScheme()
                .type(SecurityScheme.Type.APIKEY)
                .in(SecurityScheme.In.HEADER)
                .name(header)
                .description(description);
    }
}
